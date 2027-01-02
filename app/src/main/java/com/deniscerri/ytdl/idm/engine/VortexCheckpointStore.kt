package com.deniscerri.ytdl.idm.engine

import com.deniscerri.ytdl.idm.IdmMediaKind
import com.google.gson.Gson
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Atomic `.vortex.meta` persistence for Normal Vortex downloads (pause/resume & `LinkExpired`
 * link-refresh continuation).
 *
 * Security invariant:
 * - NEVER called for Private Vault jobs (`destinationVault == true` is 100% zero-disk).
 * - NEVER stores cookies, `Authorization` headers, or `poToken` values.
 */
object VortexCheckpointStore {

    private const val META_FILENAME = ".vortex.meta"
    private val gson = Gson()

    data class ByteRangeCheckpoint(
        val start: Long,
        val currentOffset: Long,
        val endInclusive: Long,
    )

    data class Checkpoint(
        val version: Int = 1,
        val kind: String = IdmMediaKind.VIDEO.name,
        val streamUrl: String = "",
        val audioUrl: String? = null,
        val pageUrl: String = "",
        val title: String = "",
        val filename: String = "",
        val container: String = "Default",
        val audioOnly: Boolean = false,
        val connections: Int = 8,
        val totalBytes: Long = -1L,
        val etag: String? = null,
        val lastModified: String? = null,
        val videoCodecHint: String = "",
        val audioCodecHint: String = "",
        val dashVideoRepId: String? = null,
        val dashAudioRepId: String? = null,
        val ranges: List<ByteRangeCheckpoint> = emptyList(),
        val completedVideoSegments: List<Int> = emptyList(),
        val completedAudioSegments: List<Int> = emptyList(),
        val totalVideoSegments: Int = 0,
        val totalAudioSegments: Int = 0,
        val updatedAtMs: Long = System.currentTimeMillis(),
    )

    fun metaFile(tempDir: File): File = File(tempDir, META_FILENAME)

    fun save(tempDir: File, checkpoint: Checkpoint) {
        if (!tempDir.exists()) tempDir.mkdirs()
        val target = metaFile(tempDir)
        val tmp = File(tempDir, "$META_FILENAME.tmp")
        val json = gson.toJson(checkpoint.copy(updatedAtMs = System.currentTimeMillis()))
        tmp.writeText(json, StandardCharsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(json, StandardCharsets.UTF_8)
            tmp.delete()
        }
    }

    fun load(tempDir: File): Checkpoint? {
        val target = metaFile(tempDir)
        if (!target.isFile) return null
        return runCatching {
            val text = target.readText(StandardCharsets.UTF_8)
            gson.fromJson(text, Checkpoint::class.java)
        }.getOrNull()
    }

    fun delete(tempDir: File) {
        runCatching { metaFile(tempDir).delete() }
        runCatching { File(tempDir, "$META_FILENAME.tmp").delete() }
    }
}
