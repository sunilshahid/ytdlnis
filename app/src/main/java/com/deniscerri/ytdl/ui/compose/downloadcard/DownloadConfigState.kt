package com.deniscerri.ytdl.ui.compose.downloadcard

import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import java.util.Locale
import kotlin.math.roundToInt

enum class FormatPickerTarget {
    NONE,
    VIDEO,
    AUDIO,
}

/**
 * Classifies whether a [Format] (fetched or generic preset) is audio-only vs video.
 */
internal fun Format.isAudioOnlyFormat(): Boolean =
    format_id == "ba" ||
        format_id == "wa" ||
        format_id.endsWith("kbps_ytdlnisgeneric") ||
        format_note.contains("audio", ignoreCase = true) ||
        vcodec == "none" ||
        (vcodec.isBlank() && acodec.isNotBlank() && acodec != "none" && (height ?: 0) == 0)

/**
 * Parses [Format.tbr] (which can be like `"129.45k"`, `"128"`, etc.) into a clean `"129kbps"` badge.
 */
internal fun Format.formattedAudioBitrate(): String? {
    val raw = tbr?.trim().orEmpty()
    if (raw.isBlank() || raw == "0" || raw == "0k") return null
    val numeric = raw.removeSuffix("k").removeSuffix("kbps").trim().toDoubleOrNull()
    val kbps = numeric?.roundToInt() ?: return raw
    return if (kbps > 0) "${kbps}kbps" else null
}

/**
 * Formats single-line technical metadata shown in format pills (Video & Audio).
 */
internal fun Format.toFormatSubtitle(isAudio: Boolean): String = buildList {
    if (container.isNotBlank()) add(container.uppercase())
    val codec = if (isAudio) acodec else vcodec.takeIf { it != "none" && it.isNotBlank() } ?: acodec
    if (codec.isNotBlank() && codec != "none") add(codec)
    if (isAudio) {
        val bitrateLabel = formattedAudioBitrate()
        if (bitrateLabel != null && !format_note.contains("kbps", ignoreCase = true)) {
            add(bitrateLabel)
        }
        val language = lang.orEmpty()
        if (language.isNotBlank() && !language.equals("None", ignoreCase = true)) {
            add(language)
        }
    } else {
        val fpsVal = fps.orEmpty()
        if (fpsVal.isNotBlank() && fpsVal != "0") add("${fpsVal}fps")
    }
    if (filesize > 0L) add(com.deniscerri.ytdl.util.FileUtil.convertFileSize(filesize))
}.joinToString(" · ")

internal fun Format.normalizedAudioLang(): String {
    val raw = lang?.trim().orEmpty()
    if (raw.isBlank() || raw.equals("none", ignoreCase = true) || raw.equals("und", ignoreCase = true)) {
        return ""
    }
    return raw.lowercase(Locale.ROOT)
}

internal fun Format.isOriginalAudioTrack(): Boolean =
    format_note.contains("original", ignoreCase = true) ||
        format_note.contains("default", ignoreCase = true)

internal fun Format.isDescriptiveAudioTrack(): Boolean =
    format_note.contains("descriptive", ignoreCase = true) ||
        format_note.contains("audio description", ignoreCase = true)

internal fun Format.isDrcAudioTrack(): Boolean =
    format_id.contains("drc", ignoreCase = true) ||
        format_note.contains("drc", ignoreCase = true)

internal fun Format.numericBitrateKbps(): Double {
    val raw = tbr?.trim().orEmpty()
    if (raw.isBlank()) return 0.0
    return raw.removeSuffix("kbps").removeSuffix("k").trim().toDoubleOrNull() ?: 0.0
}

private fun Format.multiAudioCodecRank(): Int {
    val codec = acodec.lowercase(Locale.ROOT)
    return when {
        codec.contains("opus") -> 3
        codec.contains("mp4a") || codec.contains("aac") -> 2
        codec.isNotBlank() && codec != "none" -> 1
        else -> 0
    }
}

internal fun Format.multiAudioLanguageLabel(): String {
    val rawLang = lang?.trim().orEmpty()
    val baseName = if (rawLang.isNotBlank() && !rawLang.equals("none", ignoreCase = true)) {
        val locale = Locale.forLanguageTag(rawLang.replace('_', '-'))
        locale.getDisplayName(Locale.getDefault())
            .takeIf { it.isNotBlank() && !it.equals(rawLang, ignoreCase = true) }
            ?.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
            ?: rawLang.uppercase(Locale.ROOT)
    } else {
        format_note.ifBlank { format_id }
    }

    return buildString {
        append(baseName)
        if (isOriginalAudioTrack() && !baseName.contains("original", ignoreCase = true)) {
            append(" (Original)")
        } else if (isDescriptiveAudioTrack() && !baseName.contains("description", ignoreCase = true)) {
            append(" (Audio Description)")
        }
    }
}

internal fun Format.multiAudioTechLabel(): String = buildList {
    val rawCodec = acodec.trim()
    val cleanCodec = when {
        rawCodec.startsWith("mp4a", ignoreCase = true) -> "aac"
        rawCodec.equals("none", ignoreCase = true) || rawCodec.isBlank() -> container.lowercase(Locale.ROOT)
        else -> rawCodec.substringBefore('.').lowercase(Locale.ROOT)
    }
    if (cleanCodec.isNotBlank()) add(cleanCodec)
    val kbps = numericBitrateKbps().roundToInt()
    if (kbps > 0) add("${kbps}k")
    if (filesize > 0L) add(com.deniscerri.ytdl.util.FileUtil.convertFileSize(filesize))
}.joinToString(" · ")

/**
 * Extracts one best representative [Format] per distinct audio language/track.
 * Returns an empty list unless yt-dlp reported 2+ distinct language tracks so
 * normal single-language videos (with opus + m4a variants) stay clean.
 */
internal fun distinctMultiAudioTracks(audioFormats: List<Format>): List<Format> {
    val realTracks = audioFormats.filter { format ->
        format.format_id.isNotBlank() &&
            format.format_id != "ba" &&
            format.format_id != "wa" &&
            !format.format_id.endsWith("kbps_ytdlnisgeneric") &&
            format.normalizedAudioLang().isNotBlank()
    }
    if (realTracks.size < 2) return emptyList()

    val grouped = realTracks.groupBy { format ->
        val kind = if (format.isDescriptiveAudioTrack()) "desc" else "main"
        "${format.normalizedAudioLang()}|$kind"
    }
    if (grouped.size < 2) return emptyList()

    return grouped.values.mapNotNull { candidates ->
        candidates.maxWithOrNull(
            compareBy<Format>(
                { !it.isDrcAudioTrack() },
                { it.numericBitrateKbps() },
                { it.multiAudioCodecRank() },
                { it.filesize },
            )
        )
    }.sortedWith(
        compareByDescending<Format> { it.isOriginalAudioTrack() }
            .thenBy { it.isDescriptiveAudioTrack() }
            .thenBy { it.multiAudioLanguageLabel().lowercase(Locale.getDefault()) }
    )
}

/**
 * State representation for the download configuration sheet (Phase 4c / eleXML §5 Group A).
 *
 * Replaces the ~900 lines of imperative view mutation in UiUtil.configureVideo/configureAudio/configureCommand
 * with a single immutable state and pure reducer function, ensuring 100% command parity.
 */
data class DownloadConfigState(
    val url: String = "",
    val title: String = "",
    val author: String = "",
    val duration: String = "",
    val thumbUrl: String = "",
    val downloadType: DownloadType = DownloadType.video,
    val selectedFormat: Format? = null,
    val availableFormats: List<Format> = emptyList(),
    val selectedAudioFormat: Format? = null,
    val availableAudioFormats: List<Format> = emptyList(),
    val videoFormat: Format? = null,
    val videoContainer: String = "mp4",
    val audioFormat: Format? = null,
    val audioContainer: String = "mp3",
    val commandFormat: Format? = null,
    val container: String = "mp4",
    val audioBitrate: String = "320",
    val recodeVideo: Boolean = false,
    val recodeAudio: Boolean = false,
    val compatibilityMode: Boolean = false,
    val removeAudio: Boolean = false,
    val multiAudioEnabled: Boolean = false,
    val selectedMultiAudioIds: List<String> = emptyList(),
    val defaultMultiAudioId: String? = null,
    val previousVideoContainerBeforeMultiAudio: String? = null,
    val alsoDownloadAsAudio: Boolean = false,
    val embedSubtitles: Boolean = false,
    val writeSubtitles: Boolean = false,
    val writeAutoSubtitles: Boolean = false,
    val burnSubtitles: Boolean = false,
    val subtitleLanguages: String = ".*-orig",
    val embedThumbnail: Boolean = true,
    val saveThumbnail: Boolean = false,
    val cropThumbnail: Boolean = false,
    val embedChapters: Boolean = true,
    val splitByChapters: Boolean = false,
    val embedLyrics: Boolean = true,
    val embedTtml: Boolean = true,
    val saveLrc: Boolean = false,
    val lyricsId: Long = 0L,
    val lyricsOffset: Long = 0L,
    val customLyricsFile: String = "",
    val sponsorBlock: Boolean = false,
    val sponsorBlockFilters: List<String> = emptyList(),
    val cutStart: String = "",
    val cutEnd: String = "",
    val cutSections: String = "",
    val mergeCuts: Boolean = false,
    val cropEnabled: Boolean = false,
    val cropValues: String = "",
    val liveFromStart: Boolean = false,
    val waitForVideoMinutes: Int = 0,
    val customCommand: String = "",
    val extraCommands: String = "",
    val customFileNameTemplate: String = "",
    val incognito: Boolean = false,
    val vaultMode: Boolean = false,
    val isScheduled: Boolean = false,
    val scheduledTime: Long = 0L,
) {
    fun reduce(event: DownloadConfigEvent): DownloadConfigState = when (event) {
        is DownloadConfigEvent.SelectDownloadType -> {
            if (event.type == downloadType) {
                this
            } else {
                val updatedVideoFormat = if (downloadType == DownloadType.video) selectedFormat else videoFormat
                val updatedVideoContainer = if (downloadType == DownloadType.video) container else videoContainer
                val updatedAudioFormat = if (downloadType == DownloadType.audio) selectedFormat else audioFormat
                val updatedAudioContainer = if (downloadType == DownloadType.audio) container else audioContainer
                val updatedCommandFormat = if (downloadType == DownloadType.command) selectedFormat else commandFormat

                val targetFormat = when (event.type) {
                    DownloadType.video -> updatedVideoFormat
                    DownloadType.audio -> updatedAudioFormat
                    DownloadType.command -> updatedCommandFormat
                    else -> selectedFormat
                }
                val targetContainer = when (event.type) {
                    DownloadType.video -> if (multiAudioEnabled) "mkv" else updatedVideoContainer
                    DownloadType.audio -> updatedAudioContainer
                    else -> container
                }
                val allowVault = event.type == DownloadType.video
                copy(
                    downloadType = event.type,
                    selectedFormat = targetFormat,
                    container = targetContainer,
                    videoFormat = updatedVideoFormat,
                    videoContainer = updatedVideoContainer,
                    audioFormat = updatedAudioFormat,
                    audioContainer = updatedAudioContainer,
                    commandFormat = updatedCommandFormat,
                    vaultMode = if (allowVault) vaultMode else false,
                )
            }
        }
        is DownloadConfigEvent.SelectFormat -> copy(
            selectedFormat = event.format,
            videoFormat = if (downloadType == DownloadType.video) event.format else videoFormat,
            audioFormat = if (downloadType == DownloadType.audio) event.format else audioFormat,
            commandFormat = if (downloadType == DownloadType.command) event.format else commandFormat,
        )
        is DownloadConfigEvent.SelectAudioFormat -> copy(selectedAudioFormat = event.format)
        is DownloadConfigEvent.SetCommandFormat -> copy(
            commandFormat = event.format,
            selectedFormat = if (downloadType == DownloadType.command) event.format else selectedFormat,
        )
        is DownloadConfigEvent.UpdateAvailableFormats -> {
            val audioList = event.formats.filter { it.isAudioOnlyFormat() }
            val nextVideo = event.preferredVideoFormat ?: videoFormat ?: selectedFormat
            val nextAudio = event.preferredAudioFormat
                ?: audioList.firstOrNull()
                ?: event.genericAudioFormats.firstOrNull()
                ?: audioFormat
                ?: selectedAudioFormat
            val multiTracks = distinctMultiAudioTracks(audioList)
            val validTrackIds = multiTracks.map { it.format_id }.toSet()
            val canKeepMultiAudio = multiAudioEnabled && !removeAudio && multiTracks.size >= 2
            val reconciledMultiIds = if (canKeepMultiAudio) {
                val kept = selectedMultiAudioIds.filter { it in validTrackIds }
                if (kept.isNotEmpty()) kept else multiTracks.take(2).map { it.format_id }
            } else {
                emptyList()
            }
            val reconciledDefaultMultiId = if (canKeepMultiAudio) {
                defaultMultiAudioId?.takeIf { it in reconciledMultiIds } ?: reconciledMultiIds.firstOrNull()
            } else {
                null
            }
            val restoredVideoContainer = if (!canKeepMultiAudio && multiAudioEnabled) {
                previousVideoContainerBeforeMultiAudio ?: videoContainer
            } else {
                videoContainer
            }
            copy(
                availableFormats = event.formats,
                availableAudioFormats = audioList,
                videoFormat = nextVideo,
                audioFormat = nextAudio,
                selectedFormat = when (downloadType) {
                    DownloadType.audio -> nextAudio
                    DownloadType.video -> nextVideo
                    else -> selectedFormat
                },
                selectedAudioFormat = nextAudio,
                multiAudioEnabled = canKeepMultiAudio,
                selectedMultiAudioIds = reconciledMultiIds,
                defaultMultiAudioId = reconciledDefaultMultiId,
                previousVideoContainerBeforeMultiAudio = if (canKeepMultiAudio) previousVideoContainerBeforeMultiAudio else null,
                videoContainer = restoredVideoContainer,
                container = if (downloadType == DownloadType.video) restoredVideoContainer else container,
            )
        }
        is DownloadConfigEvent.SelectContainer -> {
            if (downloadType == DownloadType.video && multiAudioEnabled && !event.container.equals("mkv", ignoreCase = true)) {
                this
            } else {
                copy(
                    container = event.container,
                    videoContainer = if (downloadType == DownloadType.video) event.container else videoContainer,
                    audioContainer = if (downloadType == DownloadType.audio) event.container else audioContainer,
                )
            }
        }
        is DownloadConfigEvent.SelectAudioBitrate -> copy(audioBitrate = event.bitrate)
        is DownloadConfigEvent.ToggleRecodeVideo -> copy(recodeVideo = event.enabled)
        is DownloadConfigEvent.ToggleRecodeAudio -> copy(recodeAudio = event.enabled)
        is DownloadConfigEvent.ToggleCompatibilityMode -> {
            if (event.enabled && multiAudioEnabled) {
                this
            } else {
                copy(compatibilityMode = event.enabled)
            }
        }
        is DownloadConfigEvent.ToggleRemoveAudio -> {
            if (event.enabled && multiAudioEnabled) {
                val restored = previousVideoContainerBeforeMultiAudio ?: videoContainer
                copy(
                    removeAudio = true,
                    multiAudioEnabled = false,
                    previousVideoContainerBeforeMultiAudio = null,
                    videoContainer = restored,
                    container = if (downloadType == DownloadType.video) restored else container,
                )
            } else {
                copy(removeAudio = event.enabled)
            }
        }
        is DownloadConfigEvent.ToggleMultiAudio -> {
            if (event.enabled) {
                val tracks = distinctMultiAudioTracks(availableAudioFormats)
                if (tracks.size < 2 || removeAudio) {
                    this
                } else {
                    val validIds = tracks.map { it.format_id }.toSet()
                    val seeded = selectedMultiAudioIds.filter { it in validIds }.toMutableList()
                    for (track in tracks) {
                        if (seeded.size >= 2) break
                        if (track.format_id !in seeded) seeded.add(track.format_id)
                    }
                    val nextDefault = defaultMultiAudioId?.takeIf { it in seeded } ?: seeded.firstOrNull()
                    val savedContainer = previousVideoContainerBeforeMultiAudio
                        ?: videoContainer.takeIf { !it.equals("mkv", ignoreCase = true) }
                        ?: "mp4"
                    copy(
                        multiAudioEnabled = true,
                        selectedMultiAudioIds = seeded,
                        defaultMultiAudioId = nextDefault,
                        previousVideoContainerBeforeMultiAudio = savedContainer,
                        videoContainer = "mkv",
                        container = if (downloadType == DownloadType.video) "mkv" else container,
                        compatibilityMode = false,
                    )
                }
            } else {
                val restored = previousVideoContainerBeforeMultiAudio ?: videoContainer
                copy(
                    multiAudioEnabled = false,
                    previousVideoContainerBeforeMultiAudio = null,
                    videoContainer = restored,
                    container = if (downloadType == DownloadType.video) restored else container,
                )
            }
        }
        is DownloadConfigEvent.ToggleMultiAudioTrack -> {
            if (event.formatId in selectedMultiAudioIds) {
                if (selectedMultiAudioIds.size <= 1) {
                    this
                } else {
                    val nextSelected = selectedMultiAudioIds - event.formatId
                    val nextDefault = if (defaultMultiAudioId == event.formatId) {
                        nextSelected.firstOrNull()
                    } else {
                        defaultMultiAudioId
                    }
                    copy(
                        selectedMultiAudioIds = nextSelected,
                        defaultMultiAudioId = nextDefault,
                    )
                }
            } else {
                val nextSelected = selectedMultiAudioIds + event.formatId
                val nextDefault = defaultMultiAudioId ?: event.formatId
                copy(
                    selectedMultiAudioIds = nextSelected,
                    defaultMultiAudioId = nextDefault,
                )
            }
        }
        is DownloadConfigEvent.SetDefaultMultiAudioTrack -> {
            val nextSelected = if (event.formatId in selectedMultiAudioIds) {
                selectedMultiAudioIds
            } else {
                selectedMultiAudioIds + event.formatId
            }
            copy(
                selectedMultiAudioIds = nextSelected,
                defaultMultiAudioId = event.formatId,
            )
        }
        is DownloadConfigEvent.ToggleAlsoDownloadAsAudio -> copy(
            alsoDownloadAsAudio = if (vaultMode) false else event.enabled
        )
        is DownloadConfigEvent.ToggleEmbedSubtitles -> copy(embedSubtitles = event.enabled)
        is DownloadConfigEvent.ToggleWriteSubtitles -> copy(writeSubtitles = event.enabled)
        is DownloadConfigEvent.ToggleWriteAutoSubtitles -> copy(writeAutoSubtitles = event.enabled)
        is DownloadConfigEvent.ToggleBurnSubtitles -> copy(burnSubtitles = event.enabled)
        is DownloadConfigEvent.SetSubtitleLanguages -> copy(subtitleLanguages = event.languages)
        is DownloadConfigEvent.ToggleEmbedThumbnail -> copy(embedThumbnail = event.enabled)
        is DownloadConfigEvent.ToggleSaveThumbnail -> copy(saveThumbnail = event.enabled)
        is DownloadConfigEvent.ToggleCropThumbnail -> copy(cropThumbnail = event.enabled)
        is DownloadConfigEvent.ToggleEmbedChapters -> copy(embedChapters = event.enabled)
        is DownloadConfigEvent.ToggleSplitByChapters -> copy(splitByChapters = event.enabled)
        is DownloadConfigEvent.ToggleEmbedLyrics -> copy(embedLyrics = event.enabled)
        is DownloadConfigEvent.ToggleEmbedTtml -> copy(embedTtml = event.enabled)
        is DownloadConfigEvent.ToggleSaveLrc -> copy(saveLrc = event.enabled)
        is DownloadConfigEvent.SetLyricsConfig -> copy(
            embedLyrics = event.embedLyrics,
            embedTtml = event.embedTtml,
            saveLrc = event.saveLrc,
            lyricsOffset = event.lyricsOffset,
            lyricsId = event.lyricsId,
            customLyricsFile = event.customLyricsFile,
        )
        is DownloadConfigEvent.ToggleSponsorBlock -> copy(
            sponsorBlock = event.enabled,
            sponsorBlockFilters = if (event.enabled && sponsorBlockFilters.isEmpty()) {
                listOf("sponsor", "intro", "outro", "selfpromo", "preview", "filler")
            } else if (!event.enabled) emptyList() else sponsorBlockFilters
        )
        is DownloadConfigEvent.SetSponsorBlockFilters -> copy(
            sponsorBlockFilters = event.filters,
            sponsorBlock = event.filters.isNotEmpty()
        )
        is DownloadConfigEvent.SetCutRange -> {
            val formattedSection = if (event.start.isNotBlank() || event.end.isNotBlank()) {
                val startStr = event.start.trim().ifBlank { "00:00:00" }
                val endStr = event.end.trim().ifBlank { duration.ifBlank { "99:99:99" } }
                "$startStr-$endStr"
            } else ""
            copy(cutStart = event.start, cutEnd = event.end, cutSections = formattedSection)
        }
        is DownloadConfigEvent.SetCutSections -> {
            val cleanSections = event.sections
                .split(";")
                .map { it.trim().removePrefix("*") }
                .filter { it.isNotBlank() }
                .joinToString(";")
            val firstPair = cleanSections.split(";").firstOrNull()?.split("-").orEmpty()
            copy(
                cutSections = cleanSections,
                cutStart = firstPair.getOrElse(0) { "" }.trim(),
                cutEnd = firstPair.getOrElse(1) { "" }.trim(),
            )
        }
        is DownloadConfigEvent.ToggleMergeCuts -> copy(mergeCuts = event.enabled)
        is DownloadConfigEvent.SetCropValues -> copy(cropValues = event.cropValues, cropEnabled = event.cropValues.isNotBlank())
        is DownloadConfigEvent.ToggleLiveFromStart -> copy(liveFromStart = event.enabled)
        is DownloadConfigEvent.SetWaitForVideoMinutes -> copy(waitForVideoMinutes = event.minutes)
        is DownloadConfigEvent.SetCustomCommand -> copy(customCommand = event.command)
        is DownloadConfigEvent.SetExtraCommands -> copy(extraCommands = event.commands)
        is DownloadConfigEvent.SetCustomFileNameTemplate -> copy(customFileNameTemplate = event.template)
        is DownloadConfigEvent.ToggleIncognito -> copy(incognito = event.enabled)
        is DownloadConfigEvent.ToggleVaultMode -> {
            val enableVault = event.enabled && downloadType == DownloadType.video
            copy(
                vaultMode = enableVault,
                incognito = if (enableVault) true else incognito,
                alsoDownloadAsAudio = if (enableVault) false else alsoDownloadAsAudio,
                saveThumbnail = if (enableVault) false else saveThumbnail,
                burnSubtitles = if (enableVault) false else burnSubtitles,
                splitByChapters = if (enableVault) false else splitByChapters,
                sponsorBlock = if (enableVault) false else sponsorBlock,
                sponsorBlockFilters = if (enableVault) emptyList() else sponsorBlockFilters,
                recodeVideo = if (enableVault) false else recodeVideo,
                liveFromStart = if (enableVault) false else liveFromStart,
                cutStart = if (enableVault) "" else cutStart,
                cutEnd = if (enableVault) "" else cutEnd,
                cutSections = if (enableVault) "" else cutSections,
                cropValues = if (enableVault) "" else cropValues,
                cropEnabled = if (enableVault) false else cropEnabled,
                extraCommands = if (enableVault) "" else extraCommands,
                multiAudioEnabled = if (enableVault) false else multiAudioEnabled,
                isScheduled = if (enableVault) false else isScheduled,
                scheduledTime = if (enableVault) 0L else scheduledTime,
            )
        }
        is DownloadConfigEvent.SetScheduled -> copy(isScheduled = event.scheduled, scheduledTime = event.time)
    }

    fun applyToDownloadItem(item: DownloadItem): DownloadItem {
        item.type = downloadType
        item.container = container
        if (selectedFormat != null) {
            item.format = selectedFormat
        }
        if (availableFormats.isNotEmpty()) {
            item.allFormats = availableFormats.toMutableList()
        }
        if (item.downloadPath.isBlank()) {
            item.downloadPath = when (downloadType) {
                DownloadType.audio -> com.deniscerri.ytdl.util.FileUtil.getDefaultAudioPath()
                DownloadType.video -> com.deniscerri.ytdl.util.FileUtil.getDefaultVideoPath()
                else -> com.deniscerri.ytdl.util.FileUtil.getDefaultCommandPath()
            }
        }

        // Cut / sections (store clean start-end pairs without leading '*'; YTDLPUtil adds '*')
        item.downloadSections = when {
            cutSections.isNotBlank() -> {
                cutSections.split(";")
                    .map { it.trim().removePrefix("*") }
                    .filter { it.isNotBlank() }
                    .joinToString(";")
            }
            cutStart.isNotBlank() || cutEnd.isNotBlank() -> {
                val startStr = cutStart.trim().ifBlank { "00:00:00" }
                val endStr = cutEnd.trim().ifBlank { item.duration.ifBlank { "99:99:99" } }
                "$startStr-$endStr"
            }
            else -> ""
        }
        item.mergeCuts = mergeCuts

        val effectiveVaultMode = vaultMode && downloadType == DownloadType.video
        item.SaveThumb = if (effectiveVaultMode) false else saveThumbnail
        item.incognito = incognito || effectiveVaultMode
        item.vaultMode = effectiveVaultMode
        if (effectiveVaultMode) {
            item.downloadSections = ""
        }

        if (customFileNameTemplate.isNotBlank()) {
            item.customFileNameTemplate = customFileNameTemplate
        }
        item.extraCommands = if (effectiveVaultMode) "" else extraCommands

        // Video Preferences
        item.videoPreferences.embedSubs = if (effectiveVaultMode) false else embedSubtitles
        item.videoPreferences.writeSubs = if (effectiveVaultMode) false else writeSubtitles
        item.videoPreferences.writeAutoSubs = if (effectiveVaultMode) false else writeAutoSubtitles
        item.videoPreferences.burnSubs = if (effectiveVaultMode) false else burnSubtitles
        item.videoPreferences.subsLanguages = subtitleLanguages
        item.videoPreferences.addChapters = embedChapters
        item.videoPreferences.splitByChapters = if (effectiveVaultMode) false else splitByChapters
        item.videoPreferences.embedThumbnail = embedThumbnail
        item.videoPreferences.removeAudio = removeAudio
        item.videoPreferences.alsoDownloadAsAudio = if (effectiveVaultMode) false else alsoDownloadAsAudio
        item.videoPreferences.recodeVideo = if (effectiveVaultMode) false else recodeVideo
        item.videoPreferences.compatibilityMode = compatibilityMode
        item.videoPreferences.liveFromStart = if (effectiveVaultMode) false else liveFromStart
        item.videoPreferences.waitForVideoMinutes = if (effectiveVaultMode) 0 else waitForVideoMinutes
        item.videoPreferences.cropValues = if (effectiveVaultMode) "" else cropValues
        if (!effectiveVaultMode && downloadType == DownloadType.video && !removeAudio && multiAudioEnabled && selectedMultiAudioIds.isNotEmpty()) {
            val orderedIds = buildList {
                defaultMultiAudioId?.takeIf { it in selectedMultiAudioIds }?.let { add(it) }
                selectedMultiAudioIds.forEach { id -> if (id !in this) add(id) }
            }
            item.videoPreferences.audioFormatIDs = ArrayList(orderedIds)
            if (orderedIds.size >= 2) {
                item.container = "mkv"
                item.videoPreferences.compatibilityMode = false
            }
        } else if (selectedAudioFormat != null) {
            item.videoPreferences.audioFormatIDs = arrayListOf(selectedAudioFormat.format_id)
        }
        item.videoPreferences.sponsorBlockFilters = if (effectiveVaultMode) arrayListOf() else ArrayList(sponsorBlockFilters)

        // Audio Preferences
        item.audioPreferences.bitrate = audioBitrate
        item.audioPreferences.embedThumb = embedThumbnail
        item.audioPreferences.cropThumb = cropThumbnail
        item.audioPreferences.embedLyrics = embedLyrics
        item.audioPreferences.embedTtml = embedTtml
        item.audioPreferences.saveLrc = saveLrc
        item.audioPreferences.lyricsId = lyricsId
        item.audioPreferences.lyricsOffset = lyricsOffset
        item.audioPreferences.customLyricsFile = customLyricsFile
        item.audioPreferences.splitByChapters = splitByChapters
        item.audioPreferences.sponsorBlockFilters = ArrayList(sponsorBlockFilters)

        if (downloadType == DownloadType.command && customCommand.isNotBlank()) {
            item.customFileNameTemplate = customCommand
        }

        if (isScheduled && scheduledTime > 0L) {
            item.downloadStartTime = scheduledTime
            item.status = com.deniscerri.ytdl.database.repository.DownloadRepository.Status.Scheduled.toString()
        }

        return item
    }

    companion object {
        fun fromDownloadItem(
            item: DownloadItem,
            genericAudioFormats: List<Format> = emptyList(),
            bestFetchedAudio: Format? = null,
            defaultVideoFormat: Format? = null,
            defaultAudioFormat: Format? = null,
            defaultCommandFormat: Format? = null,
            defaultVideoContainer: String = "mp4",
            defaultAudioContainer: String = "mp3",
        ): DownloadConfigState {
            val cleanSections = item.downloadSections
                .split(";")
                .map { it.trim().removePrefix("*") }
                .filter { it.isNotBlank() }
                .joinToString(";")
            val cutPair = if (cleanSections.isNotBlank()) {
                val parts = cleanSections.split(";").first().split("-")
                Pair(parts.getOrElse(0) { "" }.trim(), parts.getOrElse(1) { "" }.trim())
            } else {
                Pair("", "")
            }

            val isAudio = item.type == DownloadType.audio
            val isVideo = item.type == DownloadType.video
            val fetchedAudioList = item.allFormats.filter { it.isAudioOnlyFormat() }
            val multiTracks = distinctMultiAudioTracks(fetchedAudioList)
            val initMultiAudioEnabled = isVideo &&
                !item.videoPreferences.removeAudio &&
                item.videoPreferences.audioFormatIDs.size >= 2 &&
                multiTracks.size >= 2
            val initSelectedMultiAudioIds = if (initMultiAudioEnabled) {
                val trackIdSet = multiTracks.map { it.format_id }.toSet()
                item.videoPreferences.audioFormatIDs.filter { it in trackIdSet }
                    .ifEmpty { multiTracks.take(2).map { it.format_id } }
            } else {
                emptyList()
            }
            val initDefaultMultiAudioId = initSelectedMultiAudioIds.firstOrNull()
            val preferredAudioId = item.videoPreferences.audioFormatIDs.firstOrNull()
            val resolvedAudioFormat = if (item.allFormats.isNotEmpty()) {
                preferredAudioId?.let { id -> item.allFormats.find { it.format_id == id } }
                    ?: bestFetchedAudio
                    ?: fetchedAudioList.firstOrNull()
                    ?: genericAudioFormats.firstOrNull()
            } else {
                preferredAudioId?.let { id -> genericAudioFormats.find { it.format_id == id } }
                    ?: genericAudioFormats.firstOrNull()
            }

            val initVideoContainer = if (initMultiAudioEnabled) {
                "mkv"
            } else if (isVideo && item.container.isNotBlank() && !item.container.equals("Default", ignoreCase = true)) {
                item.container.lowercase()
            } else {
                defaultVideoContainer.lowercase().takeIf { it in listOf("mp4", "mkv", "webm") } ?: "mp4"
            }
            val initAudioContainer = if (isAudio && item.container.isNotBlank() && !item.container.equals("Default", ignoreCase = true)) {
                item.container.lowercase()
            } else {
                defaultAudioContainer.lowercase().takeIf { it in listOf("mp3", "m4a", "opus", "flac", "wav") } ?: "mp3"
            }
            val initVideoFormat = if (isVideo) item.format else defaultVideoFormat ?: item.allFormats.firstOrNull { !it.isAudioOnlyFormat() }
            val initAudioFormat = if (isAudio) item.format else defaultAudioFormat ?: resolvedAudioFormat
            val initCommandFormat = if (item.type == DownloadType.command) item.format else defaultCommandFormat

            return DownloadConfigState(
                url = item.url,
                title = item.title,
                author = item.author,
                duration = item.duration,
                thumbUrl = item.thumb,
                downloadType = item.type,
                selectedFormat = item.format,
                availableFormats = item.allFormats,
                selectedAudioFormat = resolvedAudioFormat,
                availableAudioFormats = fetchedAudioList,
                videoFormat = initVideoFormat,
                videoContainer = initVideoContainer,
                audioFormat = initAudioFormat,
                audioContainer = initAudioContainer,
                commandFormat = initCommandFormat,
                container = when {
                    isAudio -> initAudioContainer
                    isVideo -> initVideoContainer
                    else -> item.container.ifBlank { initVideoContainer }
                },
                audioBitrate = item.audioPreferences.bitrate.ifBlank { "320" },
                recodeVideo = item.videoPreferences.recodeVideo,
                compatibilityMode = if (initMultiAudioEnabled) false else item.videoPreferences.compatibilityMode,
                removeAudio = item.videoPreferences.removeAudio,
                multiAudioEnabled = initMultiAudioEnabled,
                selectedMultiAudioIds = initSelectedMultiAudioIds,
                defaultMultiAudioId = initDefaultMultiAudioId,
                previousVideoContainerBeforeMultiAudio = if (initMultiAudioEnabled) {
                    defaultVideoContainer.lowercase().takeIf { it in listOf("mp4", "webm") } ?: "mp4"
                } else null,
                alsoDownloadAsAudio = item.videoPreferences.alsoDownloadAsAudio,
                embedSubtitles = item.videoPreferences.embedSubs,
                writeSubtitles = item.videoPreferences.writeSubs,
                writeAutoSubtitles = item.videoPreferences.writeAutoSubs,
                burnSubtitles = item.videoPreferences.burnSubs,
                subtitleLanguages = item.videoPreferences.subsLanguages.ifBlank { ".*-orig" },
                embedThumbnail = if (isAudio) item.audioPreferences.embedThumb else item.videoPreferences.embedThumbnail,
                saveThumbnail = item.SaveThumb,
                cropThumbnail = item.audioPreferences.cropThumb ?: false,
                embedChapters = if (isVideo) item.videoPreferences.addChapters else false,
                splitByChapters = if (isAudio) item.audioPreferences.splitByChapters else item.videoPreferences.splitByChapters,
                embedLyrics = item.audioPreferences.embedLyrics,
                embedTtml = item.audioPreferences.embedTtml,
                saveLrc = item.audioPreferences.saveLrc,
                lyricsId = item.audioPreferences.lyricsId,
                lyricsOffset = item.audioPreferences.lyricsOffset,
                customLyricsFile = item.audioPreferences.customLyricsFile,
                sponsorBlock = item.videoPreferences.sponsorBlockFilters.isNotEmpty() || item.audioPreferences.sponsorBlockFilters.isNotEmpty(),
                sponsorBlockFilters = if (isAudio) item.audioPreferences.sponsorBlockFilters else item.videoPreferences.sponsorBlockFilters,
                cutStart = cutPair.first,
                cutEnd = cutPair.second,
                cutSections = cleanSections,
                mergeCuts = item.mergeCuts,
                cropEnabled = item.videoPreferences.cropValues.isNotBlank(),
                cropValues = item.videoPreferences.cropValues,
                liveFromStart = item.videoPreferences.liveFromStart,
                waitForVideoMinutes = item.videoPreferences.waitForVideoMinutes,
                customCommand = if (item.type == DownloadType.command) item.customFileNameTemplate else "",
                extraCommands = item.extraCommands,
                customFileNameTemplate = item.customFileNameTemplate,
                incognito = item.incognito,
                vaultMode = item.vaultMode,
                isScheduled = item.downloadStartTime > 0L,
                scheduledTime = item.downloadStartTime
            )
        }
    }
}

sealed interface DownloadConfigEvent {
    data class SelectDownloadType(val type: DownloadType) : DownloadConfigEvent
    data class SelectFormat(val format: Format) : DownloadConfigEvent
    data class SelectAudioFormat(val format: Format) : DownloadConfigEvent
    data class SetCommandFormat(val format: Format) : DownloadConfigEvent
    data class UpdateAvailableFormats(
        val formats: List<Format>,
        val preferredVideoFormat: Format? = null,
        val preferredAudioFormat: Format? = null,
        val genericAudioFormats: List<Format> = emptyList(),
    ) : DownloadConfigEvent
    data class SelectContainer(val container: String) : DownloadConfigEvent
    data class SelectAudioBitrate(val bitrate: String) : DownloadConfigEvent
    data class ToggleRecodeVideo(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleRecodeAudio(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleCompatibilityMode(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleRemoveAudio(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleMultiAudio(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleMultiAudioTrack(val formatId: String) : DownloadConfigEvent
    data class SetDefaultMultiAudioTrack(val formatId: String) : DownloadConfigEvent
    data class ToggleAlsoDownloadAsAudio(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleEmbedSubtitles(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleWriteSubtitles(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleWriteAutoSubtitles(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleBurnSubtitles(val enabled: Boolean) : DownloadConfigEvent
    data class SetSubtitleLanguages(val languages: String) : DownloadConfigEvent
    data class ToggleEmbedThumbnail(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleSaveThumbnail(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleCropThumbnail(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleEmbedChapters(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleSplitByChapters(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleEmbedLyrics(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleEmbedTtml(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleSaveLrc(val enabled: Boolean) : DownloadConfigEvent
    data class SetLyricsConfig(
        val embedLyrics: Boolean,
        val embedTtml: Boolean,
        val saveLrc: Boolean,
        val lyricsOffset: Long,
        val lyricsId: Long,
        val customLyricsFile: String,
    ) : DownloadConfigEvent
    data class ToggleSponsorBlock(val enabled: Boolean) : DownloadConfigEvent
    data class SetSponsorBlockFilters(val filters: List<String>) : DownloadConfigEvent
    data class SetCutRange(val start: String, val end: String) : DownloadConfigEvent
    data class SetCutSections(val sections: String) : DownloadConfigEvent
    data class ToggleMergeCuts(val enabled: Boolean) : DownloadConfigEvent
    data class SetCropValues(val cropValues: String) : DownloadConfigEvent
    data class ToggleLiveFromStart(val enabled: Boolean) : DownloadConfigEvent
    data class SetWaitForVideoMinutes(val minutes: Int) : DownloadConfigEvent
    data class SetCustomCommand(val command: String) : DownloadConfigEvent
    data class SetExtraCommands(val commands: String) : DownloadConfigEvent
    data class SetCustomFileNameTemplate(val template: String) : DownloadConfigEvent
    data class ToggleIncognito(val enabled: Boolean) : DownloadConfigEvent
    data class ToggleVaultMode(val enabled: Boolean) : DownloadConfigEvent
    data class SetScheduled(val scheduled: Boolean, val time: Long) : DownloadConfigEvent
}
