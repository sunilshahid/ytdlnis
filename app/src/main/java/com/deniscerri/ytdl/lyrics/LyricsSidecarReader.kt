package com.deniscerri.ytdl.lyrics

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File

/**
 * Finds same-name sidecar lyrics next to a local audio/video file, or inside the user's
 * configured Local Lyric Files SAF folder (`.lrc`, `.elrc`, `.ttml`, `.srt`, etc.).
 */
object LyricsSidecarReader {

    data class SidecarLyrics(val raw: String, val format: LyricsFormat, val file: File?)

    private val extensions = listOf("elrc", "lrc", "ttml", "ass", "vtt", "srt", "yrc", "qrc", "sylt", "txt")

    /** Matches the manual-import cap in LyricsViewModel so a misnamed multi-MB sibling file
     *  (e.g. a huge .txt) can't be read fully into memory. */
    private const val MAX_SIDECAR_BYTES = 2 * 1024 * 1024

    fun findInLocalFolder(
        context: Context,
        folderUriString: String?,
        title: String?,
        artist: String?,
        mediaUriString: String?
    ): SidecarLyrics? {
        if (folderUriString.isNullOrBlank()) return null
        val treeUri = runCatching { Uri.parse(folderUriString) }.getOrNull() ?: return null
        val root = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull() ?: return null
        if (!root.exists() || !root.isDirectory) return null

        val targetNames = buildList {
            localFile(context, mediaUriString)?.nameWithoutExtension?.lowercase()?.let { add(it) }
            val cleanTitle = title?.let(::normalizeMatchKey)?.takeIf { it.isNotBlank() }
            val cleanArtist = artist?.let(::normalizeMatchKey)?.takeIf { it.isNotBlank() }
            if (cleanTitle != null && cleanArtist != null) {
                add("$cleanArtist - $cleanTitle")
                add("$cleanTitle - $cleanArtist")
                add("${cleanArtist}_$cleanTitle")
            }
            if (cleanTitle != null) add(cleanTitle)
        }.distinct()
        if (targetNames.isEmpty()) return null

        val matched = findMatchingDocument(root, targetNames, depth = 0) ?: return null
        val raw = runCatching {
            if (matched.length() > MAX_SIDECAR_BYTES) return null
            context.contentResolver.openInputStream(matched.uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return null
        if (raw.isBlank()) return null
        val ext = matched.name?.substringAfterLast('.', "") ?: ""
        return SidecarLyrics(raw, formatFor(ext), null)
    }

    private fun findMatchingDocument(dir: DocumentFile, targets: List<String>, depth: Int): DocumentFile? {
        if (depth > 4) return null
        var best: DocumentFile? = null
        var bestExtScore = Int.MAX_VALUE
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return null
        for (child in children) {
            if (child.isDirectory) {
                findMatchingDocument(child, targets, depth + 1)?.let { return it }
            } else if (child.isFile) {
                val name = child.name ?: continue
                val dot = name.lastIndexOf('.')
                if (dot <= 0) continue
                val base = normalizeMatchKey(name.substring(0, dot))
                val ext = name.substring(dot + 1).lowercase()
                val extScore = extensions.indexOf(ext)
                if (extScore < 0) continue
                if (targets.any { t -> base == t || (t.length >= 4 && base.contains(t)) }) {
                    if (extScore < bestExtScore) {
                        bestExtScore = extScore
                        best = child
                    }
                }
            }
        }
        return best
    }

    private fun normalizeMatchKey(raw: String): String = raw
        .lowercase()
        .replace(Regex("""[\\/:*?"<>|]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

    fun find(context: Context? = null, uriString: String?, title: String? = null): SidecarLyrics? {
        val file = localFile(context, uriString) ?: return null
        val parent = file.parentFile ?: return null
        val baseName = file.nameWithoutExtension

        val candidates = mutableListOf<File>()
        extensions.forEach { ext ->
            candidates.add(File(parent, "$baseName.$ext"))
            candidates.add(File(parent, "$baseName.${ext.uppercase()}"))
        }
        if (!title.isNullOrBlank()) {
            // Metadata titles may contain path separators or illegal filename characters;
            // sanitize so we can never build a path outside the media directory.
            val safeTitle = title.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
            if (safeTitle.isNotBlank() && safeTitle != "." && safeTitle != "..") {
                extensions.forEach { ext ->
                    candidates.add(File(parent, "$safeTitle.$ext"))
                }
            }
        }

        val sibling = parent.listFiles()?.associateBy { it.name.lowercase() } ?: emptyMap()
        candidates.forEach { candidate ->
            val found = if (candidate.exists()) candidate else sibling[candidate.name.lowercase()]
            if (found != null && found.isFile) {
                val raw = readBounded(found) ?: return@forEach
                if (raw.isNotBlank()) {
                    return SidecarLyrics(raw, formatFor(found.extension), found)
                }
            }
        }
        return null
    }

    private fun readBounded(file: File): String? = runCatching {
        if (file.length() > MAX_SIDECAR_BYTES) return null
        file.readText()
    }.getOrNull()

    fun localFile(context: Context? = null, uriString: String?): File? {
        if (uriString.isNullOrBlank()) return null
        return when {
            uriString.startsWith("content://") -> null
            uriString.startsWith("file://") -> Uri.parse(uriString).path?.let(::File)
            else -> File(uriString)
        }?.takeIf { it.isFile }
    }

    private fun formatFor(extension: String): LyricsFormat = when (extension.lowercase()) {
        "elrc" -> LyricsFormat.LRC_A2
        "lrc" -> LyricsFormat.LRC
        "ttml" -> LyricsFormat.TTML
        "ass", "ssa" -> LyricsFormat.ASS
        "vtt" -> LyricsFormat.VTT
        "srt" -> LyricsFormat.SRT
        "yrc" -> LyricsFormat.YRC
        "qrc" -> LyricsFormat.QRC
        "sylt" -> LyricsFormat.SYLT
        else -> LyricsFormat.PLAIN
    }
}
