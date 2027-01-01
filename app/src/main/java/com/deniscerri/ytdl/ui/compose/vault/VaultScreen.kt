package com.deniscerri.ytdl.ui.compose.vault

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig
import com.deniscerri.ytdl.ui.compose.play.seekbar.SeekbarStyleScreen
import com.deniscerri.ytdl.ui.play.device.DeviceMedia
import com.deniscerri.ytdl.ui.play.device.DeviceThumbnailLoader
import com.deniscerri.ytdl.vault.VaultFailedDownload
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultTheftSensitivity
import com.deniscerri.ytdl.vault.VaultUiItem

@Composable
fun VaultScreen(
    state: VaultUiState,
    pickerThumbnailLoader: DeviceThumbnailLoader?,
    onBackClick: () -> Unit,
    // Setup & Onboarding
    onCreateVault: (passwordChars: CharArray, confirmChars: CharArray, autoWipeThreshold: Int) -> Unit,
    onOnboardingCreateKeyfile: () -> Unit = {},
    onOnboardingSkipKeyfile: () -> Unit = {},
    onOnboardingCopyRecoveryPhrase: () -> Unit = {},
    onOnboardingFinishRecovery: () -> Unit = {},
    // Unlock
    onUnlockPassword: (passwordChars: CharArray, recoveryPhraseChars: CharArray?) -> Unit,
    onUnlockBiometric: () -> Unit,
    onPickUnlockKeyfile: () -> Unit,
    onForgotPassword: () -> Unit,
    onCooldownElapsed: () -> Unit = {},
    // Gallery
    onItemClick: (VaultUiItem) -> Unit,
    onItemLongClick: (VaultUiItem) -> Unit,
    onItemInfo: (VaultUiItem) -> Unit = {},
    onItemRepair: (VaultUiItem) -> Unit = {},
    onItemRename: (VaultUiItem) -> Unit,
    onItemExport: (VaultUiItem) -> Unit,
    onItemDelete: (VaultUiItem) -> Unit,
    onToggleSelectAll: () -> Unit,
    onExitSelectionMode: () -> Unit,
    onDeleteSelected: () -> Unit,
    onExportSelected: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleSearch: () -> Unit,
    onOpenOptionsSheet: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenConfidentialBrowser: () -> Unit = {},
    onLockVault: () -> Unit,
    onOpenPicker: () -> Unit,
    onPauseResumeVaultQueue: () -> Unit = {},
    onCancelVaultJob: (String) -> Unit = {},
    onCancelAllVaultJobs: () -> Unit = {},
    onRetryFailedVaultDownload: (VaultFailedDownload) -> Unit = {},
    onDismissFailedVaultDownload: (VaultFailedDownload) -> Unit = {},
    onRetryUnresolvedExportCleanups: () -> Unit = {},
    onDismissUnresolvedExportCleanup: (VaultRepository.UnresolvedExportCleanupItem) -> Unit = {},
    onInspectUnreadableItems: () -> Unit = {},
    // Settings
    onCloseSettings: () -> Unit,
    onToggleBiometric: (Boolean) -> Unit,
    onTogglePasswordManager: (Boolean) -> Unit,
    onToggleStealth: (Boolean) -> Unit,
    onSaveStealthPin: (CharArray) -> Unit,
    onSetupDecoy: () -> Unit,
    onClearDecoy: () -> Unit,
    onChangePassword: () -> Unit,
    onSelectAutoWipe: () -> Unit,
    onToggleResetCooldown: (Boolean) -> Unit,
    onToggleKeepOpen: (Boolean) -> Unit,
    onToggleLiveScrubPreview: (Boolean) -> Unit = {},
    onSelectVideoEndBehavior: (com.deniscerri.ytdl.vault.VaultVideoEndBehavior) -> Unit = {},
    onToggleEndCountdown: (Boolean) -> Unit = {},
    onToggleVaultEqualizer: (Boolean) -> Unit = {},
    onOpenSeekbarStyle: () -> Unit = {},
    onCloseSeekbarStyle: () -> Unit = {},
    onSelectVaultSeekbarStyle: (SeekbarStyleConfig) -> Unit = {},
    onToggleScreenshotProtection: (Boolean) -> Unit,
    onSelectInactivityLock: () -> Unit,
    onSelectTheftSensitivity: (VaultTheftSensitivity) -> Unit,
    onToggleDeviceBound: (Boolean) -> Unit,
    onToggleKeyfile: (Boolean) -> Unit,
    onSetConcurrentDownloads: (Int) -> Unit = {},
    onSetConcurrentFragments: (Int) -> Unit = {},
    onWipeVault: () -> Unit,
    onInternalOverlayVisibilityChange: (Boolean) -> Unit = {},
    // Picker
    onClosePicker: () -> Unit,
    onPickerToggleItem: (DeviceMedia) -> Unit,
    onPickerToggleSelectAll: () -> Unit,
    onPickerImportSelected: () -> Unit,
    onPickerGrantPermission: () -> Unit,
    onPickerSearchChange: (String) -> Unit,
    onPickerToggleLayout: () -> Unit,
    onPickerOpenOptions: () -> Unit,
    onPickerBrowseSystem: () -> Unit,
    modifier: Modifier = Modifier,
) {
    VaultNoPersonalizedLearningProvider {
    Box(modifier = modifier.fillMaxSize()) {
        // Keep VaultGalleryContent alive underneath Settings/Picker overlays so pressing Back
        // is a pure 60fps slide-out with zero gallery teardown/recomposition. On Vault lock
        // (stage -> UNLOCK), baseStage flips immediately so overlays vanish in 0ms.
        val baseStage = when (state.stage) {
            VaultStage.SETTINGS, VaultStage.SEEKBAR_STYLE, VaultStage.PICKER -> VaultStage.GALLERY
            else -> state.stage
        }

        AnimatedContent(
            targetState = baseStage,
            transitionSpec = {
                when {
                    targetState == VaultStage.SETUP_KEYFILE ||
                        targetState == VaultStage.SETUP_RECOVERY -> {
                        (slideInHorizontally { width -> width } + fadeIn()).togetherWith(
                            slideOutHorizontally { width -> -width } + fadeOut()
                        )
                    }
                    initialState == VaultStage.SETUP_KEYFILE -> {
                        (slideInHorizontally { width -> -width } + fadeIn()).togetherWith(
                            slideOutHorizontally { width -> width } + fadeOut()
                        )
                    }
                    else -> fadeIn().togetherWith(fadeOut())
                }
            },
            label = "vault_stage_anim"
        ) { stage ->
            when (stage) {
                VaultStage.SETUP -> {
                    VaultSetupContent(
                        errorMessage = state.setupError,
                        onCreateVault = onCreateVault,
                        isBusy = state.isBusy,
                        busyLabel = state.busyLabel,
                        isBlackout = state.isBlackout,
                        onBackClick = onBackClick
                    )
                }

                VaultStage.SETUP_KEYFILE -> {
                    VaultOnboardingKeyfileContent(
                        errorMessage = state.setupError,
                        isBusy = state.isBusy,
                        busyLabel = state.busyLabel,
                        onCreateSecureFile = onOnboardingCreateKeyfile,
                        onSkip = onOnboardingSkipKeyfile,
                        onBackClick = onBackClick,
                    )
                }

                VaultStage.SETUP_RECOVERY -> {
                    VaultOnboardingRecoveryContent(
                        recoveryWords = state.onboardingRecoveryWords,
                        keyfileEnabled = state.onboardingKeyfileEnabled,
                        onCopyPhrase = onOnboardingCopyRecoveryPhrase,
                        onContinueToVault = onOnboardingFinishRecovery,
                    )
                }

                VaultStage.UNLOCK -> {
                    VaultUnlockContent(
                        errorMessage = state.unlockError,
                        lockoutSeconds = state.lockoutRemainingSeconds,
                        canBiometricUnlock = state.canBiometricUnlock,
                        onUnlockPassword = onUnlockPassword,
                        onUnlockBiometric = onUnlockBiometric,
                        isBusy = state.isBusy,
                        busyLabel = state.busyLabel,
                        hasPendingReset = state.hasPendingReset,
                        pendingResetRemainingMs = state.pendingResetRemainingMs,
                        hasPendingAutoWipe = state.hasPendingAutoWipe,
                        pendingAutoWipeRemainingMs = state.pendingAutoWipeRemainingMs,
                        keyfileRequired = state.keyfileRequired,
                        selectedKeyfileLabel = state.selectedKeyfileLabel,
                        onPickKeyfile = onPickUnlockKeyfile,
                        onForgotPassword = onForgotPassword,
                        allowPasswordManagerAutofill = state.allowPasswordManagerAutofill,
                        onCooldownElapsed = onCooldownElapsed,
                        isBlackout = state.isBlackout,
                        titleOverride = if (state.unlockForConfidentialBrowser) {
                            "Unlock Confidential Browser"
                        } else null,
                        onBackClick = onBackClick
                    )
                }

                VaultStage.GALLERY -> {
                    VaultGalleryContent(
                        items = state.visibleItems,
                        selectedIds = state.selectedIds,
                        isSelectionMode = state.isSelectionMode,
                        isDecoy = state.isDecoy,
                        searchQuery = state.searchQuery,
                        isSearchActive = state.isSearchActive,
                        layoutMode = state.layoutMode,
                        visibleFields = state.visibleFields,
                        onItemClick = onItemClick,
                        onItemLongClick = onItemLongClick,
                        onItemInfo = onItemInfo,
                        onItemRepair = onItemRepair,
                        onItemRename = onItemRename,
                        onItemExport = onItemExport,
                        onItemDelete = onItemDelete,
                        onToggleSelectAll = onToggleSelectAll,
                        onExitSelectionMode = onExitSelectionMode,
                        onDeleteSelected = onDeleteSelected,
                        onExportSelected = onExportSelected,
                        onSearchQueryChange = onSearchQueryChange,
                        onToggleSearch = onToggleSearch,
                        onOpenOptionsSheet = onOpenOptionsSheet,
                        onOpenSettings = onOpenSettings,
                        onOpenConfidentialBrowser = onOpenConfidentialBrowser,
                        onLockVault = onLockVault,
                        onOpenPicker = onOpenPicker,
                        vaultQueueJobs = state.vaultQueueJobs,
                        isVaultQueuePaused = state.isVaultQueuePaused,
                        failedVaultDownloads = state.failedVaultDownloads,
                        unresolvedExportCleanups = state.unresolvedExportCleanups,
                        unreadableVaultItems = state.unreadableVaultItems,
                        onPauseResumeVaultQueue = onPauseResumeVaultQueue,
                        onCancelVaultJob = onCancelVaultJob,
                        onCancelAllVaultJobs = onCancelAllVaultJobs,
                        onRetryFailedVaultDownload = onRetryFailedVaultDownload,
                        onDismissFailedVaultDownload = onDismissFailedVaultDownload,
                        onRetryUnresolvedExportCleanups = onRetryUnresolvedExportCleanups,
                        onDismissUnresolvedExportCleanup = onDismissUnresolvedExportCleanup,
                        onInspectUnreadableItems = onInspectUnreadableItems,
                        onMenuVisibilityChange = onInternalOverlayVisibilityChange,
                        onBackClick = onBackClick
                    )
                }

                VaultStage.SETTINGS, VaultStage.SEEKBAR_STYLE, VaultStage.PICKER -> Unit
            }
        }

        if (baseStage == VaultStage.GALLERY) {
            AnimatedVisibility(
                visible = state.stage == VaultStage.SETTINGS || state.stage == VaultStage.SEEKBAR_STYLE,
                enter = slideInHorizontally { width -> width } + fadeIn(),
                exit = slideOutHorizontally { width -> width } + fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                VaultSettingsContent(
                    settings = state.settingsData,
                    onToggleBiometric = onToggleBiometric,
                    onTogglePasswordManager = onTogglePasswordManager,
                    onToggleStealth = onToggleStealth,
                    onSaveStealthPin = onSaveStealthPin,
                    onSetupDecoy = onSetupDecoy,
                    onClearDecoy = onClearDecoy,
                    onChangePassword = onChangePassword,
                    onSelectAutoWipe = onSelectAutoWipe,
                    onToggleResetCooldown = onToggleResetCooldown,
                    onToggleKeepOpen = onToggleKeepOpen,
                    onToggleLiveScrubPreview = onToggleLiveScrubPreview,
                    onSelectVideoEndBehavior = onSelectVideoEndBehavior,
                    onToggleEndCountdown = onToggleEndCountdown,
                    onToggleVaultEqualizer = onToggleVaultEqualizer,
                    onOpenSeekbarStyle = onOpenSeekbarStyle,
                    onToggleScreenshotProtection = onToggleScreenshotProtection,
                    onSelectInactivityLock = onSelectInactivityLock,
                    onSelectTheftSensitivity = onSelectTheftSensitivity,
                    onToggleDeviceBound = onToggleDeviceBound,
                    onToggleKeyfile = onToggleKeyfile,
                    onSetConcurrentDownloads = onSetConcurrentDownloads,
                    onSetConcurrentFragments = onSetConcurrentFragments,
                    onWipeVault = onWipeVault,
                    onOverlayVisibilityChange = onInternalOverlayVisibilityChange,
                    onBackClick = onCloseSettings
                )
            }

            AnimatedVisibility(
                visible = state.stage == VaultStage.SEEKBAR_STYLE,
                enter = slideInHorizontally { width -> width } + fadeIn(),
                exit = slideOutHorizontally { width -> width } + fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                SeekbarStyleScreen(
                    isVault = true,
                    vaultStyle = state.settingsData.seekbarStyle,
                    onVaultStyleChange = onSelectVaultSeekbarStyle,
                    onBackClick = onCloseSeekbarStyle,
                )
            }

            AnimatedVisibility(
                visible = state.stage == VaultStage.PICKER,
                enter = slideInHorizontally { width -> width } + fadeIn(),
                exit = slideOutHorizontally { width -> width } + fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                VaultPickerContent(
                    state = state.pickerState,
                    thumbnailLoader = pickerThumbnailLoader,
                    onToggleItem = onPickerToggleItem,
                    onToggleSelectAll = onPickerToggleSelectAll,
                    onImportSelected = onPickerImportSelected,
                    onGrantPermission = onPickerGrantPermission,
                    onSearchChange = onPickerSearchChange,
                    onToggleLayout = onPickerToggleLayout,
                    onOpenOptions = onPickerOpenOptions,
                    onBrowseSystem = onPickerBrowseSystem,
                    onBackClick = onClosePicker
                )
            }
        }

        // Smooth in-Compose loading overlay for every async vault operation
        AnimatedVisibility(
            visible = state.isBusy,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            val cs = MaterialTheme.colorScheme
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.56f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    ),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = cs.surfaceContainerHigh,
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.25f)),
                    tonalElevation = 8.dp,
                    shadowElevation = 12.dp,
                    modifier = Modifier.widthIn(min = 210.dp, max = 300.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(44.dp),
                            color = cs.primary,
                            trackColor = cs.primaryContainer,
                            strokeWidth = 3.8.dp
                        )
                        Spacer(Modifier.height(18.dp))
                        Text(
                            text = state.busyLabel.ifBlank { "Working…" },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            fontSize = 15.sp,
                            color = cs.onSurface,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Please wait…",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        // Blackout Veil
        if (state.isBlackout) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            )
        }
    }
    }
}
