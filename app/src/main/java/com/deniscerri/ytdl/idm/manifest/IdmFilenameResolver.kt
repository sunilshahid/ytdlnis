package com.deniscerri.ytdl.idm.manifest

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure-Kotlin safe media filename resolver combining RFC 6266/5987 `Content-Disposition`,
 * page title, URL path basename, and container extension while stripping path-traversal or
 * illegal Android/FAT32 characters.
 */
object IdmFilenameResolver {

    private val INVALID_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val MULTI_SPACE = Regex("""\s+""")
    private val MEDIA_EXTS = setOf("mp4", "m4v", "mkv", "webm", "mov", "flv", "ts", "m4a", "mp3", "opus", "ogg", "aac", "flac", "wav")

    fun resolve(
        preferredTitle: String?,
        suggestedFilename: String?,
        url: String,
        targetExt: String,
    ): String {
        val cleanExt = targetExt.trim().trimStart('.').lowercase(Locale.ROOT).ifBlank { "mp4" }

        val fromSuggested = suggestedFilename?.trim()
            ?.takeIf { it.isNotBlank() && !isGenericManifestName(it) }
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
        val fromTitle = preferredTitle?.trim()
            ?.takeIf { it.isNotBlank() && it != "New Tab" }
        val fromUrl = extractUrlBasename(url)
            ?.takeIf { !isGenericManifestName(it) }
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')

        val candidateRaw = fromSuggested ?: fromTitle ?: fromUrl
            ?: "video_${System.currentTimeMillis() % 100_000}"

        val existingExt = candidateRaw.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val stem = if (existingExt in MEDIA_EXTS && candidateRaw.contains('.')) {
            candidateRaw.substringBeforeLast('.')
        } else {
            candidateRaw
        }

        val sanitizedStem = stem
            .replace("..", "_")
            .replace(INVALID_CHARS, "_")
            .replace(MULTI_SPACE, " ")
            .trim(' ', '.', '_', '-')
            .take(120)
            .ifBlank { "media" }

        return "$sanitizedStem.$cleanExt"
    }

    private fun extractUrlBasename(url: String): String? {
        val path = runCatching { URI.create(url).rawPath }.getOrNull().orEmpty()
        val last = path.substringAfterLast('/').trim()
        if (last.isEmpty()) return null
        return runCatching { URLDecoder.decode(last, StandardCharsets.UTF_8.name()) }.getOrDefault(last)
    }

    private fun isGenericManifestName(name: String): Boolean {
        val lower = name.substringAfterLast('/').lowercase(Locale.ROOT)
        return lower in setOf(
            "master.m3u8", "index.m3u8", "playlist.m3u8", "chunklist.m3u8",
            "manifest.mpd", "index.mpd", "stream.mpd", "videoplayback", "media", "video",
        )
    }
}
