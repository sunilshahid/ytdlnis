package com.deniscerri.ytdl.vault

import android.graphics.Bitmap
import androidx.annotation.StringRes
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.audio.EqualizerState
import com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig
import com.deniscerri.ytdl.ui.play.device.DeviceSort
import com.deniscerri.ytdl.util.SortCategory
import com.deniscerri.ytdl.util.SortOrderLabels
import com.deniscerri.ytdl.vault.crypto.VaultArgon2
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultHeader
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Encrypted sidecar payload (`{uuid}.meta.enc`). Never written in plaintext outside RAM. */
data class VaultItemMeta(
    val id: String,
    val title: String,
    val originalFileName: String,
    val durationMs: Long,
    val filesizeBytes: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val dateAddedMs: Long,
    val sourceUrl: String = "",
    val notes: String = "",
    val cipherVersion: Int = VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5,
    val originalFilePath: String = "",
    val originalDir: String = "",
    val fromDownloadHistory: Boolean = false,
    val author: String = "",
    val website: String = "",
    val thumbUrl: String = "",
    val durationText: String = "",
    val formatJson: String = "",
    val historyTimeSec: Long = 0L,
    val downloadId: Long = 0L,
    val lastPositionMs: Long = 0L,
) {
    fun toJsonString(): String = JsonObject().apply {
        addProperty("id", id)
        addProperty("title", title)
        addProperty("originalFileName", originalFileName)
        addProperty("durationMs", durationMs)
        addProperty("filesizeBytes", filesizeBytes)
        addProperty("width", width)
        addProperty("height", height)
        addProperty("mimeType", mimeType)
        addProperty("dateAddedMs", dateAddedMs)
        addProperty("sourceUrl", sourceUrl)
        addProperty("notes", notes)
        addProperty("cipherVersion", cipherVersion)
        addProperty("originalFilePath", originalFilePath)
        addProperty("originalDir", originalDir)
        addProperty("fromDownloadHistory", fromDownloadHistory)
        addProperty("author", author)
        addProperty("website", website)
        addProperty("thumbUrl", thumbUrl)
        addProperty("durationText", durationText)
        addProperty("formatJson", formatJson)
        addProperty("historyTimeSec", historyTimeSec)
        addProperty("downloadId", downloadId)
        addProperty("lastPositionMs", lastPositionMs)
    }.toString()

    companion object {
        private fun JsonObject.str(key: String, default: String = ""): String =
            get(key)?.takeIf { !it.isJsonNull }?.asString ?: default

        private fun JsonObject.lng(key: String, default: Long = 0L): Long =
            get(key)?.takeIf { !it.isJsonNull }?.asLong ?: default

        private fun JsonObject.intVal(key: String, default: Int = 0): Int =
            get(key)?.takeIf { !it.isJsonNull }?.asInt ?: default

        private fun JsonObject.boolVal(key: String, default: Boolean = false): Boolean =
            get(key)?.takeIf { !it.isJsonNull }?.asBoolean ?: default

        fun fromJsonString(raw: String): VaultItemMeta {
            val o = JsonParser.parseString(raw).asJsonObject
            return VaultItemMeta(
                id = o.get("id").asString,
                title = o.str("title", "Untitled"),
                originalFileName = o.str("originalFileName", ""),
                durationMs = o.lng("durationMs", 0L),
                filesizeBytes = o.lng("filesizeBytes", 0L),
                width = o.intVal("width", 0),
                height = o.intVal("height", 0),
                mimeType = o.str("mimeType", "video/mp4"),
                dateAddedMs = o.lng("dateAddedMs", System.currentTimeMillis()),
                sourceUrl = o.str("sourceUrl", ""),
                notes = o.str("notes", ""),
                cipherVersion = o.intVal("cipherVersion", VaultHeader.VERSION_GCM_CHUNKS),
                originalFilePath = o.str("originalFilePath", ""),
                originalDir = o.str("originalDir", ""),
                fromDownloadHistory = o.boolVal("fromDownloadHistory", false),
                author = o.str("author", ""),
                website = o.str("website", ""),
                thumbUrl = o.str("thumbUrl", ""),
                durationText = o.str("durationText", ""),
                formatJson = o.str("formatJson", ""),
                historyTimeSec = o.lng("historyTimeSec", 0L),
                downloadId = o.lng("downloadId", 0L),
                lastPositionMs = o.lng("lastPositionMs", 0L),
            )
        }
    }
}

/**
 * Sealed encrypted notice (`{uuid}.fail.enc` or orphaned `{uuid}.inflight.enc`) stored inside
 * `vault/items/` via the vault's public ingest key when a Direct-to-Vault download fails or is
 * interrupted by OS process death. Only decryptable after unlocking the primary vault.
 */
data class VaultFailedDownload(
    val id: String,
    val url: String,
    val title: String,
    val author: String = "",
    val duration: String = "",
    val website: String = "",
    val thumb: String = "",
    val formatJson: String = "",
    val originalDir: String = "",
    val errorReason: String = "",
    val failedAtMs: Long = System.currentTimeMillis(),
    val container: String = "",
    val removeAudio: Boolean = false,
    val audioFormatIds: List<String> = emptyList(),
    val observeSourceId: Long? = null,
    val observeDedupToken: String? = null,
    val forceUseCookies: Boolean = false,
    val isolateFromMainAppSession: Boolean = false,
    val useOutsideAppCookies: Boolean = false,
) {
    fun toJsonString(): String = JsonObject().apply {
        addProperty("id", id)
        addProperty("url", url)
        addProperty("title", title)
        addProperty("author", author)
        addProperty("duration", duration)
        addProperty("website", website)
        addProperty("thumb", thumb)
        addProperty("formatJson", formatJson)
        addProperty("originalDir", originalDir)
        addProperty("errorReason", errorReason)
        addProperty("failedAtMs", failedAtMs)
        if (container.isNotBlank()) addProperty("container", container)
        if (removeAudio) addProperty("removeAudio", true)
        if (audioFormatIds.isNotEmpty()) {
            val arr = JsonArray()
            audioFormatIds.forEach { if (it.isNotBlank()) arr.add(it) }
            if (arr.size() > 0) add("audioFormatIds", arr)
        }
        if (observeSourceId != null) addProperty("observeSourceId", observeSourceId)
        if (!observeDedupToken.isNullOrBlank()) addProperty("observeDedupToken", observeDedupToken)
        if (forceUseCookies) addProperty("forceUseCookies", true)
        if (isolateFromMainAppSession) addProperty("isolateFromMainAppSession", true)
        if (useOutsideAppCookies) addProperty("useOutsideAppCookies", true)
    }.toString()

    companion object {
        private fun JsonObject.str(key: String, default: String = ""): String =
            get(key)?.takeIf { !it.isJsonNull }?.asString ?: default

        private fun JsonObject.lng(key: String, default: Long = 0L): Long =
            get(key)?.takeIf { !it.isJsonNull }?.asLong ?: default

        fun fromJsonString(raw: String): VaultFailedDownload {
            val o = JsonParser.parseString(raw).asJsonObject
            return VaultFailedDownload(
                id = o.str("id"),
                url = o.str("url"),
                title = o.str("title"),
                author = o.str("author"),
                duration = o.str("duration"),
                website = o.str("website"),
                thumb = o.str("thumb"),
                formatJson = o.str("formatJson"),
                originalDir = o.str("originalDir"),
                errorReason = o.str("errorReason"),
                failedAtMs = o.lng("failedAtMs", System.currentTimeMillis()),
                container = o.str("container"),
                removeAudio = o.get("removeAudio")?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
                audioFormatIds = o.get("audioFormatIds")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.mapNotNull { el -> el.takeIf { !it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotEmpty() } }
                    ?: emptyList(),
                observeSourceId = o.get("observeSourceId")?.takeIf { !it.isJsonNull }?.asLong,
                observeDedupToken = o.get("observeDedupToken")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() },
                forceUseCookies = o.get("forceUseCookies")?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
                isolateFromMainAppSession = o.get("isolateFromMainAppSession")?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
                useOutsideAppCookies = o.get("useOutsideAppCookies")?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
            )
        }
    }
}

/** In-memory gallery presentation item (disposed on lock). */
data class VaultUiItem(
    val meta: VaultItemMeta,
    val thumbnail: Bitmap?
)

enum class VaultLayoutMode(@param:StringRes val labelRes: Int) {
    LIST(R.string.list),
    GRID(R.string.grid)
}

enum class VaultSortBy(@param:StringRes val labelRes: Int, val category: SortCategory) {
    DATE(R.string.device_sort_date, SortCategory.DATE_TIME),
    TITLE(R.string.device_sort_title, SortCategory.ALPHABETICAL),
    LENGTH(R.string.duration, SortCategory.DURATION),
    SIZE(R.string.file_size, SortCategory.SIZE),
    RESOLUTION(R.string.device_sort_resolution, SortCategory.MAGNITUDE),
    AUTHOR(R.string.author, SortCategory.ALPHABETICAL),
    WEBSITE(R.string.vault_sort_website, SortCategory.ALPHABETICAL)
}

enum class VaultField(@param:StringRes val labelRes: Int) {
    RESOLUTION(R.string.device_sort_resolution),
    SIZE(R.string.file_size),
    DATE(R.string.device_sort_date),
    DURATION(R.string.duration),
    AUTHOR(R.string.author),
    WEBSITE(R.string.vault_sort_website)
}

fun compareVaultMeta(
    first: VaultItemMeta,
    second: VaultItemMeta,
    sortBy: VaultSortBy,
    descending: Boolean
): Int {
    val primary = when (sortBy) {
        VaultSortBy.DATE -> first.dateAddedMs.compareTo(second.dateAddedMs)
        VaultSortBy.TITLE -> SortOrderLabels.compareStrings(first.title, second.title)
        VaultSortBy.LENGTH -> first.durationMs.compareTo(second.durationMs)
        VaultSortBy.SIZE -> first.filesizeBytes.compareTo(second.filesizeBytes)
        VaultSortBy.RESOLUTION -> (first.width.toLong() * first.height).compareTo(
            second.width.toLong() * second.height
        )
        VaultSortBy.AUTHOR -> SortOrderLabels.compareStrings(first.author, second.author)
        VaultSortBy.WEBSITE -> SortOrderLabels.compareStrings(first.website, second.website)
    }
    return SortOrderLabels.applyDirection(primary, descending) {
        if (sortBy.category == SortCategory.ALPHABETICAL) {
            second.dateAddedMs.compareTo(first.dateAddedMs)
        } else {
            SortOrderLabels.compareStrings(first.title, second.title)
        }
    }
}

fun sortVaultItems(
    items: List<VaultUiItem>,
    sortBy: VaultSortBy,
    descending: Boolean
): List<VaultUiItem> = items.sortedWith { a, b ->
    compareVaultMeta(a.meta, b.meta, sortBy, descending)
}

enum class VaultPickerSortBy(@param:StringRes val labelRes: Int, val category: SortCategory) {
    DATE(R.string.device_sort_date, SortCategory.DATE_TIME),
    TITLE(R.string.device_sort_title, SortCategory.ALPHABETICAL),
    LENGTH(R.string.duration, SortCategory.DURATION),
    SIZE(R.string.file_size, SortCategory.SIZE),
    RESOLUTION(R.string.device_sort_resolution, SortCategory.MAGNITUDE),
    PATH(R.string.device_sort_path, SortCategory.ALPHABETICAL);

    fun toDeviceSort(): DeviceSort = when (this) {
        DATE -> DeviceSort.DATE
        TITLE -> DeviceSort.TITLE
        LENGTH -> DeviceSort.LENGTH
        SIZE -> DeviceSort.SIZE
        RESOLUTION -> DeviceSort.RESOLUTION
        PATH -> DeviceSort.PATH
    }
}

enum class VaultPickerField(@param:StringRes val labelRes: Int) {
    PATH(R.string.device_sort_path),
    SIZE(R.string.file_size),
    DATE(R.string.device_sort_date),
    DURATION(R.string.duration),
    RESOLUTION(R.string.device_sort_resolution)
}

enum class VaultTheftSensitivity {
    BALANCED,
    STRICT,
    OFF,
}

enum class VaultVideoEndBehavior(val label: String, val summary: String) {
    EXIT_TO_VAULT(
        label = "Exit to open Vault",
        summary = "Close the player and return to your unlocked Vault gallery",
    ),
    PLAY_NEXT_THEN_EXIT(
        label = "Play next, then exit",
        summary = "Play the next Vault video, then exit after the last one",
    ),
    PLAY_NEXT_LOOP(
        label = "Play next (loop playlist)",
        summary = "Advance through Vault videos and loop back to the first",
    ),
    STAY_PAUSED(
        label = "Stay paused",
        summary = "Stay on the final frame without exiting or advancing",
    ),
}

/** Tuning snapshot for the dedicated Vault download queue & yt-dlp fragment concurrency. */
data class VaultDownloadTuning(
    val concurrentDownloads: Int = VaultSettings.DEFAULT_CONCURRENT_DOWNLOADS,
    val concurrentFragments: Int = VaultSettings.DEFAULT_CONCURRENT_FRAGMENTS,
)

/** Encrypted user settings stored inside opaque 4096-byte `cfg_0.bin` / `cfg_1.bin` slot files. */
data class VaultSettings(
    val autoWipeThreshold: Int = DEFAULT_AUTO_WIPE_THRESHOLD,
    val stealthMode: Boolean = false,
    val keepOpenOnPlayerBack: Boolean = false,
    val biometricsEnabled: Boolean = false,
    val passwordManagerEnabled: Boolean = false,
    val resetCooldownEnabled: Boolean = true,
    val screenshotProtectionEnabled: Boolean = true,
    val inactivityLockSeconds: Int = DEFAULT_INACTIVITY_LOCK_SEC,
    val theftLockSensitivity: VaultTheftSensitivity = VaultTheftSensitivity.BALANCED,
    val deviceBoundEnabled: Boolean = false,
    val keyfileEnabled: Boolean = false,
    /** Stored strictly inside primary encrypted settings — never exposed in vault_envelope.bin. */
    val decoyConfigured: Boolean = false,
    /** Dedicated Private Vault queue concurrency (1..5), independent of public DownloadQueue. */
    val concurrentDownloads: Int = DEFAULT_CONCURRENT_DOWNLOADS,
    /** Dedicated Private Vault yt-dlp `-N` fragment concurrency (1..16). */
    val concurrentFragments: Int = DEFAULT_CONCURRENT_FRAGMENTS,
    /** Encrypted Vault player live in-video seekbar scrub preview toggle (true = live seek while dragging, false = timestamp pill only). */
    val liveScrubPreview: Boolean = true,
    /** Encrypted Vault player remaining-time toggle (isolated from public SharedPreferences). */
    val showRemainingTime: Boolean = false,
    /** Encrypted Vault player subtitle toggle (isolated from public SharedPreferences). */
    val subtitleEnabled: Boolean = false,
    /** Encrypted Vault player preferred subtitle language (isolated from public SharedPreferences). */
    val subtitleLang: String = "",
    /** Encrypted Vault player end-of-video action (defaults to returning to the open Vault gallery). */
    val videoEndBehavior: VaultVideoEndBehavior = VaultVideoEndBehavior.EXIT_TO_VAULT,
    /** Encrypted Vault player 3-second countdown pill toggle for both Exit and Play Next. */
    val endCountdownEnabled: Boolean = true,
    /** Encrypted Vault player private opt-in for applying the in-app 10-band Equalizer in RAM. */
    val equalizerEnabled: Boolean = false,
    /**
     * Fully isolated 10-band Equalizer state stored strictly inside encrypted Vault settings
     * (`cfg_0.bin` / `cfg_1.bin`). Never shares curves, presets, or toggles with public EQ.
     */
    val vaultEqualizerState: EqualizerState = EqualizerState(enabled = equalizerEnabled, applyToVideo = true),
    /**
     * Fully isolated Vault Video Player Seekbar Style stored strictly inside encrypted Vault
     * settings (`cfg_0.bin` / `cfg_1.bin`). Never reads from or writes to public preferences.
     */
    val seekbarStyle: SeekbarStyleConfig = SeekbarStyleConfig.DEFAULT_VAULT,
    val layoutMode: VaultLayoutMode = VaultLayoutMode.GRID,
    val sortBy: VaultSortBy = VaultSortBy.DATE,
    val sortDescending: Boolean = true,
    val visibleFields: Set<VaultField> = DEFAULT_VISIBLE_FIELDS,
    val pickerLayoutMode: VaultLayoutMode = VaultLayoutMode.GRID,
    val pickerSortBy: VaultPickerSortBy = VaultPickerSortBy.DATE,
    val pickerSortDescending: Boolean = true,
    val pickerVisibleFields: Set<VaultPickerField> = DEFAULT_PICKER_VISIBLE_FIELDS
) {
    fun withResetViewOptions(): VaultSettings = copy(
        layoutMode = VaultLayoutMode.GRID,
        sortBy = VaultSortBy.DATE,
        sortDescending = true,
        visibleFields = DEFAULT_VISIBLE_FIELDS
    )

    fun toJsonString(): String = JsonObject().apply {
        addProperty("autoWipeThreshold", autoWipeThreshold)
        addProperty("stealthMode", stealthMode)
        addProperty("keepOpenOnPlayerBack", keepOpenOnPlayerBack)
        addProperty("biometricsEnabled", biometricsEnabled)
        addProperty("passwordManagerEnabled", passwordManagerEnabled)
        addProperty("resetCooldownEnabled", resetCooldownEnabled)
        addProperty("screenshotProtectionEnabled", screenshotProtectionEnabled)
        addProperty("inactivityLockSeconds", inactivityLockSeconds)
        addProperty("theftLockSensitivity", theftLockSensitivity.name)
        addProperty("deviceBoundEnabled", deviceBoundEnabled)
        addProperty("keyfileEnabled", keyfileEnabled)
        addProperty("decoyConfigured", decoyConfigured)
        addProperty("concurrentDownloads", concurrentDownloads.coerceIn(1, MAX_CONCURRENT_DOWNLOADS))
        addProperty("concurrentFragments", concurrentFragments.coerceIn(1, MAX_CONCURRENT_FRAGMENTS))
        addProperty("liveScrubPreview", liveScrubPreview)
        addProperty("showRemainingTime", showRemainingTime)
        addProperty("subtitleEnabled", subtitleEnabled)
        addProperty("subtitleLang", subtitleLang)
        addProperty("videoEndBehavior", videoEndBehavior.name)
        addProperty("endCountdownEnabled", endCountdownEnabled)
        val sanitizedEq = vaultEqualizerState.copy(
            enabled = equalizerEnabled,
            applyToVideo = true,
            perDeviceProfilesEnabled = false,
            deviceProfiles = emptyMap(),
            customPresets = vaultEqualizerState.customPresets.takeLast(MAX_VAULT_EQ_PRESETS),
        )
        addProperty("equalizerEnabled", sanitizedEq.enabled)
        add("vaultEqualizerState", sanitizedEq.toJsonObject())
        add("seekbarStyle", seekbarStyle.toJsonObject())
        addProperty("layoutMode", layoutMode.name)
        addProperty("sortBy", sortBy.name)
        addProperty("sortDescending", sortDescending)
        val arr = JsonArray()
        visibleFields.forEach { arr.add(it.name) }
        add("visibleFields", arr)
        addProperty("pickerLayoutMode", pickerLayoutMode.name)
        addProperty("pickerSortBy", pickerSortBy.name)
        addProperty("pickerSortDescending", pickerSortDescending)
        val pickerArr = JsonArray()
        pickerVisibleFields.forEach { pickerArr.add(it.name) }
        add("pickerVisibleFields", pickerArr)
    }.toString()

    companion object {
        /** New vaults default to Auto-Wipe Off so 24-hour anti-sabotage protection is not bypassed. */
        const val DEFAULT_AUTO_WIPE_THRESHOLD = 0
        /** Preserved fallback only when deserializing pre-update blobs that omitted `autoWipeThreshold`. */
        const val LEGACY_DEFAULT_AUTO_WIPE_THRESHOLD = 10
        const val DEFAULT_INACTIVITY_LOCK_SEC = 120
        const val DEFAULT_CONCURRENT_DOWNLOADS = 1
        const val MIN_CONCURRENT_DOWNLOADS = 1
        const val MAX_CONCURRENT_DOWNLOADS = 5
        const val DEFAULT_CONCURRENT_FRAGMENTS = 1
        const val MIN_CONCURRENT_FRAGMENTS = 1
        const val MAX_CONCURRENT_FRAGMENTS = 16
        /** Keeps serialized encrypted settings comfortably inside the 4096-byte opaque `cfg_*.bin` slot. */
        const val MAX_VAULT_EQ_PRESETS = 12
        val DEFAULT_VISIBLE_FIELDS: Set<VaultField> = setOf(
            VaultField.RESOLUTION,
            VaultField.SIZE
        )
        val DEFAULT_PICKER_VISIBLE_FIELDS: Set<VaultPickerField> = setOf(
            VaultPickerField.PATH,
            VaultPickerField.SIZE
        )

        fun fromJsonString(raw: String): VaultSettings {
            val o = JsonParser.parseString(raw).asJsonObject
            fun optInt(key: String, def: Int): Int =
                o.get(key)?.takeIf { !it.isJsonNull }?.asInt ?: def
            fun optBool(key: String, def: Boolean): Boolean =
                o.get(key)?.takeIf { !it.isJsonNull }?.asBoolean ?: def
            fun optStr(key: String, def: String): String =
                o.get(key)?.takeIf { !it.isJsonNull }?.asString ?: def

            val fields = if (o.has("visibleFields") && o.get("visibleFields").isJsonArray) {
                val arr = o.getAsJsonArray("visibleFields")
                buildSet {
                    for (el in arr) {
                        if (!el.isJsonNull) {
                            runCatching { VaultField.valueOf(el.asString) }.getOrNull()?.let(::add)
                        }
                    }
                }
            } else {
                DEFAULT_VISIBLE_FIELDS
            }
            val pickerFields = if (o.has("pickerVisibleFields") && o.get("pickerVisibleFields").isJsonArray) {
                val arr = o.getAsJsonArray("pickerVisibleFields")
                buildSet {
                    for (el in arr) {
                        if (!el.isJsonNull) {
                            runCatching { VaultPickerField.valueOf(el.asString) }.getOrNull()?.let(::add)
                        }
                    }
                }
            } else {
                DEFAULT_PICKER_VISIBLE_FIELDS
            }
            val legacyEqEnabled = optBool("equalizerEnabled", false)
            val parsedVaultEq = o.get("vaultEqualizerState")
                ?.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?.let { eqJson ->
                    val parsed = EqualizerState.fromJsonObject(eqJson)
                    parsed.copy(
                        applyToVideo = true,
                        perDeviceProfilesEnabled = false,
                        deviceProfiles = emptyMap(),
                        customPresets = parsed.customPresets.takeLast(MAX_VAULT_EQ_PRESETS),
                    )
                }
                ?: EqualizerState(enabled = legacyEqEnabled, applyToVideo = true)
            return VaultSettings(
                autoWipeThreshold = optInt("autoWipeThreshold", LEGACY_DEFAULT_AUTO_WIPE_THRESHOLD),
                stealthMode = optBool("stealthMode", false),
                keepOpenOnPlayerBack = optBool("keepOpenOnPlayerBack", false),
                biometricsEnabled = optBool("biometricsEnabled", false),
                passwordManagerEnabled = optBool("passwordManagerEnabled", false),
                resetCooldownEnabled = optBool("resetCooldownEnabled", true),
                screenshotProtectionEnabled = optBool("screenshotProtectionEnabled", true),
                inactivityLockSeconds = optInt("inactivityLockSeconds", DEFAULT_INACTIVITY_LOCK_SEC),
                theftLockSensitivity = runCatching {
                    VaultTheftSensitivity.valueOf(optStr("theftLockSensitivity", VaultTheftSensitivity.BALANCED.name))
                }.getOrDefault(VaultTheftSensitivity.BALANCED),
                deviceBoundEnabled = optBool("deviceBoundEnabled", false),
                keyfileEnabled = optBool("keyfileEnabled", false),
                decoyConfigured = optBool("decoyConfigured", false),
                concurrentDownloads = optInt("concurrentDownloads", DEFAULT_CONCURRENT_DOWNLOADS)
                    .coerceIn(1, MAX_CONCURRENT_DOWNLOADS),
                concurrentFragments = optInt("concurrentFragments", DEFAULT_CONCURRENT_FRAGMENTS)
                    .coerceIn(1, MAX_CONCURRENT_FRAGMENTS),
                liveScrubPreview = optBool("liveScrubPreview", true),
                showRemainingTime = optBool("showRemainingTime", false),
                subtitleEnabled = optBool("subtitleEnabled", false),
                subtitleLang = optStr("subtitleLang", ""),
                videoEndBehavior = runCatching {
                    VaultVideoEndBehavior.valueOf(optStr("videoEndBehavior", VaultVideoEndBehavior.EXIT_TO_VAULT.name))
                }.getOrDefault(VaultVideoEndBehavior.EXIT_TO_VAULT),
                endCountdownEnabled = optBool("endCountdownEnabled", true),
                equalizerEnabled = parsedVaultEq.enabled,
                vaultEqualizerState = parsedVaultEq,
                seekbarStyle = SeekbarStyleConfig.fromJsonObject(
                    o.get("seekbarStyle")?.takeIf { it.isJsonObject }?.asJsonObject,
                    SeekbarStyleConfig.DEFAULT_VAULT,
                ),
                layoutMode = runCatching {
                    VaultLayoutMode.valueOf(optStr("layoutMode", VaultLayoutMode.GRID.name))
                }.getOrDefault(VaultLayoutMode.GRID),
                sortBy = runCatching {
                    VaultSortBy.valueOf(optStr("sortBy", VaultSortBy.DATE.name))
                }.getOrDefault(VaultSortBy.DATE),
                sortDescending = optBool("sortDescending", true),
                visibleFields = fields,
                pickerLayoutMode = runCatching {
                    VaultLayoutMode.valueOf(optStr("pickerLayoutMode", VaultLayoutMode.GRID.name))
                }.getOrDefault(VaultLayoutMode.GRID),
                pickerSortBy = runCatching {
                    VaultPickerSortBy.valueOf(optStr("pickerSortBy", VaultPickerSortBy.DATE.name))
                }.getOrDefault(VaultPickerSortBy.DATE),
                pickerSortDescending = optBool("pickerSortDescending", true),
                pickerVisibleFields = pickerFields
            )
        }
    }
}

/**
 * Unlabeled symmetric key-wrap slot inside a v3 [VaultEnvelope].
 * Both slots have identical structure, lengths, and AES-GCM wrapping with zero password hash
 * and zero primary/decoy labels — making real, decoy, and chaff slots forensically indistinguishable.
 */
data class VaultKeySlot(
    val saltB64: String,
    val wrappedDekIvB64: String,
    val wrappedDekCtB64: String,
    /** Optional per-slot KDF metadata so upgrading Primary KDF never breaks an existing Decoy slot. */
    val kdfAlgorithm: String? = null,
    val kdfIterations: Int? = null,
    val argon2MemoryKiB: Int? = null,
    val argon2Iterations: Int? = null,
    val argon2Parallelism: Int? = null,
    /** True only for legacy v1/v2 Decoy slots migrated into v3 (wrapped with DECOY_WRAP_AAD, VA-H15). */
    val legacyHkdfDecoy: Boolean = false,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("s", saltB64)
        addProperty("i", wrappedDekIvB64)
        addProperty("c", wrappedDekCtB64)
        if (!kdfAlgorithm.isNullOrBlank()) addProperty("ka", kdfAlgorithm)
        if (kdfIterations != null) addProperty("ki", kdfIterations)
        if (argon2MemoryKiB != null) addProperty("am", argon2MemoryKiB)
        if (argon2Iterations != null) addProperty("ai", argon2Iterations)
        if (argon2Parallelism != null) addProperty("ap", argon2Parallelism)
        if (legacyHkdfDecoy) addProperty("lh", true)
    }

    companion object {
        fun fromJson(o: JsonObject): VaultKeySlot = VaultKeySlot(
            saltB64 = o.get("s").asString,
            wrappedDekIvB64 = o.get("i").asString,
            wrappedDekCtB64 = o.get("c").asString,
            kdfAlgorithm = o.get("ka")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() },
            kdfIterations = o.get("ki")?.takeIf { !it.isJsonNull }?.asInt,
            argon2MemoryKiB = o.get("am")?.takeIf { !it.isJsonNull }?.asInt,
            argon2Iterations = o.get("ai")?.takeIf { !it.isJsonNull }?.asInt,
            argon2Parallelism = o.get("ap")?.takeIf { !it.isJsonNull }?.asInt,
            legacyHkdfDecoy = o.get("lh")?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
        )

        fun randomChaff(
            kdfAlgorithm: String? = null,
            kdfIterations: Int? = null,
            argon2MemoryKiB: Int? = null,
            argon2Iterations: Int? = null,
            argon2Parallelism: Int? = null,
        ): VaultKeySlot = VaultKeySlot(
            saltB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(16)),
            wrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)),
            wrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(
                VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.AES_KEY_BYTES + VaultCryptoPrimitives.GCM_TAG_BYTES)
            ),
            kdfAlgorithm = kdfAlgorithm,
            kdfIterations = kdfIterations,
            argon2MemoryKiB = argon2MemoryKiB,
            argon2Iterations = argon2Iterations,
            argon2Parallelism = argon2Parallelism,
        )
    }
}

/**
 * Envelope payload persisted inside fixed-size 8192-byte opaque `vault_envelope.bin`.
 *
 * **v3 forensic layout:**
 * - Stores two unlabeled, structurally identical [slots] in randomized order (no `decoyConfigured`
 *   boolean, no stored `passwordHashB64`; AES-256-GCM tag verifies password and decrypting
 *   `ingestPrivateKeyCtB64` distinguishes primary vs decoy).
 * - Always populates random chaff bytes for Stealth PIN fields when Stealth Mode is off.
 * - Tracks monotonic `(elapsedRealtime, BOOT_COUNT)` anchors alongside wall-clock deadlines for
 *   lockouts and 24-hour reset cooldowns so OS clock manipulation cannot bypass timers.
 */
data class VaultEnvelope(
    val version: Int = CURRENT_VERSION,
    val kdfAlgorithm: String = KDF_PBKDF2,
    val kdfIterations: Int = VaultCryptoPrimitives.PBKDF2_DEFAULT_ITERATIONS,
    val argon2MemoryKiB: Int = VaultArgon2.DEFAULT_MEMORY_KIB,
    val argon2Iterations: Int = VaultArgon2.DEFAULT_ITERATIONS,
    val argon2Parallelism: Int = VaultArgon2.DEFAULT_PARALLELISM,
    /** v3 symmetric unlabeled slots (always 2 entries in randomized order). */
    val slots: List<VaultKeySlot> = emptyList(),
    /** Optional 128-bit BIP-39 Master Recovery wrapped slot (random chaff when not set). */
    val recoverySlot: VaultKeySlot? = null,
    /** Legacy v1/v2 primary fields (empty on v3 vaults). */
    val vaultSaltB64: String = "",
    val masterPasswordHashB64: String = "",
    val wrappedDekIvB64: String = "",
    val wrappedDekCtB64: String = "",
    val ingestPublicKeyB64: String,
    val ingestPrivateKeySaltB64: String,
    val ingestPrivateKeyIvB64: String,
    val ingestPrivateKeyCtB64: String,
    val biometricEnabled: Boolean = false,
    val biometricInvalidated: Boolean = false,
    val biometricWrappedDekIvB64: String? = null,
    val biometricWrappedDekCtB64: String? = null,
    val stealthEnabled: Boolean = false,
    val stealthFailures: Int = 0,
    val stealthDelayStart: Long = 0,
    val stealthDelayElapsed: Long = 0,
    val stealthDelayBoot: Int = -1,
    val stealthPinVersion: Int = STEALTH_PIN_V2_ARGON2,
    val stealthPinSaltB64: String? = null,
    val stealthPinHmacB64: String? = null,
    val passwordManagerEnabled: Boolean = false,
    /** Legacy v1/v2 decoy fields (never serialized on v3 vaults). */
    val decoyConfigured: Boolean = false,
    val decoySaltB64: String? = null,
    val decoyPasswordHashB64: String? = null,
    val decoyWrappedDekIvB64: String? = null,
    val decoyWrappedDekCtB64: String? = null,
    val failedAttempts: Int = 0,
    val lockoutUntilMs: Long = 0L,
    val lockoutScheduledAtMs: Long = 0L,
    val lockoutUntilElapsedMs: Long = 0L,
    val lockoutBootCount: Int = -1,
    val autoWipeThreshold: Int = VaultSettings.DEFAULT_AUTO_WIPE_THRESHOLD,
    val resetCooldownEnabled: Boolean = true,
    val pendingResetAtMs: Long = 0L,
    val pendingResetScheduledAtMs: Long = 0L,
    val pendingResetUntilElapsedMs: Long = 0L,
    val pendingResetBootCount: Int = -1,
    val pendingResetAccumulatedUptimeMs: Long = 0L,
    /** Distinct automatic pending-destruction state when failed attempts hit threshold under 24h cooldown. */
    val pendingAutoWipeAtMs: Long = 0L,
    val pendingAutoWipeScheduledAtMs: Long = 0L,
    val pendingAutoWipeUntilElapsedMs: Long = 0L,
    val pendingAutoWipeBootCount: Int = -1,
    val pendingAutoWipeAccumulatedUptimeMs: Long = 0L,
    val deviceBoundEnabled: Boolean = false,
    val keyfileEnabled: Boolean = false,
    val screenshotProtectionEnabled: Boolean = true,
    val vaultConcurrentDownloads: Int = VaultSettings.DEFAULT_CONCURRENT_DOWNLOADS,
    val vaultConcurrentFragments: Int = VaultSettings.DEFAULT_CONCURRENT_FRAGMENTS,
) {
    /** Only meaningful for legacy v1/v2 envelopes; on v3 vaults decoy status lives in encrypted VaultSettings. */
    fun hasLegacyDecoy(): Boolean =
        version < CURRENT_VERSION &&
            decoyConfigured &&
            !decoySaltB64.isNullOrBlank() &&
            !decoyPasswordHashB64.isNullOrBlank() &&
            !decoyWrappedDekIvB64.isNullOrBlank() &&
            !decoyWrappedDekCtB64.isNullOrBlank()

    fun hasStealthPin(): Boolean =
        stealthEnabled && !stealthPinSaltB64.isNullOrBlank() && !stealthPinHmacB64.isNullOrBlank()

    fun remainingLockoutMs(
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = -1L,
        currentBootCount: Int = -1
    ): Long = computeMonotonicRemainingMs(
        targetWallMs = lockoutUntilMs,
        scheduledWallMs = lockoutScheduledAtMs,
        targetElapsedMs = lockoutUntilElapsedMs,
        savedBootCount = lockoutBootCount,
        nowWallMs = nowWallMs,
        nowElapsedMs = nowElapsedMs,
        currentBootCount = currentBootCount,
    )

    fun remainingResetCooldownMs(
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = -1L,
        currentBootCount: Int = -1
    ): Long = computeMonotonicRemainingMs(
        targetWallMs = pendingResetAtMs,
        scheduledWallMs = pendingResetScheduledAtMs,
        targetElapsedMs = pendingResetUntilElapsedMs,
        savedBootCount = pendingResetBootCount,
        nowWallMs = nowWallMs,
        nowElapsedMs = nowElapsedMs,
        currentBootCount = currentBootCount,
        accumulatedUptimeMs = pendingResetAccumulatedUptimeMs,
    )

    fun hasPendingAutoWipe(): Boolean = pendingAutoWipeAtMs > 0L

    fun remainingAutoWipeCooldownMs(
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = -1L,
        currentBootCount: Int = -1
    ): Long = computeMonotonicRemainingMs(
        targetWallMs = pendingAutoWipeAtMs,
        scheduledWallMs = pendingAutoWipeScheduledAtMs,
        targetElapsedMs = pendingAutoWipeUntilElapsedMs,
        savedBootCount = pendingAutoWipeBootCount,
        nowWallMs = nowWallMs,
        nowElapsedMs = nowElapsedMs,
        currentBootCount = currentBootCount,
        accumulatedUptimeMs = pendingAutoWipeAccumulatedUptimeMs,
    )

    fun isPendingAutoWipeElapsed(
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = -1L,
        currentBootCount: Int = -1
    ): Boolean = hasPendingAutoWipe() &&
        remainingAutoWipeCooldownMs(nowWallMs, nowElapsedMs, currentBootCount) == 0L

    /**
     * Preserves observed monotonic uptime across reboots WITHOUT overwriting the immutable
     * `pending*AtMs` / `pending*ScheduledAtMs` wall deadlines (VA-H16). Normal reboots never
     * reset the 24-hour countdown back to 24h, while offline clock jumps remain blocked.
     */
    fun checkpointWipes(@Suppress("UNUSED_PARAMETER") wall: Long, elapsed: Long, boot: Int): VaultEnvelope {
        if (boot < 0 || elapsed < 0L) return this
        var result = this
        if (pendingResetAtMs > 0L) {
            val scheduledDuration = if (pendingResetScheduledAtMs > 0L && pendingResetAtMs > pendingResetScheduledAtMs) {
                pendingResetAtMs - pendingResetScheduledAtMs
            } else 0L
            val newAccum = when {
                pendingResetBootCount == boot && pendingResetUntilElapsedMs > 0L -> {
                    val remOnBoot = (pendingResetUntilElapsedMs - elapsed).coerceAtLeast(0L)
                    (scheduledDuration - remOnBoot).coerceIn(pendingResetAccumulatedUptimeMs, scheduledDuration)
                }
                pendingResetBootCount >= 0 && pendingResetBootCount != boot -> {
                    (pendingResetAccumulatedUptimeMs + elapsed).coerceAtMost(scheduledDuration)
                }
                else -> pendingResetAccumulatedUptimeMs
            }
            val remBudget = (scheduledDuration - newAccum).coerceAtLeast(0L)
            val newUntilElapsed = if (pendingResetBootCount == boot && pendingResetUntilElapsedMs > 0L) {
                pendingResetUntilElapsedMs
            } else {
                elapsed + remBudget
            }
            result = result.copy(
                pendingResetUntilElapsedMs = newUntilElapsed,
                pendingResetBootCount = boot,
                pendingResetAccumulatedUptimeMs = newAccum,
            )
        }
        if (hasPendingAutoWipe()) {
            val scheduledDuration = if (pendingAutoWipeScheduledAtMs > 0L && pendingAutoWipeAtMs > pendingAutoWipeScheduledAtMs) {
                pendingAutoWipeAtMs - pendingAutoWipeScheduledAtMs
            } else 0L
            val newAccum = when {
                pendingAutoWipeBootCount == boot && pendingAutoWipeUntilElapsedMs > 0L -> {
                    val remOnBoot = (pendingAutoWipeUntilElapsedMs - elapsed).coerceAtLeast(0L)
                    (scheduledDuration - remOnBoot).coerceIn(pendingAutoWipeAccumulatedUptimeMs, scheduledDuration)
                }
                pendingAutoWipeBootCount >= 0 && pendingAutoWipeBootCount != boot -> {
                    (pendingAutoWipeAccumulatedUptimeMs + elapsed).coerceAtMost(scheduledDuration)
                }
                else -> pendingAutoWipeAccumulatedUptimeMs
            }
            val remBudget = (scheduledDuration - newAccum).coerceAtLeast(0L)
            val newUntilElapsed = if (pendingAutoWipeBootCount == boot && pendingAutoWipeUntilElapsedMs > 0L) {
                pendingAutoWipeUntilElapsedMs
            } else {
                elapsed + remBudget
            }
            result = result.copy(
                pendingAutoWipeUntilElapsedMs = newUntilElapsed,
                pendingAutoWipeBootCount = boot,
                pendingAutoWipeAccumulatedUptimeMs = newAccum,
            )
        }
        return result
    }

    fun clearPendingReset(): VaultEnvelope = copy(
        pendingResetAtMs = 0L,
        pendingResetScheduledAtMs = 0L,
        pendingResetUntilElapsedMs = 0L,
        pendingResetBootCount = -1,
        pendingResetAccumulatedUptimeMs = 0L,
    )

    fun clearPendingAutoWipe(): VaultEnvelope = copy(
        pendingAutoWipeAtMs = 0L,
        pendingAutoWipeScheduledAtMs = 0L,
        pendingAutoWipeUntilElapsedMs = 0L,
        pendingAutoWipeBootCount = -1,
        pendingAutoWipeAccumulatedUptimeMs = 0L,
    )

    fun toJsonString(): String = JsonObject().apply {
        fun addNullable(key: String, value: String?) {
            if (value == null) add(key, JsonNull.INSTANCE) else addProperty(key, value)
        }
        addProperty("version", version)
        addProperty("kdfAlgorithm", kdfAlgorithm)
        addProperty("kdfIterations", kdfIterations)
        addProperty("argon2MemoryKiB", argon2MemoryKiB)
        addProperty("argon2Iterations", argon2Iterations)
        addProperty("argon2Parallelism", argon2Parallelism)
        if (version >= CURRENT_VERSION && slots.isNotEmpty()) {
            val arr = JsonArray()
            slots.forEach { arr.add(it.toJson()) }
            add("slots", arr)
        } else {
            addProperty("vaultSaltB64", vaultSaltB64)
            addProperty("masterPasswordHashB64", masterPasswordHashB64)
            addProperty("wrappedDekIvB64", wrappedDekIvB64)
            addProperty("wrappedDekCtB64", wrappedDekCtB64)
            addProperty("decoyConfigured", decoyConfigured)
            addNullable("decoySaltB64", decoySaltB64)
            addNullable("decoyPasswordHashB64", decoyPasswordHashB64)
            addNullable("decoyWrappedDekIvB64", decoyWrappedDekIvB64)
            addNullable("decoyWrappedDekCtB64", decoyWrappedDekCtB64)
        }
        add("recoverySlot", (recoverySlot ?: VaultKeySlot.randomChaff()).toJson())
        addProperty("ingestPublicKeyB64", ingestPublicKeyB64)
        addProperty("ingestPrivateKeySaltB64", ingestPrivateKeySaltB64)
        addProperty("ingestPrivateKeyIvB64", ingestPrivateKeyIvB64)
        addProperty("ingestPrivateKeyCtB64", ingestPrivateKeyCtB64)
        addProperty("biometricEnabled", biometricEnabled)
        addProperty("biometricInvalidated", biometricInvalidated)
        addNullable("biometricWrappedDekIvB64", biometricWrappedDekIvB64)
        addNullable("biometricWrappedDekCtB64", biometricWrappedDekCtB64)
        addProperty("stealthEnabled", stealthEnabled)
        addProperty("stealthFailures", stealthFailures)
        addProperty("stealthDelayStart", stealthDelayStart)
        addProperty("stealthDelayElapsed", stealthDelayElapsed)
        addProperty("stealthDelayBoot", stealthDelayBoot)
        addProperty("stealthPinVersion", stealthPinVersion)
        addProperty("stealthPinSaltB64", stealthPinSaltB64 ?: VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(16)))
        addProperty("stealthPinHmacB64", stealthPinHmacB64 ?: VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(32)))
        addProperty("passwordManagerEnabled", passwordManagerEnabled)
        addProperty("failedAttempts", failedAttempts)
        addProperty("lockoutUntilMs", lockoutUntilMs)
        addProperty("lockoutScheduledAtMs", lockoutScheduledAtMs)
        addProperty("lockoutUntilElapsedMs", lockoutUntilElapsedMs)
        addProperty("lockoutBootCount", lockoutBootCount)
        addProperty("autoWipeThreshold", autoWipeThreshold)
        addProperty("resetCooldownEnabled", resetCooldownEnabled)
        addProperty("pendingResetAtMs", pendingResetAtMs)
        addProperty("pendingResetScheduledAtMs", pendingResetScheduledAtMs)
        addProperty("pendingResetUntilElapsedMs", pendingResetUntilElapsedMs)
        addProperty("pendingResetBootCount", pendingResetBootCount)
        addProperty("pendingResetAccumulatedUptimeMs", pendingResetAccumulatedUptimeMs)
        addProperty("pendingAutoWipeAtMs", pendingAutoWipeAtMs)
        addProperty("pendingAutoWipeScheduledAtMs", pendingAutoWipeScheduledAtMs)
        addProperty("pendingAutoWipeUntilElapsedMs", pendingAutoWipeUntilElapsedMs)
        addProperty("pendingAutoWipeBootCount", pendingAutoWipeBootCount)
        addProperty("pendingAutoWipeAccumulatedUptimeMs", pendingAutoWipeAccumulatedUptimeMs)
        addProperty("deviceBoundEnabled", deviceBoundEnabled)
        addProperty("keyfileEnabled", keyfileEnabled)
        addProperty("screenshotProtectionEnabled", screenshotProtectionEnabled)
        addProperty("vaultConcurrentDownloads", vaultConcurrentDownloads.coerceIn(1, VaultSettings.MAX_CONCURRENT_DOWNLOADS))
        addProperty("vaultConcurrentFragments", vaultConcurrentFragments.coerceIn(1, VaultSettings.MAX_CONCURRENT_FRAGMENTS))
    }.toString()

    companion object {
        const val CURRENT_VERSION = 3
        const val KDF_PBKDF2 = "PBKDF2"
        const val KDF_ARGON2ID = "ARGON2ID"
        const val STEALTH_PIN_V1_HMAC = 1
        const val STEALTH_PIN_V2_ARGON2 = 2
        const val STEALTH_PIN_V2_PBKDF2 = 3

        fun computeMonotonicRemainingMs(
            targetWallMs: Long,
            scheduledWallMs: Long,
            targetElapsedMs: Long,
            savedBootCount: Int,
            nowWallMs: Long,
            nowElapsedMs: Long,
            currentBootCount: Int,
            accumulatedUptimeMs: Long = 0L,
        ): Long {
            if (targetWallMs <= 0L) return 0L
            if (savedBootCount >= 0 && currentBootCount == savedBootCount &&
                targetElapsedMs > 0L && nowElapsedMs >= 0L
            ) {
                return (targetElapsedMs - nowElapsedMs).coerceAtLeast(0L)
            }
            val scheduledDuration = if (scheduledWallMs > 0L && targetWallMs > scheduledWallMs) {
                targetWallMs - scheduledWallMs
            } else {
                (targetWallMs - nowWallMs).coerceAtLeast(0L)
            }
            val wallRemaining = if (scheduledWallMs > 0L && nowWallMs < scheduledWallMs) {
                scheduledDuration
            } else {
                (targetWallMs - nowWallMs).coerceAtLeast(0L)
            }
            // After a reboot, never allow a manual forward OS clock jump to clear a lockout or
            // 24-hour reset cooldown: enforce the remaining unelapsed monotonic budget across
            // reboots while honoring all trusted uptime accumulated on prior boots (VA-H16).
            val postBootMonotonicRemaining =
                if (nowElapsedMs >= 0L && savedBootCount >= 0 && currentBootCount != savedBootCount) {
                    val remainingBudget = (scheduledDuration - accumulatedUptimeMs.coerceAtLeast(0L)).coerceAtLeast(0L)
                    (remainingBudget - nowElapsedMs).coerceAtLeast(0L)
                } else {
                    0L
                }
            return maxOf(wallRemaining, postBootMonotonicRemaining)
        }

        private fun JsonObject.optStringOrNull(key: String): String? =
            get(key)?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() && it != "null" }

        private fun JsonObject.optStr(key: String, default: String = ""): String =
            get(key)?.takeIf { !it.isJsonNull }?.asString ?: default

        private fun JsonObject.optIntVal(key: String, default: Int = 0): Int =
            get(key)?.takeIf { !it.isJsonNull }?.asInt ?: default

        private fun JsonObject.optLongVal(key: String, default: Long = 0L): Long =
            get(key)?.takeIf { !it.isJsonNull }?.asLong ?: default

        private fun JsonObject.optBoolVal(key: String, default: Boolean = false): Boolean =
            get(key)?.takeIf { !it.isJsonNull }?.asBoolean ?: default

        fun fromJsonString(raw: String): VaultEnvelope {
            val o = JsonParser.parseString(raw).asJsonObject
            val ver = o.optIntVal("version", 1)
            val parsedSlots = mutableListOf<VaultKeySlot>()
            val slotsArr = o.get("slots")?.takeIf { it.isJsonArray }?.asJsonArray
            if (slotsArr != null) {
                for (i in 0 until slotsArr.size()) {
                    parsedSlots.add(VaultKeySlot.fromJson(slotsArr.get(i).asJsonObject))
                }
            }
            val parsedRecoverySlot = o.get("recoverySlot")?.takeIf { it.isJsonObject }?.asJsonObject?.let {
                runCatching { VaultKeySlot.fromJson(it) }.getOrNull()
            }
            val dSalt = o.optStringOrNull("decoySaltB64")
            val dHash = o.optStringOrNull("decoyPasswordHashB64")
            val dIv = o.optStringOrNull("decoyWrappedDekIvB64")
            val dCt = o.optStringOrNull("decoyWrappedDekCtB64")
            val legacyHasDecoy = ver < CURRENT_VERSION &&
                !dSalt.isNullOrBlank() && !dHash.isNullOrBlank() && !dIv.isNullOrBlank() && !dCt.isNullOrBlank()
            return VaultEnvelope(
                version = ver,
                kdfAlgorithm = o.optStr("kdfAlgorithm", KDF_PBKDF2),
                kdfIterations = o.optIntVal("kdfIterations", VaultCryptoPrimitives.PBKDF2_DEFAULT_ITERATIONS),
                argon2MemoryKiB = o.optIntVal("argon2MemoryKiB", VaultArgon2.DEFAULT_MEMORY_KIB),
                argon2Iterations = o.optIntVal("argon2Iterations", VaultArgon2.DEFAULT_ITERATIONS),
                argon2Parallelism = o.optIntVal("argon2Parallelism", VaultArgon2.DEFAULT_PARALLELISM),
                slots = parsedSlots,
                recoverySlot = parsedRecoverySlot,
                vaultSaltB64 = o.optStr("vaultSaltB64", ""),
                masterPasswordHashB64 = o.optStr("masterPasswordHashB64", ""),
                wrappedDekIvB64 = o.optStr("wrappedDekIvB64", ""),
                wrappedDekCtB64 = o.optStr("wrappedDekCtB64", ""),
                ingestPublicKeyB64 = o.get("ingestPublicKeyB64").asString,
                ingestPrivateKeySaltB64 = o.get("ingestPrivateKeySaltB64").asString,
                ingestPrivateKeyIvB64 = o.get("ingestPrivateKeyIvB64").asString,
                ingestPrivateKeyCtB64 = o.get("ingestPrivateKeyCtB64").asString,
                biometricEnabled = o.optBoolVal("biometricEnabled", false),
                biometricInvalidated = o.optBoolVal("biometricInvalidated", false),
                biometricWrappedDekIvB64 = o.optStringOrNull("biometricWrappedDekIvB64"),
                biometricWrappedDekCtB64 = o.optStringOrNull("biometricWrappedDekCtB64"),
                stealthEnabled = o.optBoolVal("stealthEnabled", false),
                stealthFailures = o.optIntVal("stealthFailures", 0),
                stealthDelayStart = o.optLongVal("stealthDelayStart", 0),
                stealthDelayElapsed = o.optLongVal("stealthDelayElapsed", 0),
                stealthDelayBoot = o.optIntVal("stealthDelayBoot", -1),
                stealthPinVersion = o.optIntVal("stealthPinVersion", STEALTH_PIN_V1_HMAC),
                stealthPinSaltB64 = o.optStringOrNull("stealthPinSaltB64"),
                stealthPinHmacB64 = o.optStringOrNull("stealthPinHmacB64"),
                passwordManagerEnabled = o.optBoolVal("passwordManagerEnabled", false),
                decoyConfigured = if (ver < CURRENT_VERSION) {
                    if (o.has("decoyConfigured")) o.optBoolVal("decoyConfigured", false) else legacyHasDecoy
                } else false,
                decoySaltB64 = dSalt,
                decoyPasswordHashB64 = dHash,
                decoyWrappedDekIvB64 = dIv,
                decoyWrappedDekCtB64 = dCt,
                failedAttempts = o.optIntVal("failedAttempts", 0),
                lockoutUntilMs = o.optLongVal("lockoutUntilMs", 0L),
                lockoutScheduledAtMs = o.optLongVal("lockoutScheduledAtMs", 0L),
                lockoutUntilElapsedMs = o.optLongVal("lockoutUntilElapsedMs", 0L),
                lockoutBootCount = o.optIntVal("lockoutBootCount", -1),
                autoWipeThreshold = o.optIntVal("autoWipeThreshold", VaultSettings.LEGACY_DEFAULT_AUTO_WIPE_THRESHOLD),
                resetCooldownEnabled = o.optBoolVal("resetCooldownEnabled", true),
                pendingResetAtMs = o.optLongVal("pendingResetAtMs", 0L),
                pendingResetScheduledAtMs = o.optLongVal("pendingResetScheduledAtMs", 0L),
                pendingResetUntilElapsedMs = o.optLongVal("pendingResetUntilElapsedMs", 0L),
                pendingResetBootCount = o.optIntVal("pendingResetBootCount", -1),
                pendingResetAccumulatedUptimeMs = o.optLongVal("pendingResetAccumulatedUptimeMs", 0L),
                pendingAutoWipeAtMs = o.optLongVal("pendingAutoWipeAtMs", 0L),
                pendingAutoWipeScheduledAtMs = o.optLongVal("pendingAutoWipeScheduledAtMs", 0L),
                pendingAutoWipeUntilElapsedMs = o.optLongVal("pendingAutoWipeUntilElapsedMs", 0L),
                pendingAutoWipeBootCount = o.optIntVal("pendingAutoWipeBootCount", -1),
                pendingAutoWipeAccumulatedUptimeMs = o.optLongVal("pendingAutoWipeAccumulatedUptimeMs", 0L),
                deviceBoundEnabled = o.optBoolVal("deviceBoundEnabled", false),
                keyfileEnabled = o.optBoolVal("keyfileEnabled", false),
                screenshotProtectionEnabled = o.optBoolVal("screenshotProtectionEnabled", true),
                vaultConcurrentDownloads = o.optIntVal("vaultConcurrentDownloads", VaultSettings.DEFAULT_CONCURRENT_DOWNLOADS)
                    .coerceIn(1, VaultSettings.MAX_CONCURRENT_DOWNLOADS),
                vaultConcurrentFragments = o.optIntVal("vaultConcurrentFragments", VaultSettings.DEFAULT_CONCURRENT_FRAGMENTS)
                    .coerceIn(1, VaultSettings.MAX_CONCURRENT_FRAGMENTS),
            )
        }
    }
}

/** Explicit envelope load classification so destructive paths fail closed on corrupted envelopes. */
sealed class VaultEnvelopeLoadState {
    data class Loaded(val envelope: VaultEnvelope) : VaultEnvelopeLoadState()
    data object Missing : VaultEnvelopeLoadState()
    data class Corrupted(val reason: String) : VaultEnvelopeLoadState()
}

/**
 * Structured verification outcome for Vault wipe operations.
 *
 * - [allClean] verifies full cryptographic erasure of internal Vault keys, files, and directories.
 * - [unresolvedExternalCount] tracks any unpublished external export/trace artifacts that could
 *   not be verified removed before wipe (e.g. disconnected removable storage), keeping internal
 *   cryptographic erasure distinct from external plaintext verification (R-06).
 * - [externalCleanupVerified] is true ONLY when the pre-wipe external sweep completed within its
 *   bounded timeout without throwing and left zero unresolved external artifacts.
 */
data class VaultWipeResult(
    val allClean: Boolean,
    val remainingPaths: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
    val unresolvedExternalCount: Int = 0,
    val externalCleanupVerified: Boolean = (unresolvedExternalCount == 0),
) {
    val allExternalVerifiedRemoved: Boolean
        get() = allClean && externalCleanupVerified && unresolvedExternalCount == 0
}
