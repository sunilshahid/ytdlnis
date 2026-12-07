package com.deniscerri.ytdl.vault

import android.content.Context
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultDevicePepper
import com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
import com.deniscerri.ytdl.vault.crypto.VaultHeader
import com.deniscerri.ytdl.vault.crypto.VaultSidecarCrypto
import com.deniscerri.ytdl.vault.ingest.VaultPendingDownloadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages the app-private, backup-excluded directory layout for the Private Vault:
 * - `no_backup/vault/.nomedia`
 * - `no_backup/vault/vault_envelope.bin` (fixed 4096-byte opaque envelope)
 * - `no_backup/vault/cfg_0.bin` & `cfg_1.bin` (always-present 4096-byte opaque settings slots)
 * - `no_backup/vault/items/{uuid}.(video|meta|thumb|itemkey|wrap|fail|inflight).enc`
 *   (unified pool for primary items, decoy items, and indistinguishable chaff bundles)
 * - `no_backup/vault_tmp/{uuid}/` (isolated ephemeral Flow A yt-dlp/ffmpeg working dirs)
 */
object VaultStorage {

    private const val VAULT_DIR_NAME = "vault"
    private const val ITEMS_DIR_NAME = "items"
    private const val LEGACY_DECOY_ITEMS_DIR_NAME = "decoy_items"
    private const val TMP_DIR_NAME = "vault_tmp"
    private const val ENVELOPE_OPAQUE_FILE_NAME = "vault_envelope.bin"
    private const val ENVELOPE_LEGACY_FILE_NAME = "vault_envelope.json"
    private const val SETTINGS_SLOT_0_FILE_NAME = "cfg_0.bin"
    private const val SETTINGS_SLOT_1_FILE_NAME = "cfg_1.bin"
    private const val LEGACY_SETTINGS_FILE_NAME = "vault_settings.enc"
    private const val LEGACY_DECOY_SETTINGS_FILE_NAME = "decoy_settings.enc"

    private const val CHAFF_TARGET_COUNT = 3
    private const val VIDEO_HEAD_SHRED_BYTES = 65_536L

    private val activeJobTempUuids = ConcurrentHashMap.newKeySet<String>()

    // Serializes registration + removal so the startup sweep can never delete a staging dir
    // between a worker registering its UUID and creating the directory (and vice versa).
    private val tempDirLock = Any()

    /** Optional hook registered by VaultDownloadQueue so wipeEntireVault cancels vault downloads cleanly. */
    @Volatile
    var onWipeCancelQueue: ((Context) -> Unit)? = null

    fun vaultDir(context: Context): File =
        File(context.noBackupFilesDir, VAULT_DIR_NAME).apply {
            if (!exists()) mkdirs()
            ensureNoMedia(this)
        }

    /**
     * Unified encrypted items pool. Both primary and decoy vaults share `no_backup/vault/items/`
     * so an examiner inspecting flash storage cannot detect a hidden primary vault when decoy
     * mode is unlocked.
     */
    fun itemsDir(context: Context, @Suppress("UNUSED_PARAMETER") decoy: Boolean = false): File =
        File(vaultDir(context), ITEMS_DIR_NAME).apply {
            if (!exists()) mkdirs()
            ensureNoMedia(this)
        }

    /** Legacy directory only checked during transparent one-time migration into unified `items/`. */
    fun legacyDecoyItemsDir(context: Context): File =
        File(File(context.noBackupFilesDir, VAULT_DIR_NAME), LEGACY_DECOY_ITEMS_DIR_NAME)

    fun tempRootDir(context: Context): File =
        File(context.noBackupFilesDir, TMP_DIR_NAME).apply {
            if (!exists()) mkdirs()
            ensureNoMedia(this)
        }

    /** True when [uuid] is currently registered as an in-process vault job staging dir. */
    fun isJobActive(uuid: String): Boolean = activeJobTempUuids.contains(uuid)

    fun tempDirForJob(context: Context, jobUuid: String): File {
        synchronized(tempDirLock) {
            activeJobTempUuids.add(jobUuid)
            return File(tempRootDir(context), jobUuid).apply {
                if (!exists()) mkdirs()
                ensureNoMedia(this)
            }
        }
    }

    fun releaseTempDirForJob(context: Context, jobUuid: String) {
        synchronized(tempDirLock) {
            activeJobTempUuids.remove(jobUuid)
            runCatching { secureDeleteRecursively(File(tempRootDir(context), jobUuid)) }
        }
    }

    /** Opaque fixed-size 4096-byte binary envelope (`vault_envelope.bin`). */
    fun envelopeFile(context: Context): File =
        File(vaultDir(context), ENVELOPE_OPAQUE_FILE_NAME)

    /** Legacy plaintext JSON envelope kept solely for transparent one-time migration & shredding. */
    fun legacyEnvelopeFile(context: Context): File =
        File(vaultDir(context), ENVELOPE_LEGACY_FILE_NAME)

    /** Fixed-size 4096-byte opaque settings slot file (`cfg_0.bin` or `cfg_1.bin`). */
    fun settingsSlotFile(context: Context, slotIndex: Int): File =
        File(
            vaultDir(context),
            if (slotIndex == 1) SETTINGS_SLOT_1_FILE_NAME else SETTINGS_SLOT_0_FILE_NAME
        )

    /** Legacy settings filenames kept solely for transparent one-time migration & shredding. */
    fun legacySettingsFile(context: Context, decoy: Boolean = false): File =
        File(vaultDir(context), if (decoy) LEGACY_DECOY_SETTINGS_FILE_NAME else LEGACY_SETTINGS_FILE_NAME)

    /**
     * Ensures both `cfg_0.bin` and `cfg_1.bin` exist on disk at identical 4096-byte length,
     * initializing any absent slot with uniform cryptographic random chaff.
     */
    fun ensureBothSettingsSlotsExist(context: Context) {
        for (slot in 0..1) {
            val f = settingsSlotFile(context, slot)
            if (!f.exists() || f.length() != VaultSidecarCrypto.TARGET_SETTINGS_BYTES.toLong()) {
                runCatching {
                    val chaff = VaultCryptoPrimitives.randomBytes(VaultSidecarCrypto.TARGET_SETTINGS_BYTES)
                    f.writeBytes(chaff)
                    chaff.fill(0)
                    normalizeTimestamp(f)
                }
            }
        }
        normalizeTimestamp(vaultDir(context))
    }

    /**
     * Seeds indistinguishable random chaff bundles in `items/` (matching real `.video.enc`,
     * `.meta.enc`, `.thumb.enc`, `.itemkey.enc` sizes and epoch-0 timestamps) so undecryptable
     * bundles are always present even without a decoy vault.
     */
    fun seedChaffItemsIfNeeded(context: Context, count: Int = CHAFF_TARGET_COUNT) {
        runCatching {
            val dir = itemsDir(context)
            val existingMetaCount = dir.listFiles { _, name -> name.endsWith(".meta.enc") }?.size ?: 0
            if (existingMetaCount >= count) return
            val toCreate = count - existingMetaCount
            repeat(toCreate) {
                val uuid = UUID.randomUUID().toString()
                writeRandomFile(videoFile(dir, uuid), VaultHeader.PADDING_BOUNDARY_BYTES.toInt())
                writeRandomFile(metaFile(dir, uuid), VaultSidecarCrypto.TARGET_META_BYTES)
                writeRandomFile(thumbFile(dir, uuid), VaultSidecarCrypto.TARGET_THUMB_BYTES)
                writeRandomFile(itemKeyFile(dir, uuid), VaultSidecarCrypto.TARGET_ITEM_KEY_BYTES)
            }
            normalizeTimestamp(dir)
        }
    }

    private fun writeRandomFile(file: File, totalBytes: Int) {
        FileOutputStream(file).use { out ->
            var remaining = totalBytes
            while (remaining > 0) {
                val chunk = minOf(remaining, 65_536)
                val rnd = VaultCryptoPrimitives.randomBytes(chunk)
                out.write(rnd)
                remaining -= chunk
            }
            out.flush()
        }
        normalizeTimestamp(file)
    }

    /**
     * One-time migration moving any legacy `decoy_items/*` files into the unified `items/` pool
     * and securely removing the legacy `decoy_items/` folder so decoy structure never leaks on disk.
     */
    fun migrateLegacyDecoyDirIfPresent(context: Context) {
        runCatching {
            val legacyDir = legacyDecoyItemsDir(context)
            if (!legacyDir.exists() || !legacyDir.isDirectory) return
            val unified = itemsDir(context)
            legacyDir.listFiles()?.forEach { child ->
                if (child.isFile && child.name != ".nomedia") {
                    val dest = File(unified, child.name)
                    if (!dest.exists()) {
                        if (!child.renameTo(dest)) {
                            child.copyTo(dest, overwrite = true)
                            overwriteAndDelete(child)
                        }
                        normalizeTimestamp(dest)
                    } else {
                        overwriteAndDelete(child)
                    }
                }
            }
            secureDeleteRecursively(legacyDir)
            normalizeTimestamp(unified)
            normalizeTimestamp(vaultDir(context))
        }
    }

    fun normalizeTimestamp(file: File) {
        runCatching { file.setLastModified(0L) }
    }

    fun videoFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.video.enc")
    fun metaFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.meta.enc")
    fun thumbFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.thumb.enc")
    fun itemKeyFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.itemkey.enc")
    fun wrappedKeyFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.wrap.enc")
    fun failedNoticeFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.fail.enc")
    fun inFlightStubFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.inflight.enc")

    /**
     * Sweeps any orphaned `noBackupFilesDir/vault_tmp/<uuid>` staging folders left behind by a kill
     * or crash while skipping any job currently running in-process.
     */
    fun wipeOrphanedTempDirs(context: Context) {
        runCatching {
            val root = File(context.noBackupFilesDir, TMP_DIR_NAME)
            if (!root.exists()) return
            val children = root.listFiles() ?: return
            children.forEach { child ->
                if (child.name == ".nomedia") return@forEach
                synchronized(tempDirLock) {
                    if (child.isDirectory && isJobActive(child.name)) return@forEach
                    secureDeleteRecursively(child)
                }
            }
        }
    }

    /** Completely destroys every vault file, key sidecar, staging temp dir, pending queue, and keystore handle. */
    fun wipeEntireVault(context: Context) {
        VaultSessionManager.lockAndZeroize()
        runCatching { onWipeCancelQueue?.invoke(context) }
        runCatching { VaultBiometrics.deleteKey(context) }
        runCatching { VaultDevicePepper.deleteKey() }
        runCatching { VaultEnvelopeCodec.deleteKey() }
        runCatching { VaultPendingDownloadStore.clearAll() }
        runCatching {
            val appCtx = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { DBManager.getInstance(appCtx).downloadDao.deleteAllVaultDownloads() }
            }
        }
        // Cryptographically shred key sidecars, envelopes, settings, and video headers before deletion.
        runCatching { secureDeleteVaultDirectory(File(context.noBackupFilesDir, VAULT_DIR_NAME)) }
        synchronized(tempDirLock) {
            runCatching { secureDeleteRecursively(File(context.noBackupFilesDir, TMP_DIR_NAME)) }
            activeJobTempUuids.clear()
        }
    }

    fun ensureNoMedia(dir: File) {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val nomedia = File(dir, ".nomedia")
            if (!nomedia.exists()) nomedia.createNewFile()
            normalizeTimestamp(nomedia)
            normalizeTimestamp(dir)
        }
    }

    /**
     * Fast cryptographic head-shred (< 1 ms): overwrites the first [maxBytes] (64 KiB by default,
     * covering the entire 84-byte header + chunk 0) of a large encrypted video file with zeros and
     * syncs before deleting, so carved fragments cannot be decoded even if a vault key leaks later.
     */
    fun shredHeadAndDelete(file: File, maxBytes: Long = VIDEO_HEAD_SHRED_BYTES) {
        runCatching {
            if (!file.isFile) return
            val size = file.length()
            if (size > 0L) {
                val toOverwrite = minOf(size, maxBytes).toInt()
                RandomAccessFile(file, "rw").use { raf ->
                    raf.seek(0L)
                    raf.write(ByteArray(toOverwrite))
                    raf.fd.sync()
                }
            }
        }
        runCatching {
            if (!file.delete() && file.exists()) file.deleteOnExit()
        }
    }

    /**
     * Best-effort secure removal of a plaintext temp file or small key/metadata artifact:
     * overwrites its contents with zeros in 1 MiB chunks (flushed to storage) before deleting.
     */
    fun overwriteAndDelete(file: File) {
        runCatching {
            if (!file.isFile) return
            val size = file.length()
            if (size > 0L) {
                RandomAccessFile(file, "rw").use { raf ->
                    val zeros = ByteArray(minOf(size, 1L shl 20).toInt())
                    var written = 0L
                    while (written < size) {
                        val chunk = minOf(zeros.size.toLong(), size - written).toInt()
                        raf.write(zeros, 0, chunk)
                        written += chunk
                    }
                    raf.fd.sync()
                }
            }
        }
        runCatching {
            if (!file.delete() && file.exists()) file.deleteOnExit()
        }
    }

    private fun secureDeleteVaultDirectory(file: File) {
        if (!file.exists()) return
        if (file.isDirectory) {
            file.listFiles()?.forEach { secureDeleteVaultDirectory(it) }
            runCatching { file.delete() }
        } else if (file.isFile) {
            if (file.name.endsWith(".video.enc")) {
                shredHeadAndDelete(file)
            } else {
                overwriteAndDelete(file)
            }
        }
    }

    /** Depth-first removal where every regular file is overwritten before deletion. */
    private fun secureDeleteRecursively(file: File) {
        if (file.isDirectory) {
            file.listFiles()?.forEach { secureDeleteRecursively(it) }
        }
        if (file.isFile) {
            overwriteAndDelete(file)
        } else {
            runCatching { file.delete() }
        }
    }
}
