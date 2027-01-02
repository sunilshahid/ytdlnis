package com.deniscerri.ytdl.cb

import android.content.Context
import com.deniscerri.ytdl.vault.VaultStorage
import com.deniscerri.ytdl.vault.VaultTheftSensitivity
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

/**
 * App-private, backup-excluded storage for Confidential Browser:
 * - `no_backup/cb_vault/.nomedia`
 * - `no_backup/cb_vault/cb_meta.json` (minimal pre-unlock flags only; zero browsing history/URLs)
 * - `no_backup/cb_vault/cb_envelope.json` (Standalone Argon2id envelope, only when authMode == STANDALONE)
 * - `no_backup/cb_vault/c_{slot}.bin` (AES-256-GCM encrypted [CbEncryptedSettings])
 * - `no_backup/cb_vault/s_{slot}.bin` (AES-256-GCM encrypted [CbPersistedState]: cookies/bookmarks/fireproof/tabs)
 * - `no_backup/cb_gecko_tmp/` (ephemeral GeckoView profile dir scrubbed on burn & startup)
 */
object CbStorage {

    private const val CB_DIR_NAME = "cb_vault"
    private const val GECKO_TMP_DIR_NAME = "cb_gecko_tmp"
    private const val GECKO_PROFILES_DIR_NAME = "cb_gecko_profiles"
    private const val PUBLIC_META_FILE = "cb_meta.json"
    private const val STANDALONE_ENVELOPE_FILE = "cb_envelope.json"

    private val gson = Gson()
    private val ioLock = Any()

    fun rootDir(context: Context): File {
        val dir = File(context.noBackupFilesDir, CB_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) {
            runCatching { nomedia.createNewFile() }
        }
        return dir
    }

    fun geckoTempDir(context: Context): File {
        val dir = File(context.noBackupFilesDir, GECKO_TMP_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) {
            runCatching { nomedia.createNewFile() }
        }
        return dir
    }

    /**
     * Per-slot isolated GeckoView profile directory (`no_backup/cb_gecko_profiles/{slotId}`) so
     * Primary and Decoy sessions never share Gecko prefs, certs, or extension storage (CRIT-02).
     * Note: provides ephemeral profile isolation + verified post-shutdown scrub, not zero-disk
     * guarantee while Gecko is running.
     */
    fun geckoProfileDir(context: Context, slot: CbProfileSlot): File {
        val root = File(context.noBackupFilesDir, GECKO_PROFILES_DIR_NAME)
        if (!root.exists()) root.mkdirs()
        val nomedia = File(root, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
        val slotDir = File(root, slot.slotId)
        if (!slotDir.exists()) slotDir.mkdirs()
        return slotDir
    }

    private fun publicMetaFile(context: Context): File = File(rootDir(context), PUBLIC_META_FILE)
    private fun envelopeFile(context: Context): File = File(rootDir(context), STANDALONE_ENVELOPE_FILE)
    private fun settingsFile(context: Context, slot: CbProfileSlot): File =
        File(rootDir(context), "c_${slot.slotId}.bin")
    private fun stateFile(context: Context, slot: CbProfileSlot): File =
        File(rootDir(context), "s_${slot.slotId}.bin")

    sealed class CbPublicMetaLoadState {
        data class Loaded(val meta: CbPublicMeta) : CbPublicMetaLoadState()
        data object Missing : CbPublicMetaLoadState()
        data class Corrupted(val reason: String) : CbPublicMetaLoadState()
    }

    fun isInitialized(context: Context): Boolean = loadPublicMeta(context).initialized

    /**
     * Explicitly distinguishes missing vs corrupted `cb_meta.json` (HIGH-14) so a damaged metadata
     * file is never silently treated as an uninitialized browser and overwritten by Setup.
     */
    fun loadPublicMetaState(context: Context): CbPublicMetaLoadState =
        loadPublicMetaStateInDir(rootDir(context))

    internal fun loadPublicMetaStateInDir(dir: File): CbPublicMetaLoadState = synchronized(ioLock) {
        val file = File(dir, PUBLIC_META_FILE)
        if (!file.exists()) return CbPublicMetaLoadState.Missing
        return try {
            val obj = JsonParser.parseString(file.readText(StandardCharsets.UTF_8)).asJsonObject
            CbPublicMetaLoadState.Loaded(parsePublicMeta(obj))
        } catch (t: Throwable) {
            CbPublicMetaLoadState.Corrupted(t.message ?: t.javaClass.simpleName)
        }
    }

    fun loadPublicMeta(context: Context): CbPublicMeta =
        when (val state = loadPublicMetaState(context)) {
            is CbPublicMetaLoadState.Loaded -> state.meta
            else -> CbPublicMeta()
        }

    fun savePublicMeta(context: Context, meta: CbPublicMeta) = synchronized(ioLock) {
        val bytes = gson.toJson(meta).toByteArray(StandardCharsets.UTF_8)
        atomicWrite(publicMetaFile(context), bytes)
    }

    fun loadStandaloneEnvelope(context: Context): CbStandaloneEnvelope? = synchronized(ioLock) {
        val file = envelopeFile(context)
        if (!file.exists()) return null
        return runCatching {
            val obj = JsonParser.parseString(file.readText(StandardCharsets.UTF_8)).asJsonObject
            parseStandaloneEnvelope(obj)
        }.getOrNull()
    }

    fun saveStandaloneEnvelope(context: Context, envelope: CbStandaloneEnvelope) = synchronized(ioLock) {
        val bytes = gson.toJson(envelope).toByteArray(StandardCharsets.UTF_8)
        atomicWrite(envelopeFile(context), bytes)
    }

    /**
     * Loads and authenticates encrypted settings for [slot].
     * Returns defaults when the file does not exist yet; throws if decryption/MAC fails
     * (e.g., tampering or wrong BDK).
     */
    fun loadEncryptedSettings(
        context: Context,
        bdk: ByteArray,
        slot: CbProfileSlot,
    ): CbEncryptedSettings = loadEncryptedSettingsInDir(rootDir(context), bdk, slot)

    internal fun loadEncryptedSettingsInDir(
        dir: File,
        bdk: ByteArray,
        slot: CbProfileSlot,
    ): CbEncryptedSettings = synchronized(ioLock) {
        val file = File(dir, "c_${slot.slotId}.bin")
        if (!file.exists()) return CbEncryptedSettings()
        val blob = file.readBytes()
        val plain = CbCryptoEngine.decryptBlob(bdk, "${slot.aadLabel}:settings", blob)
        try {
            val json = String(plain, StandardCharsets.UTF_8)
            val obj = JsonParser.parseString(json).asJsonObject
            parseEncryptedSettings(obj)
        } finally {
            plain.fill(0)
        }
    }

    fun saveEncryptedSettings(
        context: Context,
        bdk: ByteArray,
        slot: CbProfileSlot,
        settings: CbEncryptedSettings,
    ) = saveEncryptedSettingsInDir(rootDir(context), bdk, slot, settings)

    internal fun saveEncryptedSettingsInDir(
        dir: File,
        bdk: ByteArray,
        slot: CbProfileSlot,
        settings: CbEncryptedSettings,
    ) = synchronized(ioLock) {
        val plain = gson.toJson(settings).toByteArray(StandardCharsets.UTF_8)
        try {
            val blob = CbCryptoEngine.encryptBlob(bdk, "${slot.aadLabel}:settings", plain)
            atomicWrite(File(dir, "c_${slot.slotId}.bin"), blob)
        } finally {
            plain.fill(0)
        }
    }

    fun loadPersistedState(
        context: Context,
        bdk: ByteArray,
        slot: CbProfileSlot,
    ): CbPersistedState = loadPersistedStateInDir(rootDir(context), bdk, slot)

    internal fun loadPersistedStateInDir(
        dir: File,
        bdk: ByteArray,
        slot: CbProfileSlot,
    ): CbPersistedState = synchronized(ioLock) {
        val file = File(dir, "s_${slot.slotId}.bin")
        if (!file.exists()) return CbPersistedState()
        val blob = file.readBytes()
        val plain = CbCryptoEngine.decryptBlob(bdk, "${slot.aadLabel}:state", blob)
        try {
            val json = String(plain, StandardCharsets.UTF_8)
            val obj = JsonParser.parseString(json).asJsonObject
            parsePersistedState(obj)
        } finally {
            plain.fill(0)
        }
    }

    fun savePersistedState(
        context: Context,
        bdk: ByteArray,
        slot: CbProfileSlot,
        state: CbPersistedState,
    ) = savePersistedStateInDir(rootDir(context), bdk, slot, state)

    internal fun savePersistedStateInDir(
        dir: File,
        bdk: ByteArray,
        slot: CbProfileSlot,
        state: CbPersistedState,
    ) = synchronized(ioLock) {
        val plain = gson.toJson(state).toByteArray(StandardCharsets.UTF_8)
        try {
            val blob = CbCryptoEngine.encryptBlob(bdk, "${slot.aadLabel}:state", plain)
            atomicWrite(File(dir, "s_${slot.slotId}.bin"), blob)
        } finally {
            plain.fill(0)
        }
    }

    fun shredSessionState(context: Context, slot: CbProfileSlot) =
        shredSessionStateInDir(rootDir(context), slot)

    internal fun shredSessionStateInDir(dir: File, slot: CbProfileSlot) = synchronized(ioLock) {
        val file = File(dir, "s_${slot.slotId}.bin")
        if (file.exists()) {
            VaultStorage.overwriteAndDelete(file, renameAfterZero = false)
        }
    }

    /**
     * Scrubs ephemeral GeckoView config, cache, and temp spill directories (`cb_gecko_tmp/`,
     * `cacheDir/mozilla/`, `cacheDir/gecko_temp/`) without touching encrypted vaults or Primary
     * extension profile. When [scrubSlotProfile] is non-null (e.g., Decoy Fire Burn), also
     * shreds that slot's isolated Gecko profile directory (CRIT-02).
     */
    fun scrubEphemeralGeckoDir(
        context: Context,
        scrubSlotProfile: CbProfileSlot? = null,
    ) {
        val tmpDir = File(context.noBackupFilesDir, GECKO_TMP_DIR_NAME)
        if (tmpDir.exists()) deleteRecursivelyShredded(tmpDir)

        val geckoCache = File(context.cacheDir, "mozilla")
        if (geckoCache.exists()) deleteRecursivelyShredded(geckoCache)

        val geckoTemp = File(context.cacheDir, "gecko_temp")
        if (geckoTemp.exists()) deleteRecursivelyShredded(geckoTemp)

        if (scrubSlotProfile != null) {
            val slotDir = File(File(context.noBackupFilesDir, GECKO_PROFILES_DIR_NAME), scrubSlotProfile.slotId)
            if (slotDir.exists()) deleteRecursivelyShredded(slotDir)
        }
    }

    /**
     * Permanently wipes all Confidential Browser metadata, envelopes, encrypted blobs, isolated
     * Gecko profiles, legacy `filesDir/mozilla/` profile, and Gecko cache/temp dirs (CRIT-02).
     */
    fun wipeAllBrowserData(context: Context) = synchronized(ioLock) {
        scrubEphemeralGeckoDir(context)
        val profilesDir = File(context.noBackupFilesDir, GECKO_PROFILES_DIR_NAME)
        if (profilesDir.exists()) deleteRecursivelyShredded(profilesDir)
        val legacyMozilla = File(context.filesDir, "mozilla")
        if (legacyMozilla.exists()) deleteRecursivelyShredded(legacyMozilla)
        val dir = File(context.noBackupFilesDir, CB_DIR_NAME)
        if (dir.exists()) deleteRecursivelyShredded(dir)
    }

    private fun deleteRecursivelyShredded(target: File) {
        if (!target.exists()) return
        if (target.isDirectory) {
            target.listFiles()?.forEach { child ->
                deleteRecursivelyShredded(child)
            }
            target.delete()
        } else {
            VaultStorage.overwriteAndDelete(target, renameAfterZero = false)
        }
    }

    private fun atomicWrite(dest: File, bytes: ByteArray) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.flush()
                VaultStorage.syncFileDescriptor(fos.fd, allowUnsupported = false)
            }
            if (!tmp.renameTo(dest)) {
                if (dest.exists()) dest.delete()
                check(tmp.renameTo(dest)) { "Failed to atomically move ${tmp.name} -> ${dest.name}" }
            }
        } catch (t: Throwable) {
            runCatching { if (tmp.exists()) VaultStorage.overwriteAndDelete(tmp, renameAfterZero = false) }
            throw t
        }
    }

    // --- Explicit version-safe JsonObject parsers (immune to Gson null-default hazards) ---

    private fun JsonObject.str(key: String, default: String = ""): String =
        get(key)?.takeIf { !it.isJsonNull }?.asString ?: default

    private fun JsonObject.bool(key: String, default: Boolean): Boolean =
        get(key)?.takeIf { !it.isJsonNull }?.asBoolean ?: default

    private fun JsonObject.int(key: String, default: Int): Int =
        get(key)?.takeIf { !it.isJsonNull }?.asInt ?: default

    private fun JsonObject.long(key: String, default: Long): Long =
        get(key)?.takeIf { !it.isJsonNull }?.asLong ?: default

    private inline fun <reified E : Enum<E>> JsonObject.enumVal(key: String, default: E): E {
        val raw = str(key, "")
        return enumValues<E>().firstOrNull { it.name == raw } ?: default
    }

    internal fun parsePublicMeta(obj: JsonObject): CbPublicMeta = CbPublicMeta(
        schemaVersion = obj.int("schemaVersion", CbPublicMeta.CURRENT_SCHEMA_VERSION),
        initialized = obj.bool("initialized", false),
        authMode = obj.enumVal("authMode", CbAuthMode.LINKED_TO_VAULT),
        dockPosition = obj.enumVal("dockPosition", CbDockPosition.BOTTOM),
        vpnReminderEnabled = obj.bool("vpnReminderEnabled", true),
        vpnKillSwitchEnabled = obj.bool("vpnKillSwitchEnabled", false),
        theftSensitivity = obj.enumVal("theftSensitivity", VaultTheftSensitivity.BALANCED),
    )

    internal fun parseStandaloneEnvelope(obj: JsonObject): CbStandaloneEnvelope = CbStandaloneEnvelope(
        version = obj.int("version", 1),
        kdf = obj.str("kdf", CbStandaloneEnvelope.KDF_ARGON2ID),
        kdfIterations = obj.int("kdfIterations", 3),
        kdfMemoryKiB = obj.int("kdfMemoryKiB", 65_536),
        kdfParallelism = obj.int("kdfParallelism", 4),
        saltB64 = obj.str("saltB64"),
        wrappedBdkIvB64 = obj.str("wrappedBdkIvB64"),
        wrappedBdkCtB64 = obj.str("wrappedBdkCtB64"),
        recoverySaltB64 = obj.str("recoverySaltB64"),
        recoveryWrappedBdkIvB64 = obj.str("recoveryWrappedBdkIvB64"),
        recoveryWrappedBdkCtB64 = obj.str("recoveryWrappedBdkCtB64"),
        failedAttempts = obj.int("failedAttempts", 0),
        lockoutUntilMs = obj.long("lockoutUntilMs", 0L),
        lockoutScheduledAtMs = obj.long("lockoutScheduledAtMs", 0L),
        lockoutUntilElapsedMs = obj.long("lockoutUntilElapsedMs", 0L),
        lockoutBootCount = obj.int("lockoutBootCount", -1),
        createdAtMs = obj.long("createdAtMs", 0L),
    )

    internal fun parseEncryptedSettings(obj: JsonObject): CbEncryptedSettings {
        val rawSchema = obj.int("schemaVersion", 1)
        val rawAutoLock = obj.int("autoLockSeconds", 0)
        // Migrate legacy v1 default (60s) to Immediate (0s) so leaving via Recents locks reliably.
        val migratedAutoLock = if (rawSchema < 2 && rawAutoLock == 60) 0 else rawAutoLock
        return CbEncryptedSettings(
            schemaVersion = maxOf(rawSchema, CbEncryptedSettings.CURRENT_SCHEMA_VERSION),
            searchEngine = obj.enumVal("searchEngine", CbSearchEngine.DUCKDUCKGO),
            customSearchUrl = obj.str("customSearchUrl", ""),
            liveSearchSuggestions = obj.bool("liveSearchSuggestions", false),
            storageMode = obj.enumVal("storageMode", CbStorageMode.EPHEMERAL),
            persistCookies = obj.bool("persistCookies", true),
            persistBookmarks = obj.bool("persistBookmarks", true),
            persistTabs = obj.bool("persistTabs", false),
            fireBehavior = obj.enumVal("fireBehavior", CbFireBehavior.DIRECT_BURN),
            keepBookmarksOnFire = obj.bool("keepBookmarksOnFire", true),
            downloadAction = obj.enumVal("downloadAction", CbDownloadAction.ASK_CONFIG_SHEET),
            dontFetchData = obj.bool("dontFetchData", false),
            downloadDestination = obj.enumVal("downloadDestination", CbDownloadDestination.PRIVATE_VAULT),
            downloadEngine = obj.enumVal("downloadEngine", CbDownloadEngine.YT_DLP),
            vortexConnections = obj.int("vortexConnections", 8).coerceIn(1, 16),
            vortexDeepSniffing = obj.bool("vortexDeepSniffing", true),
            directPresetQuality = obj.int("directPresetQuality", 1080),
            directPresetAudioOnly = obj.bool("directPresetAudioOnly", false),
            tabViewStyle = obj.enumVal("tabViewStyle", CbTabViewStyle.PRIVACY_CARDS),
            dohProvider = obj.enumVal("dohProvider", CbDohProvider.OFF),
            strictAntiFingerprinting = obj.bool("strictAntiFingerprinting", false),
            autoLockSeconds = migratedAutoLock,
            allowExternalLinks = obj.bool("allowExternalLinks", false),
            clipboardAutoClear = obj.bool("clipboardAutoClear", true),
            desktopModeDefault = obj.bool("desktopModeDefault", false),
            screenshotProtectionEnabled = obj.bool("screenshotProtectionEnabled", true),
            safeBrowsingEnabled = obj.bool("safeBrowsingEnabled", true),
        )
    }

    internal fun parsePersistedState(obj: JsonObject): CbPersistedState {
        val cookies = buildList {
            obj.getAsJsonArray("cookies")?.forEach { el ->
                val c = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val exp = c.get("expiresAtEpochSec")?.takeIf { !it.isJsonNull }?.asLong
                add(
                    CbCookieEntry(
                        name = c.str("name"),
                        value = c.str("value"),
                        domain = c.str("domain"),
                        path = c.str("path", "/"),
                        expiresAtEpochSec = exp,
                        secure = c.bool("secure", true),
                        httpOnly = c.bool("httpOnly", false),
                        sameSite = c.str("sameSite", "lax"),
                        firstPartyDomain = c.str("firstPartyDomain"),
                        partitionTopLevelSite = c.str("partitionTopLevelSite"),
                    )
                )
            }
        }
        val bookmarks = buildList {
            obj.getAsJsonArray("bookmarks")?.forEach { el ->
                val b = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                add(
                    CbBookmarkEntry(
                        id = b.str("id"),
                        title = b.str("title"),
                        url = b.str("url"),
                        addedAtMs = b.long("addedAtMs", 0L),
                    )
                )
            }
        }
        val fireproof = linkedSetOf<String>()
        obj.getAsJsonArray("fireproofDomains")?.forEach { el ->
            el.takeIf { !it.isJsonNull }?.asString?.let { d ->
                val norm = CbDomainMatcher.normalizeDomain(d)
                if (norm.isNotEmpty()) fireproof.add(norm)
            }
        }
        val tabs = buildList {
            obj.getAsJsonArray("tabs")?.forEach { el ->
                val t = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                add(
                    CbTabSnapshot(
                        id = t.str("id"),
                        url = t.str("url"),
                        title = t.str("title"),
                        isActive = t.bool("isActive", false),
                    )
                )
            }
        }
        return CbPersistedState(
            schemaVersion = obj.int("schemaVersion", 1),
            cookies = cookies,
            bookmarks = bookmarks,
            fireproofDomains = fireproof,
            tabs = tabs,
            updatedAtMs = obj.long("updatedAtMs", 0L),
        )
    }
}
