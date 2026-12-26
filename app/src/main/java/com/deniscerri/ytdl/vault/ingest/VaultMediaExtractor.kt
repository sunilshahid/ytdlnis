package com.deniscerri.ytdl.vault.ingest

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultSessionManager
import java.io.Closeable
import java.io.File
import kotlin.concurrent.thread

/**
 * Extracts video duration, dimensions, MIME type, and an encrypted-ready WebP thumbnail strictly
 * in memory without staging plaintext previews.
 */
object VaultMediaExtractor {

    private const val THUMB_MAX_DIM = 512

    data class ExtractedMetadata(
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val mimeType: String?,
        val embeddedTitle: String?,
        val thumbnailWebp: ByteArray?
    )

    fun extractFromFile(file: File): ExtractedMetadata {
        val retriever = MediaMetadataRetriever()
        var durationMs = 0L
        var width = 0
        var height = 0
        var mimeType: String? = null
        var embeddedTitle: String? = null
        var bitmap: Bitmap? = null

        try {
            retriever.setDataSource(file.absolutePath)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            mimeType = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            embeddedTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            bitmap = extractScaledFrame(retriever)
        } catch (_: Throwable) {
            // A missing thumbnail can be retried after unlock.
        } finally {
            runCatching { retriever.release() }
        }



        val webp = bitmap?.let { bmp ->
            try {
                VaultRepository.encodeThumbnailWebp(bmp)
            } finally {
                bmp.recycle()
            }
        }

        return ExtractedMetadata(
            durationMs = durationMs,
            width = width,
            height = height,
            mimeType = mimeType,
            embeddedTitle = embeddedTitle?.takeIf { it.isNotBlank() },
            thumbnailWebp = webp
        )
    }

    fun extractFromUri(context: Context, uri: Uri): ExtractedMetadata {
        val retriever = MediaMetadataRetriever()
        var durationMs = 0L
        var width = 0
        var height = 0
        var mimeType: String? = null
        var embeddedTitle: String? = null
        var bitmap: Bitmap? = null

        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                retriever.setDataSource(pfd.fileDescriptor)
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0
                mimeType = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                embeddedTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                bitmap = extractScaledFrame(retriever)
            }
        } catch (_: Throwable) {
            // Ignore; callers treat nullable fields gracefully.
        } finally {
            runCatching { retriever.release() }
        }

        val webp = bitmap?.let { bmp ->
            try {
                VaultRepository.encodeThumbnailWebp(bmp)
            } finally {
                bmp.recycle()
            }
        }

        return ExtractedMetadata(
            durationMs = durationMs,
            width = width,
            height = height,
            mimeType = mimeType,
            embeddedTitle = embeddedTitle?.takeIf { it.isNotBlank() },
            thumbnailWebp = webp
        )
    }

    fun readEncryptedPreview(source: MediaDataSource): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(source)
            extractScaledFrame(retriever)
        } finally {
            runCatching { retriever.release() }
        }
    }

    // Retry unsupported platform codecs using only authenticated input and anonymous pipes.
    // A non-streamable container may still need a placeholder. Never spool it to disk.
    fun readPipedPreview(source: MediaDataSource, generation: Long): Bitmap? {
        if (!VaultSessionManager.isGenerationActive(generation)) return null
        val ffmpeg = RuntimeManager.ffmpegLocation
        if (!ffmpeg.isAvailable) return null
        val process = ProcessBuilder(
            ffmpeg.executable.absolutePath, "-nostdin", "-hide_banner", "-loglevel", "quiet",
            "-protocol_whitelist", "pipe", "-threads", "2", "-i", "pipe:0",
            "-map", "0:v:0", "-frames:v", "1", "-an",
            "-vf", "scale=$THUMB_MAX_DIM:$THUMB_MAX_DIM:force_original_aspect_ratio=decrease",
            "-c:v", "mjpeg", "-f", "image2pipe", "pipe:1"
        ).apply {
            environment().putAll(RuntimeManager.getEnvironment())
            environment().remove("FFREPORT")
        }.start()
        val stop = Closeable {
            if (Build.VERSION.SDK_INT >= 26) process.destroyForcibly() else process.destroy()
        }
        var timeout: Thread? = null
        try {
            if (!VaultSessionManager.registerActiveResource(stop, generation)) return null
            timeout = thread(isDaemon = true, name = "VaultPreviewTimeout") {
                try {
                    Thread.sleep(10_000)
                    stop.close()
                } catch (_: InterruptedException) {
                    // Decoder already finished.
                }
            }
            thread(isDaemon = true, name = "VaultPreviewInput") {
                val buffer = ByteArray(64 * 1024)
                try {
                    process.outputStream.use { sink ->
                        var position = 0L
                        while (position < 32L * 1024 * 1024 && VaultSessionManager.isGenerationActive(generation)) {
                            val count = source.readAt(position, buffer, 0, buffer.size)
                            if (count <= 0) break
                            sink.write(buffer, 0, count)
                            position += count
                        }
                    }
                } catch (_: Exception) {
                    // Early pipe closure is normal once FFmpeg has one frame.
                } finally {
                    buffer.fill(0)
                }
            }
            val jpeg = ByteArray(1024 * 1024)
            try {
                var length = 0
                process.inputStream.use { input ->
                    while (length < jpeg.size) {
                        val count = input.read(jpeg, length, jpeg.size - length)
                        if (count <= 0) break
                        length += count
                    }
                }
                if (length == 0 || length == jpeg.size || process.waitFor() != 0 ||
                    !VaultSessionManager.isGenerationActive(generation)) return null
                return BitmapFactory.decodeByteArray(jpeg, 0, length)
            } finally {
                jpeg.fill(0)
            }
        } finally {
            timeout?.interrupt()
            runCatching { stop.close() }
            VaultSessionManager.unregisterActiveResource(stop)
            runCatching { process.errorStream.close() }
            runCatching { process.inputStream.close() }
            runCatching { process.outputStream.close() }
        }
    }

    private fun extractScaledFrame(retriever: MediaMetadataRetriever): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                1_000_000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                THUMB_MAX_DIM,
                THUMB_MAX_DIM
            ) ?: retriever.getScaledFrameAtTime(
                0L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                THUMB_MAX_DIM,
                THUMB_MAX_DIM
            )
        } else {
            @Suppress("DEPRECATION")
            retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: Throwable) {
        null
    }

}
