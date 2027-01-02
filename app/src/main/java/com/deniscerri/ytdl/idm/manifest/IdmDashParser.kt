package com.deniscerri.ytdl.idm.manifest

import com.deniscerri.ytdl.idm.IdmAudioTrack
import com.deniscerri.ytdl.idm.IdmByteRange
import com.deniscerri.ytdl.idm.IdmDashSegment
import com.deniscerri.ytdl.idm.IdmDashTrackPlan
import com.deniscerri.ytdl.idm.IdmDrmStatus
import com.deniscerri.ytdl.idm.IdmSubtitleTrack
import com.deniscerri.ytdl.idm.IdmVideoVariant
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Pure-Kotlin ISO/IEC 23009-1 DASH MPD parser using XXE-hardened JAXP DOM
 * (zero Android framework dependency — 100% JVM unit testable).
 *
 * Supports all 4 standard DASH segment layouts:
 * 1. `<SegmentTemplate>` + `<SegmentTimeline>` (including `r="-1"`),
 * 2. `<SegmentTemplate>` with fixed `duration` + `startNumber`,
 * 3. `<SegmentList>` with `<Initialization>` + `<SegmentURL>`,
 * 4. `<SegmentBase indexRange>` + `<BaseURL>` (direct multi-connection HTTP Range fast path).
 */
object IdmDashParser {

    data class ParsedDashManifest(
        val baseUrl: String,
        val isLive: Boolean,
        val durationSec: Double,
        val variants: List<IdmVideoVariant>,
        val audioTracks: List<IdmAudioTrack>,
        val subtitleTracks: List<IdmSubtitleTrack>,
        val manifestDrmStatus: IdmDrmStatus = IdmDrmStatus.NONE,
    )

    private data class TemplateSpec(
        val media: String = "",
        val initialization: String = "",
        val timescale: Long = 1L,
        val duration: Long = 0L,
        val startNumber: Long = 1L,
        val presentationTimeOffset: Long = 0L,
        val timeline: List<TimelineEntry> = emptyList(),
    )

    private data class TimelineEntry(
        val startTime: Long?,
        val duration: Long,
        val repeat: Long,
    )

    private val UNSAFE_XML_DTD_REGEX = Regex("""<!(?:DOCTYPE|ENTITY)\b""", RegexOption.IGNORE_CASE)

    fun parse(xmlContent: String, baseUrl: String): ParsedDashManifest {
        val cleaned = xmlContent.removePrefix("\uFEFF").trim()
        if (cleaned.startsWith("{")) {
            return IdmVimeoPlaylistParser.parse(cleaned, baseUrl)
        }
        if (UNSAFE_XML_DTD_REGEX.containsMatchIn(cleaned)) {
            throw SecurityException("Blocked unsafe DTD/ENTITY in DASH MPD")
        }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { isXIncludeAware = false }
            runCatching { isExpandEntityReferences = false }
        }
        val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(cleaned)))
        val mpd = doc.documentElement

        val isLive = mpd.getAttribute("type").equals("dynamic", ignoreCase = true)
        val totalDurationSec = parseIsoDurationSec(mpd.getAttribute("mediaPresentationDuration"))
        val mpdBaseUrl = resolveChildBaseUrl(mpd, baseUrl)

        val variants = mutableListOf<IdmVideoVariant>()
        val audioTracks = mutableListOf<IdmAudioTrack>()
        val subtitleTracks = mutableListOf<IdmSubtitleTrack>()

        val periods = childElements(mpd, "Period")
        // Focus on the first (primary) period for VOD streams
        val primaryPeriod = periods.firstOrNull()
        val periodDurationSec = if (primaryPeriod != null) {
            parseIsoDurationSec(primaryPeriod.getAttribute("duration")).takeIf { it > 0.0 } ?: totalDurationSec
        } else {
            totalDurationSec
        }
        val periodBaseUrl = if (primaryPeriod != null) resolveChildBaseUrl(primaryPeriod, mpdBaseUrl) else mpdBaseUrl

        if (primaryPeriod != null) {
            for (adapt in childElements(primaryPeriod, "AdaptationSet")) {
                val adaptMime = adapt.getAttribute("mimeType").lowercase(Locale.ROOT)
                val adaptContentType = adapt.getAttribute("contentType").lowercase(Locale.ROOT)
                val adaptLang = adapt.getAttribute("lang")
                val adaptCodecs = adapt.getAttribute("codecs")
                val adaptFrameRate = parseFrameRate(adapt.getAttribute("frameRate"))
                val adaptBaseUrl = resolveChildBaseUrl(adapt, periodBaseUrl)
                val adaptDrm = parseContentProtection(adapt)
                val adaptTemplate = parseSegmentTemplate(adapt, null)

                for (rep in childElements(adapt, "Representation")) {
                    val repId = rep.getAttribute("id").ifBlank { "rep_${variants.size}_${audioTracks.size}" }
                    val mime = rep.getAttribute("mimeType").ifBlank { adaptMime }.lowercase(Locale.ROOT)
                    val codecs = rep.getAttribute("codecs").ifBlank { adaptCodecs }
                    val bandwidth = rep.getAttribute("bandwidth").toLongOrNull() ?: 0L
                    val width = rep.getAttribute("width").toIntOrNull()
                        ?: adapt.getAttribute("width").toIntOrNull() ?: 0
                    val height = rep.getAttribute("height").toIntOrNull()
                        ?: adapt.getAttribute("height").toIntOrNull() ?: 0
                    val fps = parseFrameRate(rep.getAttribute("frameRate")).takeIf { it > 0 } ?: adaptFrameRate
                    val repBaseUrl = resolveChildBaseUrl(rep, adaptBaseUrl)
                    val repDrm = IdmDrmClassifier.combine(adaptDrm, parseContentProtection(rep))

                    val isVideo = adaptContentType == "video" || mime.startsWith("video/") || (width > 0 && height > 0)
                    val isAudio = !isVideo && (adaptContentType == "audio" || mime.startsWith("audio/"))
                    val isSubtitle = !isVideo && !isAudio &&
                        (adaptContentType == "text" || mime.contains("vtt") || mime.contains("ttml"))

                    if (isSubtitle) {
                        if (repBaseUrl != baseUrl && repBaseUrl.startsWith("http")) {
                            subtitleTracks.add(
                                IdmSubtitleTrack(
                                    id = "dash_s_$repId",
                                    label = adaptLang.ifBlank { "Subtitles" },
                                    language = adaptLang,
                                    format = if (mime.contains("ttml")) "ttml" else "vtt",
                                    url = repBaseUrl,
                                )
                            )
                        }
                        continue
                    }

                    val plan = buildTrackPlan(
                        rep = rep,
                        adapt = adapt,
                        repId = repId,
                        bandwidth = bandwidth,
                        mime = mime,
                        codecs = codecs,
                        repBaseUrl = repBaseUrl,
                        adaptTemplate = adaptTemplate,
                        periodDurationSec = periodDurationSec,
                        isLive = isLive,
                        drmStatus = repDrm,
                    ) ?: continue

                    val estimatedBytes = if (bandwidth > 0L && periodDurationSec > 0.0) {
                        ((bandwidth / 8.0) * periodDurationSec).toLong()
                    } else -1L

                    if (isVideo) {
                        val videoCodec = IdmHlsParser.inferVideoCodecFamily(codecs)
                        val container = if (mime.contains("webm") || videoCodec == "VP9" || videoCodec == "VP8") {
                            "mkv"
                        } else {
                            "mp4"
                        }
                        variants.add(
                            IdmVideoVariant(
                                id = "dash_v_$repId",
                                label = IdmHlsParser.buildVideoLabel(height, width, fps, bandwidth),
                                width = width,
                                height = height,
                                fps = fps,
                                bandwidthBps = bandwidth,
                                codecFamily = videoCodec,
                                containerHint = container,
                                estimatedSizeBytes = estimatedBytes,
                                durationSec = periodDurationSec,
                                isLive = isLive,
                                hasMuxedAudio = false,
                                mediaPlaylistUrl = plan.singleFileUrl ?: baseUrl,
                                drmStatus = repDrm,
                                protocolBadge = "DASH",
                                dashTrackPlan = plan,
                                mimeType = mime,
                            )
                        )
                    } else if (isAudio) {
                        val audioCodec = IdmHlsParser.inferAudioCodecFamily(codecs).ifBlank {
                            if (mime.contains("webm")) "OPUS" else "AAC"
                        }
                        val kbps = (bandwidth / 1000L).toInt()
                        audioTracks.add(
                            IdmAudioTrack(
                                id = "dash_a_$repId",
                                label = IdmHlsParser.buildAudioLabel("", adaptLang, audioCodec, kbps),
                                language = adaptLang,
                                codecFamily = audioCodec,
                                bitrateKbps = kbps,
                                isDefault = audioTracks.isEmpty(),
                                mediaUrl = plan.singleFileUrl ?: baseUrl,
                                exactSizeBytes = estimatedBytes,
                                drmStatus = repDrm,
                                dashTrackPlan = plan,
                                mimeType = mime,
                            )
                        )
                    }
                }
            }
        }

        val allDrm = when {
            variants.isNotEmpty() && variants.all { it.drmStatus.isBlocked } -> variants.first().drmStatus
            variants.isEmpty() && audioTracks.isNotEmpty() && audioTracks.all { it.drmStatus.isBlocked } -> audioTracks.first().drmStatus
            else -> IdmDrmStatus.NONE
        }

        return ParsedDashManifest(
            baseUrl = baseUrl,
            isLive = isLive,
            durationSec = periodDurationSec,
            variants = variants,
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks,
            manifestDrmStatus = allDrm,
        )
    }

    private fun buildTrackPlan(
        rep: Element,
        adapt: Element,
        repId: String,
        bandwidth: Long,
        mime: String,
        codecs: String,
        repBaseUrl: String,
        adaptTemplate: TemplateSpec?,
        periodDurationSec: Double,
        isLive: Boolean,
        drmStatus: IdmDrmStatus,
    ): IdmDashTrackPlan? {
        val repTemplate = parseSegmentTemplate(rep, adaptTemplate)
        if (repTemplate != null && repTemplate.media.isNotBlank()) {
            val initUrl = repTemplate.initialization
                .takeIf { it.isNotBlank() }
                ?.let { IdmHlsParser.resolveRelativeUrl(repBaseUrl, expandTemplate(it, repId, bandwidth, 0L, 0L)) }

            val segments = mutableListOf<IdmDashSegment>()
            val timescale = repTemplate.timescale.coerceAtLeast(1L).toDouble()

            if (repTemplate.timeline.isNotEmpty()) {
                var currentTime = 0L
                var number = repTemplate.startNumber
                val periodEndTicks = if (periodDurationSec > 0.0) {
                    (periodDurationSec * timescale).toLong() + repTemplate.presentationTimeOffset
                } else -1L

                for (entry in repTemplate.timeline) {
                    if (entry.startTime != null) currentTime = entry.startTime
                    val repeats = if (entry.repeat < 0L) {
                        if (entry.duration > 0L && periodEndTicks > currentTime) {
                            ceil((periodEndTicks - currentTime).toDouble() / entry.duration.toDouble()).toLong().coerceIn(1L, 10_000L)
                        } else {
                            1L
                        }
                    } else {
                        (entry.repeat + 1L).coerceAtMost(10_000L)
                    }
                    for (k in 0L until repeats) {
                        val segRef = expandTemplate(repTemplate.media, repId, bandwidth, number, currentTime)
                        segments.add(
                            IdmDashSegment(
                                url = IdmHlsParser.resolveRelativeUrl(repBaseUrl, segRef),
                                durationSec = entry.duration / timescale,
                            )
                        )
                        currentTime += entry.duration
                        number++
                    }
                }
            } else if (repTemplate.duration > 0L && periodDurationSec > 0.0) {
                val segDurSec = repTemplate.duration / timescale
                val count = ceil(periodDurationSec / segDurSec).toLong().coerceIn(1L, 10_000L)
                for (i in 0L until count) {
                    val number = repTemplate.startNumber + i
                    val time = i * repTemplate.duration
                    val segRef = expandTemplate(repTemplate.media, repId, bandwidth, number, time)
                    segments.add(
                        IdmDashSegment(
                            url = IdmHlsParser.resolveRelativeUrl(repBaseUrl, segRef),
                            durationSec = segDurSec,
                        )
                    )
                }
            }

            return IdmDashTrackPlan(
                representationId = repId,
                mimeType = mime,
                codecs = codecs,
                initUrl = initUrl,
                segments = segments,
                totalDurationSec = periodDurationSec,
                isLive = isLive,
                drmStatus = drmStatus,
            )
        }

        // Model 3: SegmentList
        val segList = childElements(rep, "SegmentList").firstOrNull()
            ?: childElements(adapt, "SegmentList").firstOrNull()
        if (segList != null) {
            val initEl = childElements(segList, "Initialization").firstOrNull()
            val initUrl = initEl?.getAttribute("sourceURL")?.takeIf { it.isNotBlank() }
                ?.let { IdmHlsParser.resolveRelativeUrl(repBaseUrl, it) }
            val initRange = initEl?.getAttribute("range")?.let { parseDashByteRange(it) }
            val timescale = segList.getAttribute("timescale").toLongOrNull()?.coerceAtLeast(1L)?.toDouble() ?: 1.0
            val fixedDur = (segList.getAttribute("duration").toLongOrNull() ?: 0L) / timescale
            val segs = childElements(segList, "SegmentURL").mapNotNull { segEl ->
                val mediaRef = segEl.getAttribute("media").ifBlank { return@mapNotNull null }
                IdmDashSegment(
                    url = IdmHlsParser.resolveRelativeUrl(repBaseUrl, mediaRef),
                    byteRange = segEl.getAttribute("mediaRange").takeIf { it.isNotBlank() }?.let { parseDashByteRange(it) },
                    durationSec = fixedDur,
                )
            }
            return IdmDashTrackPlan(
                representationId = repId,
                mimeType = mime,
                codecs = codecs,
                initUrl = initUrl ?: if (initRange != null) repBaseUrl else null,
                initRange = initRange,
                segments = segs,
                totalDurationSec = periodDurationSec,
                isLive = isLive,
                drmStatus = drmStatus,
            )
        }

        // Model 4: SegmentBase + BaseURL (single progressive/sidx file downloadable via multi-connection HTTP Range)
        val hasDirectBase = childElements(rep, "BaseURL").isNotEmpty() || childElements(rep, "SegmentBase").isNotEmpty()
        if (hasDirectBase && repBaseUrl.startsWith("http")) {
            return IdmDashTrackPlan(
                representationId = repId,
                mimeType = mime,
                codecs = codecs,
                isSingleFileBaseUrl = true,
                singleFileUrl = repBaseUrl,
                totalDurationSec = periodDurationSec,
                isLive = isLive,
                drmStatus = drmStatus,
            )
        }

        return null
    }

    private fun parseSegmentTemplate(el: Element, parent: TemplateSpec?): TemplateSpec? {
        val tmpl = childElements(el, "SegmentTemplate").firstOrNull() ?: return parent
        val timelineEl = childElements(tmpl, "SegmentTimeline").firstOrNull()
        val timeline = if (timelineEl != null) {
            childElements(timelineEl, "S").map { s ->
                TimelineEntry(
                    startTime = s.getAttribute("t").takeIf { it.isNotBlank() }?.toLongOrNull(),
                    duration = s.getAttribute("d").toLongOrNull() ?: 0L,
                    repeat = s.getAttribute("r").toLongOrNull() ?: 0L,
                )
            }
        } else {
            parent?.timeline ?: emptyList()
        }
        return TemplateSpec(
            media = tmpl.getAttribute("media").ifBlank { parent?.media.orEmpty() },
            initialization = tmpl.getAttribute("initialization").ifBlank { parent?.initialization.orEmpty() },
            timescale = tmpl.getAttribute("timescale").toLongOrNull() ?: parent?.timescale ?: 1L,
            duration = tmpl.getAttribute("duration").toLongOrNull() ?: parent?.duration ?: 0L,
            startNumber = tmpl.getAttribute("startNumber").toLongOrNull() ?: parent?.startNumber ?: 1L,
            presentationTimeOffset = tmpl.getAttribute("presentationTimeOffset").toLongOrNull()
                ?: parent?.presentationTimeOffset ?: 0L,
            timeline = timeline,
        )
    }

    private fun parseContentProtection(el: Element): IdmDrmStatus {
        var status = IdmDrmStatus.NONE
        for (cp in childElements(el, "ContentProtection")) {
            val scheme = cp.getAttribute("schemeIdUri")
            val value = cp.getAttribute("value")
            val kid = cp.getAttribute("cenc:default_KID").ifBlank { cp.getAttribute("default_KID") }
            status = IdmDrmClassifier.combine(
                status,
                IdmDrmClassifier.classifyDashContentProtection(scheme, value, kid),
            )
        }
        return status
    }

    private fun resolveChildBaseUrl(el: Element, parentUrl: String): String {
        val raw = childElements(el, "BaseURL").firstOrNull()?.textContent?.trim().orEmpty()
        return if (raw.isNotEmpty()) IdmHlsParser.resolveRelativeUrl(parentUrl, raw) else parentUrl
    }

    private fun childElements(parent: Element, tagName: String): List<Element> {
        val out = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) {
                val el = node as Element
                val local = el.tagName.substringAfter(':')
                if (el.tagName == tagName || local == tagName) {
                    out.add(el)
                }
            }
        }
        return out
    }

    internal fun expandTemplate(
        template: String,
        repId: String,
        bandwidth: Long,
        number: Long,
        time: Long,
    ): String {
        val sb = StringBuilder(template.length + 16)
        var i = 0
        while (i < template.length) {
            val dollar = template.indexOf('$', i)
            if (dollar < 0) {
                sb.append(template, i, template.length)
                break
            }
            sb.append(template, i, dollar)
            val end = template.indexOf('$', dollar + 1)
            if (end < 0) {
                sb.append(template, dollar, template.length)
                break
            }
            val token = template.substring(dollar + 1, end)
            when {
                token.isEmpty() -> sb.append('$')
                token == "RepresentationID" -> sb.append(repId)
                token == "Bandwidth" -> sb.append(bandwidth)
                token == "Number" -> sb.append(number)
                token == "Time" -> sb.append(time)
                token.startsWith("Number%") -> sb.append(formatWidth(token.substringAfter("Number%"), number))
                token.startsWith("Time%") -> sb.append(formatWidth(token.substringAfter("Time%"), time))
                token.startsWith("Bandwidth%") -> sb.append(formatWidth(token.substringAfter("Bandwidth%"), bandwidth))
                else -> sb.append('$').append(token).append('$')
            }
            i = end + 1
        }
        return sb.toString()
    }

    private fun formatWidth(spec: String, value: Long): String {
        val width = spec.trimEnd('d', 'u', 'x', 'X').toIntOrNull() ?: return value.toString()
        val hex = spec.endsWith('x') || spec.endsWith('X')
        val formatted = if (hex) {
            val h = value.toString(16)
            if (spec.endsWith('X')) h.uppercase(Locale.ROOT) else h
        } else {
            value.toString()
        }
        return formatted.padStart(width.coerceIn(1, 16), '0')
    }

    internal fun parseIsoDurationSec(raw: String?): Double {
        if (raw.isNullOrBlank()) return 0.0
        val m = Regex("^P(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:([\\d.]+)S)?)?$", RegexOption.IGNORE_CASE)
            .matchEntire(raw.trim()) ?: return 0.0
        val days = m.groupValues[1].toDoubleOrNull() ?: 0.0
        val hours = m.groupValues[2].toDoubleOrNull() ?: 0.0
        val mins = m.groupValues[3].toDoubleOrNull() ?: 0.0
        val secs = m.groupValues[4].toDoubleOrNull() ?: 0.0
        return days * 86_400.0 + hours * 3_600.0 + mins * 60.0 + secs
    }

    internal fun parseFrameRate(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        val trimmed = raw.trim()
        if (trimmed.contains('/')) {
            val num = trimmed.substringBefore('/').toDoubleOrNull() ?: return 0
            val den = trimmed.substringAfter('/').toDoubleOrNull() ?: return 0
            if (den <= 0.0) return 0
            return (num / den).roundToInt()
        }
        return trimmed.toDoubleOrNull()?.roundToInt() ?: 0
    }

    internal fun parseDashByteRange(raw: String): IdmByteRange? {
        val parts = raw.trim().split('-')
        val start = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val end = parts.getOrNull(1)?.toLongOrNull() ?: return null
        if (start < 0L || end < start) return null
        return IdmByteRange(start = start, endInclusive = end)
    }
}
