package com.deniscerri.ytdl.cb

import android.content.Intent
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.AudioPreferences
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.VideoPreferences
import com.deniscerri.ytdl.receiver.ShareActivity
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import com.deniscerri.ytdl.vault.VaultStorage
import com.deniscerri.ytdl.vault.download.VaultDownloadQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Main-process download & zero-disk metadata dispatcher receiving RAM-only requests from `:cb`
 * over [CbKeyBridgeService].
 *
 * - Private Vault requests go straight to [VaultDownloadQueue.enqueue] with RAM-only Netscape
 *   cookies and HTTP headers — NEVER touching Room `downloads` DB or writing a plaintext `cookies.txt`.
 * - Zero-disk metadata fetch extracts real title, duration, formats, and RAM-only thumbnail bytes
 *   via `RuntimeManager.streamVault` (`cachedir=False`), leaving zero Room/cache artifacts.
 * - Regular Downloads hand off cleanly to YTDLnis's standard download flow (`ShareActivity`).
 */
object CbDownloadDispatcher {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun register() {
        CbKeyBridgeService.downloadDispatchHandler = { req ->
            dispatch(req)
        }
        CbKeyBridgeService.mediaFetchHandler = { req ->
            fetchMediaInfo(req)
        }
    }

    private fun dispatch(req: CbKeyBridgeService.CbDownloadDispatchRequest): Boolean {
        val targetUrl = req.directStreamUrl?.takeIf { it.startsWith("http") } ?: req.pageUrl.trim()
        if (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://")) {
            return false
        }

        if (req.destinationVault) {
            val chosenFormatId = req.selectedFormatId?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (req.quality > 0) "${req.quality}p" else "best"
            val fmt = Format(
                format_id = chosenFormatId,
                container = req.container?.takeUnless { it.equals("Default", ignoreCase = true) }.orEmpty(),
                format_note = if (req.quality > 0) "${req.quality}p" else chosenFormatId,
                _height = req.quality.takeIf { it > 0 }?.toString(),
            )
            val audioIds = arrayListOf<String>().apply {
                req.selectedAudioFormatId?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            }
            val host = CbDomainMatcher.extractHostFromUrl(req.pageUrl.ifBlank { targetUrl })
            val item = DownloadItem(
                id = 0L,
                url = targetUrl,
                title = req.title.ifBlank { host.ifBlank { "Private video" } },
                author = "",
                thumb = "",
                duration = "",
                type = DownloadType.video,
                format = fmt,
                container = req.container?.takeUnless { it.isBlank() } ?: "Default",
                downloadSections = "",
                allFormats = mutableListOf(),
                downloadPath = FileUtil.getDefaultVideoPath(),
                website = host,
                downloadSize = "",
                playlistTitle = "",
                audioPreferences = AudioPreferences(),
                videoPreferences = VideoPreferences(audioFormatIDs = audioIds),
                extraCommands = "",
                customFileNameTemplate = "",
                SaveThumb = false,
                status = "Queued",
                downloadStartTime = 0L,
                logID = null,
                incognito = true,
                vaultMode = true,
            )
            scope.launch {
                VaultDownloadQueue.enqueue(
                    context = req.context,
                    rawItems = listOf(item),
                    forceUseCookies = false,
                    ephemeralNetscapeCookies = req.netscapeCookies?.takeIf { it.isNotBlank() },
                    ephemeralUserAgent = req.userAgent?.takeIf { it.isNotBlank() },
                    ephemeralReferer = req.referer?.takeIf { it.isNotBlank() },
                )
            }
            return true
        }

        // Regular Downloads: open YTDLnis's standard ShareActivity bottom sheet cleanly.
        val shareIntent = Intent(req.context, ShareActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, targetUrl)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            req.context.startActivity(shareIntent)
            true
        }.getOrDefault(false)
    }

    /**
     * Zero-disk, RAM-only yt-dlp metadata & format fetcher for Confidential Browser.
     * Never touches Room DB, Picasso cache, or persistent yt-dlp cache.
     */
    private fun fetchMediaInfo(req: CbKeyBridgeService.CbMediaFetchRequest): CbKeyBridgeService.CbMediaFetchResult {
        val url = req.url.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return CbKeyBridgeService.CbMediaFetchResult(ok = false, errorMessage = "Unsupported URL")
        }

        val ctx = req.context
        val jobId = "cbmeta_${UUID.randomUUID()}"
        val tempDir = VaultStorage.tempDirForJob(ctx, jobId)
        try {
            val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(ctx)
            val dbManager = DBManager.getInstance(ctx)
            val ytdlpUtil = YTDLPUtil(ctx, dbManager.commandTemplateDao)

            val host = CbDomainMatcher.extractHostFromUrl(url)
            val isYoutube = host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"

            val request = YTDLRequest(emptyList())
                .addOption("--ignore-config")
                .addOption("--no-playlist")
                .addOption("--quiet")
                .addOption("--no-warnings")
            if (sharedPreferences.getBoolean("no_check_certificates", false)) {
                request.addOption("--no-check-certificates")
            }
            if (sharedPreferences.getBoolean("force_ipv4", false)) {
                request.addOption("-4")
            }
            val proxy = sharedPreferences.getString("proxy", "").orEmpty().trim()
            if (proxy.isNotBlank()) {
                request.addOption("--proxy", proxy)
            }
            val socketTimeout = sharedPreferences.getString("socket_timeout", "").orEmpty().trim()
            if (socketTimeout.isNotBlank() && socketTimeout.toDoubleOrNull()?.let { it > 0.0 } == true) {
                request.addOption("--socket-timeout", socketTimeout)
            }
            if (isYoutube) {
                kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                    ytdlpUtil.prepareVaultExtractor(request, url)
                }
            }
            request.addCommands(listOf("--", url))

            val cbHttpHeaders = if (!isYoutube) {
                buildMap<String, String> {
                    req.userAgent?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
                    req.referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
                }
            } else {
                emptyMap()
            }
            val extraPayload = mapOf<String, Any?>(
                "cb_http_headers" to cbHttpHeaders.takeIf { it.isNotEmpty() },
            )

            val startMs = android.os.SystemClock.elapsedRealtime()
            val cancelled = {
                android.os.SystemClock.elapsedRealtime() - startMs > FETCH_TIMEOUT_MS
            }

            return RuntimeManager.streamVault(
                request = request,
                processId = jobId,
                directory = tempDir,
                script = CB_INFO_PIPE,
                cookies = req.netscapeCookies.orEmpty(),
                cancelled = cancelled,
                extraPayload = extraPayload,
            ) { input ->
                val dis = DataInputStream(BufferedInputStream(input, 8192))
                val magic = try {
                    dis.readInt()
                } catch (_: java.io.EOFException) {
                    return@streamVault CbKeyBridgeService.CbMediaFetchResult(
                        ok = false,
                        errorMessage = "Could not extract formats for this page",
                    )
                }
                if (magic != 0x43424D31) { // "CBM1"
                    return@streamVault CbKeyBridgeService.CbMediaFetchResult(
                        ok = false,
                        errorMessage = "No downloadable video formats found",
                    )
                }
                val jsonLen = dis.readInt()
                if (jsonLen <= 0 || jsonLen > MAX_META_JSON_BYTES) {
                    return@streamVault CbKeyBridgeService.CbMediaFetchResult(
                        ok = false,
                        errorMessage = "Metadata response invalid",
                    )
                }
                val jsonBytes = ByteArray(jsonLen)
                dis.readFully(jsonBytes)
                val jsonText = String(jsonBytes, StandardCharsets.UTF_8)

                val thumbLen = dis.readInt()
                val thumbBytes = if (thumbLen in 1..MAX_THUMB_BYTES) {
                    ByteArray(thumbLen).also { dis.readFully(it) }
                } else {
                    null
                }
                CbKeyBridgeService.CbMediaFetchResult(
                    ok = true,
                    jsonMeta = jsonText,
                    thumbnailBytes = thumbBytes,
                )
            }
        } catch (t: Throwable) {
            return CbKeyBridgeService.CbMediaFetchResult(
                ok = false,
                errorMessage = t.message ?: "Could not fetch video data",
            )
        } finally {
            VaultStorage.releaseTempDirForJob(ctx, jobId)
        }
    }

    private const val FETCH_TIMEOUT_MS = 28_000L
    private const val MAX_META_JSON_BYTES = 256 * 1024
    private const val MAX_THUMB_BYTES = 262_144

    private val CB_INFO_PIPE = """
        import io, json, struct, sys
        sys.path.insert(0, sys.argv[1])
        import yt_dlp

        def codec_family(raw, is_audio=False):
            c = (raw or '').strip().lower()
            if not c or c == 'none':
                return ''
            if is_audio:
                if 'opus' in c:
                    return 'OPUS'
                if 'mp4a' in c or 'aac' in c:
                    return 'AAC'
                if 'mp3' in c:
                    return 'MP3'
                if 'vorbis' in c:
                    return 'VORBIS'
                return c.split('.')[0].upper()[:8]
            if c.startswith(('av01', 'av1')):
                return 'AV1'
            if c.startswith(('vp09', 'vp9')):
                return 'VP9'
            if c.startswith(('avc1', 'h264')):
                return 'H.264'
            if c.startswith(('hev1', 'hvc1', 'hevc', 'h265')):
                return 'HEVC'
            return c.split('.')[0].upper()[:8]

        def is_usable_format(f):
            url = f.get('url') or ''
            if f.get('has_drm') or not url.startswith(('http://', 'https://')):
                return False
            ext = (f.get('ext') or '').lower()
            if ext in ('mhtml', 'jpg', 'jpeg', 'png', 'webp', 'vtt', 'srv1', 'srv2', 'srv3'):
                return False
            proto = (f.get('protocol') or '').lower()
            if proto in ('http', 'https', 'm3u8', 'm3u8_native'):
                if f.get('hls_aes') or f.get('extra_param_to_segment_url') or f.get('extra_param_to_key_url'):
                    return False
                return True
            if proto == 'http_dash_segments':
                manifest = f.get('manifest_url') or ''
                return manifest.startswith(('http://', 'https://')) and url == manifest
            return False

        payload = json.load(sys.stdin)
        _, _, urls, opts = yt_dlp.parse_options(payload['args'])
        if len(urls) != 1:
            sys.stdout.buffer.write(b'CBME')
            sys.stdout.buffer.flush()
            raise SystemExit(0)
        if payload.get('cookies'):
            opts['cookiefile'] = io.StringIO(payload['cookies'])
        cb_hdrs = payload.get('cb_http_headers')
        if isinstance(cb_hdrs, dict) and cb_hdrs:
            hdrs = dict(opts.get('http_headers') or {})
            hdrs.update(cb_hdrs)
            opts['http_headers'] = hdrs
        opts.update(
            logtostderr=True, cachedir=False, allow_playlist_files=False,
            check_formats=None, writesubtitles=False, writeautomaticsub=False,
            writethumbnail=False, write_all_thumbnails=False, writeinfojson=False,
            writedescription=False, writeannotations=False, writelink=False,
        )

        with yt_dlp.YoutubeDL(opts) as ydl:
            try:
                info = ydl.extract_info(urls[0], download=False)
            except Exception:
                sys.stdout.buffer.write(b'CBME')
                sys.stdout.buffer.flush()
                raise SystemExit(0)

            if not info:
                sys.stdout.buffer.write(b'CBME')
                sys.stdout.buffer.flush()
                raise SystemExit(0)

            if info.get('_type') == 'playlist' and info.get('entries'):
                first_entry = next((e for e in info['entries'] if e), None)
                if first_entry:
                    info = first_entry

            raw_formats = info.get('formats') or ([info] if info.get('url') else [])
            duration = int(info.get('duration') or 0)

            best_video = {}
            best_audio = {}
            for f in raw_formats:
                if not is_usable_format(f):
                    continue
                fid = str(f.get('format_id') or '').strip()
                if not fid:
                    continue
                vcodec = f.get('vcodec') or 'none'
                acodec = f.get('acodec') or 'none'
                height = int(f.get('height') or 0)
                fps = int(round(f.get('fps') or 0))
                tbr = float(f.get('tbr') or f.get('vbr') or f.get('abr') or 0.0)
                fsize = int(f.get('filesize') or f.get('filesize_approx') or 0)
                if fsize <= 0 and duration > 0 and tbr > 0:
                    fsize = int((tbr * 1000.0 / 8.0) * duration)
                ext = str(f.get('ext') or '')

                if vcodec != 'none' and height >= 144:
                    cfam = codec_family(vcodec, is_audio=False) or ext.upper()
                    has_audio = acodec != 'none'
                    key = (height, cfam)
                    score = (1 if fps >= 50 else 0, tbr, 1 if has_audio else 0)
                    prev = best_video.get(key)
                    if prev is None or score > prev[0]:
                        label = f"{height}p{fps}" if fps >= 50 else f"{height}p"
                        best_video[key] = (score, {
                            'formatId': fid,
                            'label': label,
                            'height': height,
                            'fps': fps,
                            'codecLabel': cfam,
                            'ext': ext,
                            'filesizeBytes': fsize,
                            'isAudioOnly': False,
                            'hasAudio': has_audio,
                            'tbrKbps': round(tbr, 1),
                        })
                elif vcodec == 'none' and acodec != 'none':
                    afam = codec_family(acodec, is_audio=True) or ext.upper()
                    abr = float(f.get('abr') or tbr or 0.0)
                    prev = best_audio.get(afam)
                    if prev is None or abr > prev[0]:
                        kbps_txt = f" {int(round(abr))}k" if abr > 0 else ""
                        best_audio[afam] = (abr, {
                            'formatId': fid,
                            'label': f"{afam}{kbps_txt}",
                            'height': 0,
                            'fps': 0,
                            'codecLabel': afam,
                            'ext': ext,
                            'filesizeBytes': fsize,
                            'isAudioOnly': True,
                            'hasAudio': True,
                            'tbrKbps': round(abr, 1),
                        })

            codec_rank = {'H.264': 3, 'VP9': 2, 'AV1': 1, 'HEVC': 1}
            video_list = [v[1] for v in best_video.values()]
            video_list.sort(key=lambda x: (x['height'], x['fps'], codec_rank.get(x['codecLabel'], 0), x['tbrKbps']), reverse=True)
            audio_list = [a[1] for a in best_audio.values()]
            audio_list.sort(key=lambda x: x['tbrKbps'], reverse=True)

            out_obj = {
                'title': str(info.get('title') or ''),
                'uploader': str(info.get('uploader') or info.get('channel') or ''),
                'durationSec': duration,
                'formats': video_list[:16] + audio_list[:4],
            }
            json_bytes = json.dumps(out_obj, ensure_ascii=False).encode('utf-8')

            thumb_bytes = b''
            thumb_url = info.get('thumbnail') or ''
            if isinstance(thumb_url, str) and thumb_url.startswith(('http://', 'https://')):
                try:
                    req_cls = getattr(getattr(yt_dlp, 'networking', None), 'Request', None)
                    t_req = req_cls(thumb_url) if req_cls is not None else thumb_url
                    with ydl.urlopen(t_req) as resp:
                        raw = resp.read(262145)
                        if raw and len(raw) <= 262144:
                            thumb_bytes = raw
                except Exception:
                    thumb_bytes = b''

            sys.stdout.buffer.write(struct.pack('>4sI', b'CBM1', len(json_bytes)))
            sys.stdout.buffer.write(json_bytes)
            sys.stdout.buffer.write(struct.pack('>I', len(thumb_bytes)))
            if thumb_bytes:
                sys.stdout.buffer.write(thumb_bytes)
            sys.stdout.buffer.flush()
    """.trimIndent()
}
