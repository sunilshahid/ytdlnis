package com.deniscerri.ytdl.ui.compose.vault

import com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig
import com.deniscerri.ytdl.ui.play.device.DeviceMedia
import com.deniscerri.ytdl.vault.VaultFailedDownload
import com.deniscerri.ytdl.vault.VaultField
import com.deniscerri.ytdl.vault.VaultLayoutMode
import com.deniscerri.ytdl.vault.VaultPickerField
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultSettings
import com.deniscerri.ytdl.vault.VaultSortBy
import com.deniscerri.ytdl.vault.VaultTheftSensitivity
import com.deniscerri.ytdl.vault.VaultUiItem
import com.deniscerri.ytdl.vault.VaultVideoEndBehavior
import com.deniscerri.ytdl.vault.download.VaultDownloadJob

enum class VaultStage {
    SETUP,
    SETUP_KEYFILE,
    SETUP_RECOVERY,
    UNLOCK,
    GALLERY,
    SETTINGS,
    SEEKBAR_STYLE,
    PICKER
}

data class VaultSettingsData(
    val biometricEnabled: Boolean = false,
    val biometricAvailable: Boolean = false,
    val biometricInvalidated: Boolean = false,
    val passwordManagerEnabled: Boolean = false,
    val stealthEnabled: Boolean = false,
    val stealthPinConfigured: Boolean = false,
    val decoyConfigured: Boolean = false,
    val autoWipeThreshold: Int = VaultSettings.DEFAULT_AUTO_WIPE_THRESHOLD,
    val keepOpenInSession: Boolean = false,
    val liveScrubPreview: Boolean = true,
    val videoEndBehavior: VaultVideoEndBehavior = VaultVideoEndBehavior.EXIT_TO_VAULT,
    val endCountdownEnabled: Boolean = true,
    val equalizerEnabled: Boolean = false,
    val seekbarStyle: SeekbarStyleConfig = SeekbarStyleConfig.DEFAULT_VAULT,
    val resetCooldownEnabled: Boolean = true,
    val screenshotProtectionEnabled: Boolean = true,
    val inactivityLockSeconds: Int = VaultSettings.DEFAULT_INACTIVITY_LOCK_SEC,
    val theftLockSensitivity: VaultTheftSensitivity = VaultTheftSensitivity.BALANCED,
    val deviceBoundEnabled: Boolean = false,
    val deviceBoundSupported: Boolean = false,
    val keyfileEnabled: Boolean = false,
    val concurrentDownloads: Int = VaultSettings.DEFAULT_CONCURRENT_DOWNLOADS,
    val concurrentFragments: Int = VaultSettings.DEFAULT_CONCURRENT_FRAGMENTS,
    val kdfLabel: String = "Argon2id",
)

data class VaultPickerState(
    val hasPermission: Boolean = true,
    val isLoading: Boolean = false,
    val allVideos: List<DeviceMedia> = emptyList(),
    val visibleVideos: List<DeviceMedia> = emptyList(),
    val selectedIds: Set<String> = emptySet(),
    val searchQuery: String = "",
    val isGridMode: Boolean = true,
    val visibleFields: Set<VaultPickerField> = VaultSettings.DEFAULT_PICKER_VISIBLE_FIELDS,
)

data class VaultUiState(
    val stage: VaultStage = VaultStage.UNLOCK,
    val isInitialized: Boolean = false,
    val isUnlocked: Boolean = false,
    val isDecoy: Boolean = false,
    val setupOnlyMode: Boolean = false,
    val unlockForConfidentialBrowser: Boolean = false,
    // Gallery state
    val allItems: List<VaultUiItem> = emptyList(),
    val visibleItems: List<VaultUiItem> = emptyList(),
    val selectedIds: Set<String> = emptySet(),
    val isSelectionMode: Boolean = false,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val layoutMode: VaultLayoutMode = VaultLayoutMode.GRID,
    val visibleFields: Set<VaultField> = VaultSettings.DEFAULT_VISIBLE_FIELDS,
    val sortBy: VaultSortBy = VaultSortBy.DATE,
    val sortDescending: Boolean = true,
    // Dedicated Vault Download Queue & sealed failed notices (primary session only)
    val vaultQueueJobs: List<VaultDownloadJob> = emptyList(),
    val isVaultQueuePaused: Boolean = false,
    val failedVaultDownloads: List<VaultFailedDownload> = emptyList(),
    val unresolvedExportCleanups: List<VaultRepository.UnresolvedExportCleanupItem> = emptyList(),
    val unreadableVaultItems: List<VaultRepository.UnreadableVaultItem> = emptyList(),
    // Unlock / Setup / Onboarding feedback
    val setupError: String? = null,
    val onboardingRecoveryWords: List<String> = emptyList(),
    val onboardingKeyfileEnabled: Boolean = false,
    val unlockError: String? = null,
    val lockoutRemainingSeconds: Int? = null,
    val canBiometricUnlock: Boolean = false,
    val hasPendingReset: Boolean = false,
    val pendingResetRemainingMs: Long = 0L,
    val hasPendingAutoWipe: Boolean = false,
    val pendingAutoWipeRemainingMs: Long = 0L,
    val keyfileRequired: Boolean = false,
    val selectedKeyfileLabel: String? = null,
    val allowPasswordManagerAutofill: Boolean = false,
    // Busy overlay
    val isBusy: Boolean = false,
    val busyLabel: String = "",
    val isBlackout: Boolean = false,
    // Sub-screens
    val settingsData: VaultSettingsData = VaultSettingsData(),
    val pickerState: VaultPickerState = VaultPickerState(),
)
