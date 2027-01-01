package com.deniscerri.ytdl.vault.ui

import com.deniscerri.ytdl.vault.VaultPasswordPolicy
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.InputType
import android.view.MotionEvent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.common.MediaViewOptionsSheet
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.ui.compose.vault.VaultDeleteConfirmDialog
import com.deniscerri.ytdl.ui.compose.vault.VaultPickerState
import com.deniscerri.ytdl.ui.compose.vault.VaultProtectedResetDialog
import com.deniscerri.ytdl.ui.compose.vault.VaultScreen
import com.deniscerri.ytdl.ui.compose.vault.VaultSettingsData
import com.deniscerri.ytdl.ui.compose.vault.VaultStage
import com.deniscerri.ytdl.ui.compose.vault.VaultUiState
import com.deniscerri.ytdl.ui.play.device.DeviceMedia
import com.deniscerri.ytdl.ui.play.device.DeviceMediaRepository
import com.deniscerri.ytdl.ui.play.device.DevicePermissions
import com.deniscerri.ytdl.ui.play.device.DevicePlayStatus
import com.deniscerri.ytdl.ui.play.device.DeviceThumbnailLoader
import com.deniscerri.ytdl.ui.play.device.sortDeviceMedia
import com.deniscerri.ytdl.vault.VaultBiometrics
import com.deniscerri.ytdl.vault.VaultEnvelopeEngine
import com.deniscerri.ytdl.vault.VaultFailedDownload
import com.deniscerri.ytdl.vault.VaultField
import com.deniscerri.ytdl.vault.VaultLayoutMode
import com.deniscerri.ytdl.vault.VaultPickerField
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultRuntimeGuard
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.deniscerri.ytdl.vault.VaultSettings
import com.deniscerri.ytdl.vault.VaultSortBy
import com.deniscerri.ytdl.vault.VaultTheftDetector
import com.deniscerri.ytdl.vault.VaultTheftSensitivity
import com.deniscerri.ytdl.vault.VaultUiItem
import com.deniscerri.ytdl.vault.crypto.VaultArgon2
import com.deniscerri.ytdl.vault.crypto.VaultDevicePepper
import com.deniscerri.ytdl.vault.crypto.VaultKeyfile
import com.deniscerri.ytdl.vault.download.VaultDownloadQueue
import com.deniscerri.ytdl.vault.ingest.VaultImporter
import com.deniscerri.ytdl.vault.sortVaultItems
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Private Vault main container handling Setup, Unlock (Password + Hardware Biometric CryptoObject
 * + Decoy + Exponential Backoff + Auto-Wipe), Gallery (Grid/List + in-RAM search + Play + Rename +
 * Export + Delete + SAF Cut & Move), and Vault Settings — composed cleanly with Material 3.
 */
class VaultActivity : AppCompatActivity() {

    private var uiState by mutableStateOf(VaultUiState())
    private var showProtectedResetDialog by mutableStateOf(false)
    private var showDeleteVaultDialog by mutableStateOf(false)
    private var isDeletingVault by mutableStateOf(false)

    private lateinit var pickerRepo: DeviceMediaRepository
    private lateinit var pickerThumbnails: DeviceThumbnailLoader
    private var allPickerVideos: List<DeviceMedia> = emptyList()
    private var visiblePickerVideos: List<DeviceMedia> = emptyList()
    private val selectedPickerIds = linkedSetOf<String>()

    private var allItems: List<VaultUiItem> = emptyList()
    private var visibleItems: List<VaultUiItem> = emptyList()
    private val selectedIds = linkedSetOf<String>()
    private var isSelectionMode = false
    private var vaultViewSettings = VaultSettings()

    private var setupOnlyMode = false
    private var openCbAfterUnlock = false
    private var finishOnStopForCbHandoff = false
    private var wasUnlockedInSession = false
    private var internalChildInFlight = false
    private var externalOverlayInFlight = false
    private var dialogAuthOverlayInFlight = false
    private var internalOverlayCount = 0
    private var smoothExitInFlight = false
    private var panicExited = false
    private var rootComposeView: ComposeView? = null

    private val sessionLockListener: () -> Unit = {
        handler.post {
            if (!isDestroyed) {
                allItems = emptyList()
                visibleItems = emptyList()
                selectedIds.clear()
                isSelectionMode = false
                val showingUnlockedContent = uiState.isUnlocked &&
                    uiState.stage !in setOf(
                        VaultStage.UNLOCK,
                        VaultStage.SETUP,
                        VaultStage.SETUP_KEYFILE,
                        VaultStage.SETUP_RECOVERY,
                    )
                uiState = uiState.copy(
                    isUnlocked = false,
                    allItems = emptyList(),
                    visibleItems = emptyList(),
                    selectedIds = emptySet(),
                    isSelectionMode = false,
                    isBlackout = showingUnlockedContent,
                )
            }
        }
    }

    private lateinit var theftDetector: VaultTheftDetector
    private lateinit var inactivityWatchdog: VaultRuntimeGuard.InactivityWatchdog
    private var selectedUnlockKeyfileBytes: ByteArray? = null
    private var onDialogKeyfilePicked: ((ByteArray, String) -> Unit)? = null
    private var pendingGeneratedKeyfile: VaultKeyfile.GeneratedKeyfile? = null
    private var pendingKeyfilePasswordChars: CharArray? = null
    private var pendingKeyfileDeviceBound: Boolean = false
    private var pendingOnboardingPasswordChars: CharArray? = null
    private var pendingOnboardingKeyfile: VaultKeyfile.GeneratedKeyfile? = null
    private var pendingOnboardingAutoWipeThreshold: Int = VaultSettings.DEFAULT_AUTO_WIPE_THRESHOLD
    private var preserveClipboardOnce: Boolean = false
    private var activeBiometricCancellation: CancellationSignal? = null
    private val activeDialogs = LinkedHashSet<android.app.Dialog>()
    private var overlayTimeoutRunnable: Runnable? = null

    private data class PendingOsDelete(
        val cleanupToken: VaultImporter.PendingTraceCleanup,
        val intentSender: android.content.IntentSender
    )

    private val pendingOsDeletes = ArrayDeque<PendingOsDelete>()
    private var activeOsDelete: PendingOsDelete? = null
    private var batchMovedAndDeleted = 0
    private var batchNeedsManualDelete = 0
    private var batchFailed = 0
    private var batchTotal = 0
    private var batchLastError: String? = null
    private var batchClosePickerOnComplete = false

    private val handler = Handler(Looper.getMainLooper())
    private var lockoutRunnable: Runnable? = null
    private val settingsIoMutex = Mutex()
    private var lastSettingsJob: Job? = null

    private val autoWipeOptions = intArrayOf(0, 5, 10, 20)
    private val inactivityOptions = intArrayOf(30, 60, 120, 300, 0)

    private val dialogFragmentOverlayCallbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
            if (f is DialogFragment) onInternalOverlayChanged(true)
        }

        override fun onFragmentStopped(fm: FragmentManager, f: Fragment) {
            if (f is DialogFragment) onInternalOverlayChanged(false)
        }
    }

    private val pickUnlockKeyfileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        setExternalOverlayInFlight(false)
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { readKeyfileFromUri(uri) }
            if (loaded == null) {
                uiState = uiState.copy(unlockError = getString(R.string.vault_keyfile_needed_error))
            } else {
                selectedUnlockKeyfileBytes?.fill(0)
                selectedUnlockKeyfileBytes = loaded.first
                uiState = uiState.copy(
                    selectedKeyfileLabel = loaded.second,
                    unlockError = null
                )
            }
        }
    }

    private val pickDialogKeyfileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        setExternalOverlayInFlight(false)
        val callback = onDialogKeyfilePicked
        onDialogKeyfilePicked = null
        if (uri == null || callback == null) return@registerForActivityResult
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { readKeyfileFromUri(uri) }
            if (loaded == null) {
                Toast.makeText(this@VaultActivity, R.string.vault_keyfile_needed_error, Toast.LENGTH_SHORT).show()
            } else {
                callback(loaded.first, loaded.second)
            }
        }
    }

    private val saveKeyfileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        setExternalOverlayInFlight(false)
        val generated = pendingGeneratedKeyfile
        val pwChars = pendingKeyfilePasswordChars
        val deviceBound = pendingKeyfileDeviceBound
        pendingGeneratedKeyfile = null
        pendingKeyfilePasswordChars = null
        if (uri == null || generated == null || pwChars == null) {
            generated?.wipe()
            pwChars?.fill('\u0000')
            refreshSettingsState()
            return@registerForActivityResult
        }
        showBusy(getString(R.string.vault_setting_change_password))
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(generated.keyfileBytes)
                        out.flush()
                    } ?: error("Cannot write keyfile")
                    VaultRepository.updateKeyProtection(
                        context = this@VaultActivity,
                        currentPasswordChars = pwChars,
                        currentKeyfileBytes = null,
                        enableDeviceBound = deviceBound,
                        newKeyfileBytes = generated.keyfileBytes.copyOf(),
                        newRecoverySecretBytes = generated.recoverySecretBytes.copyOf(),
                    )
                }.getOrDefault(false)
            }
            generated.wipe()
            pwChars.fill('\u0000')
            hideBusy()
            refreshSettingsState()
            if (ok) {
                Toast.makeText(this@VaultActivity, R.string.vault_keyfile_enabled_toast, Toast.LENGTH_SHORT).show()
            } else {
                handleSettingsCredentialFailure(R.string.vault_wrong_password)
            }
        }
    }

    private val saveOnboardingKeyfileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        setExternalOverlayInFlight(false)
        val generated = pendingOnboardingKeyfile
        if (uri == null || generated == null) return@registerForActivityResult
        showBusy(getString(R.string.vault_creating_vault))
        lifecycleScope.launch {
            val writeOk = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(generated.keyfileBytes)
                        out.flush()
                    } ?: error("Cannot write keyfile")
                    true
                }.getOrDefault(false)
            }
            if (!writeOk) {
                hideBusy()
                uiState = uiState.copy(setupError = getString(R.string.vault_keyfile_needed_error))
                return@launch
            }
            finalizeOnboardingVaultCreation(withKeyfile = true)
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                panicLockAndFinish()
            }
        }
    }

    private val pickerPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        setExternalOverlayInFlight(false)
        if (VaultSessionManager.isUnlocked.value && uiState.stage == VaultStage.PICKER) {
            loadPickerVideos()
        }
    }

    private val pickVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        setExternalOverlayInFlight(false)
        if (uris.isNotEmpty() && VaultSessionManager.isUnlocked.value) {
            handlePickedExternalUris(uris)
        }
    }

    private val pickVideoFallbackLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        setExternalOverlayInFlight(false)
        if (uri != null && VaultSessionManager.isUnlocked.value) {
            handlePickedExternalUris(listOf(uri))
        }
    }

    private val osDeleteLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        setExternalOverlayInFlight(false)
        val current = activeOsDelete
        activeOsDelete = null
        lifecycleScope.launch {
            if (current != null) {
                if (res.resultCode == RESULT_OK) {
                    VaultImporter.cleanupTraces(this@VaultActivity, current.cleanupToken)
                    batchMovedAndDeleted++
                } else {
                    withContext(Dispatchers.IO) {
                        VaultImporter.clearPendingTraceCleanup(this@VaultActivity, current.cleanupToken.uuid)
                    }
                    batchNeedsManualDelete++
                }
            }
            if (!launchNextPickerOsDelete()) {
                finishBatchImportInVault()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Always enforce FLAG_SECURE before the first frame renders.
        VaultRuntimeGuard.applyWindowSecurity(this, protectScreenshots = true)
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode) {
            VaultSessionManager.lockAndZeroize()
            finishAndRemoveTask()
            return
        }

        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)

        setupOnlyMode = intent.getBooleanExtra(EXTRA_SETUP_ONLY, false)
        openCbAfterUnlock = intent.getBooleanExtra(EXTRA_OPEN_CB_AFTER_UNLOCK, false)
        if (openCbAfterUnlock) {
            uiState = uiState.copy(unlockForConfidentialBrowser = true)
        }

        theftDetector = VaultTheftDetector(this) {
            onAutoLockTriggered(showToast = true)
        }
        inactivityWatchdog = VaultRuntimeGuard.InactivityWatchdog {
            onAutoLockTriggered(showToast = false)
        }

        pickerRepo = DeviceMediaRepository(this)
        pickerThumbnails = DeviceThumbnailLoader(this)

        supportFragmentManager.registerFragmentLifecycleCallbacks(dialogFragmentOverlayCallbacks, false)
        VaultSessionManager.registerOnLockListener(sessionLockListener)

        val composeView = ComposeView(this).apply {
            rootComposeView = this
            VaultRuntimeGuard.hardenView(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                YtdlnisTheme {
                    VaultScreen(
                        state = uiState,
                        pickerThumbnailLoader = pickerThumbnails,
                        onBackClick = { handleBackAction() },
                        onCreateVault = { pw, confirm, autoWipe -> handleCreateVault(pw, confirm, autoWipe) },
                        onOnboardingCreateKeyfile = { handleOnboardingCreateKeyfile() },
                        onOnboardingSkipKeyfile = { handleOnboardingSkipKeyfile() },
                        onOnboardingCopyRecoveryPhrase = { handleOnboardingCopyRecoveryPhrase() },
                        onOnboardingFinishRecovery = { handleOnboardingFinishRecovery() },
                        onUnlockPassword = { pw, recoveryPhrase -> handlePasswordUnlock(pw, recoveryPhrase) },
                        onUnlockBiometric = { triggerBiometricUnlock() },
                        onPickUnlockKeyfile = { launchUnlockKeyfilePicker() },
                        onForgotPassword = {
                            showProtectedResetDialog = true
                            applyCurrentWindowSecurity()
                        },
                        onCooldownElapsed = { renderCurrentState(autoTriggerBiometrics = false) },
                        onItemClick = { item ->
                            if (uiState.isSelectionMode) {
                                toggleItemSelection(item)
                            } else {
                                openVaultPlayer(item)
                            }
                        },
                        onItemLongClick = { item -> enterSelectionModeWith(item) },
                        onItemInfo = { item -> showVaultItemInfo(item) },
                        onItemRepair = { item -> confirmRepairVaultVideo(item) },
                        onItemRename = { item -> showRenameDialog(item) },
                        onItemExport = { item -> runRestore(listOf(item.meta.id), deleteFromVaultAfter = false) },
                        onItemDelete = { item -> showDeleteConfirmDialog(listOf(item)) },
                        onToggleSelectAll = { toggleSelectAll() },
                        onExitSelectionMode = { exitSelectionMode() },
                        onDeleteSelected = { confirmDeleteSelected() },
                        onExportSelected = { runRestore(selectedIds.toList(), deleteFromVaultAfter = false) },
                        onSearchQueryChange = { q ->
                            uiState = uiState.copy(searchQuery = q)
                            filterGallery(q)
                        },
                        onToggleSearch = {
                            val active = !uiState.isSearchActive
                            uiState = uiState.copy(isSearchActive = active)
                            if (!active) {
                                uiState = uiState.copy(searchQuery = "")
                                filterGallery("")
                            }
                        },
                        onOpenOptionsSheet = { openVaultViewOptions() },
                        onOpenSettings = { openVaultSettings() },
                        onOpenConfidentialBrowser = { openConfidentialBrowserFromVault() },
                        onLockVault = { smoothLockAndFinish() },
                        onOpenPicker = { openInAppVideoPicker() },
                        onPauseResumeVaultQueue = { handlePauseResumeVaultQueue() },
                        onCancelVaultJob = { jobUuid -> VaultDownloadQueue.cancelJob(this@VaultActivity, jobUuid) },
                        onCancelAllVaultJobs = { VaultDownloadQueue.cancelAll(this@VaultActivity) },
                        onRetryFailedVaultDownload = { failed -> handleRetryFailedVaultDownload(failed) },
                        onDismissFailedVaultDownload = { failed -> handleDismissFailedVaultDownload(failed) },
                        onRetryUnresolvedExportCleanups = { handleRetryUnresolvedExportCleanups() },
                        onDismissUnresolvedExportCleanup = { item -> handleDismissUnresolvedExportCleanup(item) },
                        onInspectUnreadableItems = { showUnreadableItemsDialog() },
                        onCloseSettings = { closeVaultSettings() },
                        onToggleBiometric = { enable -> handleToggleBiometric(enable) },
                        onTogglePasswordManager = { enable -> handleTogglePasswordManager(enable) },
                        onToggleStealth = { enable -> handleToggleStealth(enable) },
                        onSaveStealthPin = { pin -> handleSaveStealthPin(pin) },
                        onSetupDecoy = { showDecoyPasswordDialog() },
                        onClearDecoy = { handleClearDecoy() },
                        onChangePassword = { showChangePasswordDialog() },
                        onSelectAutoWipe = { promptSelectAutoWipe() },
                        onToggleResetCooldown = { enable -> handleToggleResetCooldown(enable) },
                        onToggleKeepOpen = { enable -> handleToggleKeepOpen(enable) },
                        onToggleLiveScrubPreview = { enabled -> handleToggleLiveScrubPreview(enabled) },
                        onSelectVideoEndBehavior = { mode -> persistQuickSettings(videoEndBehavior = mode) },
                        onToggleEndCountdown = { enabled -> persistQuickSettings(endCountdownEnabled = enabled) },
                        onToggleVaultEqualizer = { enabled ->
                            val updatedEq = com.deniscerri.ytdl.playback.audio.EqualizerStore.updateVaultState {
                                it.copy(enabled = enabled)
                            }
                            persistQuickSettings(
                                equalizerEnabled = enabled,
                                vaultEqualizerState = updatedEq,
                            )
                        },
                        onOpenSeekbarStyle = { openVaultSeekbarStyle() },
                        onCloseSeekbarStyle = { closeVaultSeekbarStyle() },
                        onSelectVaultSeekbarStyle = { style ->
                            com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore.loadVaultStyle(style)
                            persistQuickSettings(seekbarStyle = style)
                        },
                        onToggleScreenshotProtection = { enable -> handleToggleScreenshotProtection(enable) },
                        onSelectInactivityLock = { promptSelectInactivityLock() },
                        onSelectTheftSensitivity = { mode -> handleSelectTheftSensitivity(mode) },
                        onToggleDeviceBound = { enable -> handleToggleDeviceBound(enable) },
                        onToggleKeyfile = { enable -> handleToggleKeyfile(enable) },
                        onSetConcurrentDownloads = { count -> handleSetConcurrentDownloads(count) },
                        onSetConcurrentFragments = { count -> handleSetConcurrentFragments(count) },
                        onWipeVault = { confirmWipeVault() },
                        onInternalOverlayVisibilityChange = { visible -> onInternalOverlayChanged(visible) },
                        onClosePicker = { closeInAppVideoPicker() },
                        onPickerToggleItem = { media -> togglePickerSelection(media) },
                        onPickerToggleSelectAll = { togglePickerSelectAll() },
                        onPickerImportSelected = { importSelectedPickerVideos() },
                        onPickerGrantPermission = {
                            setExternalOverlayInFlight(true)
                            pickerPermissionLauncher.launch(DevicePermissions.required())
                        },
                        onPickerSearchChange = { q ->
                            uiState = uiState.copy(
                                pickerState = uiState.pickerState.copy(searchQuery = q)
                            )
                            filterPickerVideos(q)
                        },
                        onPickerToggleLayout = {
                            val next = !uiState.pickerState.isGridMode
                            uiState = uiState.copy(
                                pickerState = uiState.pickerState.copy(isGridMode = next)
                            )
                        },
                        onPickerOpenOptions = { openVaultPickerViewOptions() },
                        onPickerBrowseSystem = { launchExternalDocumentPicker() }
                    )

                    if (showProtectedResetDialog) {
                        VaultProtectedResetDialog(
                            onDismiss = {
                                showProtectedResetDialog = false
                                dialogAuthOverlayInFlight = false
                                applyCurrentWindowSecurity()
                            },
                            onResetComplete = {
                                showProtectedResetDialog = false
                                dialogAuthOverlayInFlight = false
                                wasUnlockedInSession = false
                                clearOnboardingSecrets()
                                renderCurrentState(autoTriggerBiometrics = false)
                            },
                            onRecovered = {
                                showProtectedResetDialog = false
                                dialogAuthOverlayInFlight = false
                                renderCurrentState(autoTriggerBiometrics = false)
                            },
                            onAuthOverlayStateChange = { inFlight ->
                                dialogAuthOverlayInFlight = inFlight
                                setExternalOverlayInFlight(inFlight)
                            },
                            onStateChanged = {
                                lifecycleScope.launch {
                                    val latestEnv = withContext(Dispatchers.IO) {
                                        VaultRepository.loadEnvelopeOrNull(this@VaultActivity)
                                    }
                                    uiState = uiState.copy(
                                        hasPendingReset = (latestEnv?.pendingResetAtMs ?: 0L) > 0L,
                                        pendingResetRemainingMs = latestEnv?.let {
                                            VaultRepository.getRemainingResetCooldownMs(this@VaultActivity, it)
                                        } ?: 0L,
                                        hasPendingAutoWipe = latestEnv?.hasPendingAutoWipe() == true,
                                        pendingAutoWipeRemainingMs = latestEnv?.let {
                                            VaultRepository.getRemainingAutoWipeCooldownMs(this@VaultActivity, it)
                                        } ?: 0L,
                                    )
                                }
                            }
                        )
                    }

                    if (showDeleteVaultDialog) {
                        VaultDeleteConfirmDialog(
                            isDeleting = isDeletingVault,
                            onDismiss = {
                                if (!isDeletingVault) showDeleteVaultDialog = false
                            },
                            onConfirmDelete = { executeConfirmedVaultDelete() },
                        )
                    }
                }
            }
        }
        setContentView(composeView)

        supportFragmentManager.setFragmentResultListener(
            MediaViewOptionsSheet.REQUEST_VAULT,
            this
        ) { _, bundle ->
            onVaultViewOptionsResult(bundle)
        }
        supportFragmentManager.setFragmentResultListener(
            MediaViewOptionsSheet.REQUEST_VAULT_PICKER,
            this
        ) { _, bundle ->
            onVaultPickerViewOptionsResult(bundle)
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleBackAction()
                }
            }
        )

        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        observeVaultDownloadQueue()
        renderCurrentState(autoTriggerBiometrics = true)
    }

    private fun observeVaultDownloadQueue() {
        lifecycleScope.launch {
            VaultDownloadQueue.jobs.collect { jobs ->
                if (VaultSessionManager.isUnlocked.value && !VaultSessionManager.isDecoySession) {
                    uiState = uiState.copy(vaultQueueJobs = jobs)
                }
            }
        }
        lifecycleScope.launch {
            VaultDownloadQueue.isPausedAll.collect { paused ->
                if (VaultSessionManager.isUnlocked.value && !VaultSessionManager.isDecoySession) {
                    uiState = uiState.copy(isVaultQueuePaused = paused)
                }
            }
        }
        lifecycleScope.launch {
            VaultDownloadQueue.completedVersion.collect { version ->
                if (version > 0L && VaultSessionManager.isUnlocked.value && !VaultSessionManager.isDecoySession) {
                    loadGallery()
                }
            }
        }
    }

    private fun onInternalOverlayChanged(visible: Boolean) {
        internalOverlayCount = (internalOverlayCount + if (visible) 1 else -1).coerceAtLeast(0)
        if (visible && uiState.isBlackout) {
            uiState = uiState.copy(isBlackout = false)
        }
    }

    private fun isGlobalIncognitoEnabled(): Boolean =
        runCatching { PreferenceManager.getDefaultSharedPreferences(this).getBoolean("incognito", false) }
            .getOrDefault(false)

    private fun shouldForceSecureWindow(): Boolean {
        val stage = uiState.stage
        return stage == VaultStage.SETUP ||
            stage == VaultStage.SETUP_KEYFILE ||
            stage == VaultStage.SETUP_RECOVERY ||
            stage == VaultStage.UNLOCK ||
            showProtectedResetDialog ||
            showDeleteVaultDialog ||
            isGlobalIncognitoEnabled()
    }

    private fun applyCurrentWindowSecurity() {
        val screenshotPref = if (VaultSessionManager.isUnlocked.value && VaultSessionManager.isDecoySession) {
            vaultViewSettings.screenshotProtectionEnabled
        } else {
            VaultRepository.isScreenshotProtectionEnabled(this)
        }
        val protect = shouldForceSecureWindow() || screenshotPref
        val allowAutofill = uiState.stage == VaultStage.UNLOCK &&
            !showProtectedResetDialog &&
            !showDeleteVaultDialog &&
            isPasswordManagerEnabled()
        VaultRuntimeGuard.applyWindowSecurity(this, protect)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            rootComposeView?.importantForAutofill = if (allowAutofill) {
                android.view.View.IMPORTANT_FOR_AUTOFILL_AUTO
            } else {
                android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
        }
    }

    private var externalOverlayLeaseToken: Long = 0L

    private fun setExternalOverlayInFlight(inFlight: Boolean) {
        externalOverlayInFlight = inFlight
        overlayTimeoutRunnable?.let { handler.removeCallbacks(it) }
        overlayTimeoutRunnable = null
        if (externalOverlayLeaseToken != 0L) {
            VaultSessionManager.releaseExternalOverlayLease(externalOverlayLeaseToken)
            externalOverlayLeaseToken = 0L
        }
        if (inFlight) {
            externalOverlayLeaseToken = VaultSessionManager.acquireExternalOverlayLease(EXTERNAL_OVERLAY_MAX_GRACE_MS)
            val r = Runnable {
                overlayTimeoutRunnable = null
                externalOverlayInFlight = false
                if (externalOverlayLeaseToken != 0L) {
                    VaultSessionManager.releaseExternalOverlayLease(externalOverlayLeaseToken)
                    externalOverlayLeaseToken = 0L
                }
                if (!hasWindowFocus() && !panicExited && !smoothExitInFlight && !internalChildInFlight) {
                    panicLockAndFinish()
                }
            }
            overlayTimeoutRunnable = r
            handler.postDelayed(r, EXTERNAL_OVERLAY_MAX_GRACE_MS)
        }
    }

    private fun cancelActiveBiometrics() {
        activeBiometricCancellation?.cancel()
        activeBiometricCancellation = null
    }

    private fun dismissAllVaultDialogs() {
        val dialogsCopy = activeDialogs.toList()
        activeDialogs.clear()
        for (d in dialogsCopy) {
            runCatching { if (d.isShowing) d.dismiss() }
        }
        runCatching {
            for (f in supportFragmentManager.fragments) {
                if (f is DialogFragment) {
                    runCatching { f.dismissAllowingStateLoss() }
                }
            }
        }
    }

    private fun showVaultDialog(
        dialog: AlertDialog,
        forceSecure: Boolean = false,
        allowAutofill: Boolean = false,
        onDismiss: (() -> Unit)? = null,
    ) {
        // MED-04: Respect Decoy's own screenshot setting instead of leaking Primary's flag.
        val screenshotPref = if (VaultSessionManager.isUnlocked.value && VaultSessionManager.isDecoySession) {
            vaultViewSettings.screenshotProtectionEnabled
        } else {
            VaultRepository.isScreenshotProtectionEnabled(this)
        }
        val protect = forceSecure || shouldForceSecureWindow() || screenshotPref
        if (protect) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        activeDialogs.add(dialog)
        onInternalOverlayChanged(true)
        dialog.setOnDismissListener {
            activeDialogs.remove(dialog)
            onInternalOverlayChanged(false)
            onDismiss?.invoke()
        }
        dialog.show()
        VaultRuntimeGuard.hardenWindow(dialog.window, protectScreenshots = protect, allowAutofill = allowAutofill)
    }

    private fun readKeyfileFromUri(uri: Uri): Pair<ByteArray, String>? = runCatching {
        val normalized = contentResolver.openInputStream(uri)?.use { input ->
            VaultKeyfile.normalizeKeyfileStream(input)
        } ?: return null
        val label = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: "vault_keyfile.ytdlkey"
        normalized to label
    }.getOrNull()

    private fun launchUnlockKeyfilePicker() {
        setExternalOverlayInFlight(true)
        runCatching {
            pickUnlockKeyfileLauncher.launch(arrayOf("*/*"))
        }.onFailure {
            setExternalOverlayInFlight(false)
        }
    }

    private fun syncRuntimeProtections() {
        applyCurrentWindowSecurity()
        // VA-H23: Never arm snatch/inactivity auto-lock while the user is writing down their
        // one-time 12-word recovery phrase on SETUP_RECOVERY.
        if (VaultSessionManager.isUnlocked.value && !panicExited && uiState.stage != VaultStage.SETUP_RECOVERY) {
            val s = vaultViewSettings
            theftDetector.start(s.theftLockSensitivity)
            inactivityWatchdog.arm(s.inactivityLockSeconds)
        } else {
            theftDetector.stop()
            inactivityWatchdog.disarm()
        }
    }

    private fun onAutoLockTriggered(showToast: Boolean) {
        if (panicExited || isFinishing || isDestroyed) return
        cancelActiveBiometrics()
        setExternalOverlayInFlight(false)
        dismissAllVaultDialogs()
        theftDetector.stop()
        inactivityWatchdog.disarm()
        scrubSensitiveClipboardIfPending()
        VaultSessionManager.lockAndZeroize()
        allItems = emptyList()
        visibleItems = emptyList()
        selectedIds.clear()
        isSelectionMode = false
        allPickerVideos = emptyList()
        visiblePickerVideos = emptyList()
        selectedPickerIds.clear()
        selectedUnlockKeyfileBytes?.fill(0)
        selectedUnlockKeyfileBytes = null
        onDialogKeyfilePicked = null
        pendingGeneratedKeyfile?.wipe()
        pendingGeneratedKeyfile = null
        pendingKeyfilePasswordChars?.fill('\u0000')
        pendingKeyfilePasswordChars = null
        clearOnboardingSecrets()
        showProtectedResetDialog = false
        showDeleteVaultDialog = false
        uiState = uiState.copy(
            isUnlocked = false,
            isDecoy = false,
            isSelectionMode = false,
            selectedIds = emptySet(),
            searchQuery = "",
            isSearchActive = false,
            allItems = emptyList(),
            visibleItems = emptyList(),
            vaultQueueJobs = emptyList(),
            isVaultQueuePaused = false,
            failedVaultDownloads = emptyList(),
            unresolvedExportCleanups = emptyList(),
            unreadableVaultItems = emptyList(),
            onboardingRecoveryWords = emptyList(),
            onboardingKeyfileEnabled = false,
            selectedKeyfileLabel = null,
            settingsData = VaultSettingsData(),
            pickerState = VaultPickerState(),
            isBlackout = false
        )
        applyCurrentWindowSecurity()
        if (showToast) {
            Toast.makeText(this, R.string.vault_locked_toast, Toast.LENGTH_SHORT).show()
        }
        configureUnlockScreen(autoTriggerBiometrics = false)
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (VaultSessionManager.isUnlocked.value) {
            inactivityWatchdog.poke()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun isPasswordManagerEnabled(): Boolean =
        VaultRepository.loadEnvelopeOrNull(this)?.passwordManagerEnabled == true

    private fun renderCurrentState(autoTriggerBiometrics: Boolean = false) {
        lifecycleScope.launch {
            val wiped = runCatching { VaultRepository.prepareEntry(this@VaultActivity) }.getOrElse {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@VaultActivity, R.string.vault_wipe_incomplete_warn, Toast.LENGTH_LONG).show()
                    finish()
                }
                return@launch
            }
            if (isFinishing || isDestroyed) return@launch
            if (wiped) Toast.makeText(this@VaultActivity, R.string.vault_auto_wiped, Toast.LENGTH_LONG).show()
            renderPrepared(autoTriggerBiometrics)
        }
    }

    private fun renderPrepared(autoTriggerBiometrics: Boolean) {
        stopLockoutTicker()
        when {
            !VaultRepository.isInitialized(this) -> {
                theftDetector.stop()
                inactivityWatchdog.disarm()
                uiState = uiState.copy(
                    stage = VaultStage.SETUP,
                    isInitialized = false,
                    isUnlocked = false,
                    isBlackout = false,
                    setupError = null
                )
                applyCurrentWindowSecurity()
            }
            !VaultSessionManager.isUnlocked.value -> {
                theftDetector.stop()
                inactivityWatchdog.disarm()
                configureUnlockScreen(autoTriggerBiometrics)
            }
            else -> {
                wasUnlockedInSession = true
                if (!preserveClipboardOnce && !isPasswordManagerEnabled()) {
                    VaultRuntimeGuard.scrubClipboard(this)
                }
                preserveClipboardOnce = false
                if (setupOnlyMode) {
                    setResult(RESULT_OK)
                    VaultSessionManager.lockAndZeroize()
                    smoothExitOnly()
                    return
                }
                if (openCbAfterUnlock) {
                    openCbAfterUnlock = false
                    internalChildInFlight = true
                    smoothExitInFlight = true
                    finishOnStopForCbHandoff = true
                    uiState = uiState.copy(
                        isBusy = true,
                        busyLabel = "Opening Private Browser…",
                        isBlackout = false,
                    )
                    if (com.deniscerri.ytdl.cb.CbLauncher.launchFromUnlockedVault(this, lockVaultOnClose = true)) {
                        return
                    }
                    internalChildInFlight = false
                    smoothExitInFlight = false
                    finishOnStopForCbHandoff = false
                    uiState = uiState.copy(isBusy = false, busyLabel = "")
                }
                val isDecoyNow = VaultSessionManager.isDecoySession
                uiState = uiState.copy(
                    stage = VaultStage.GALLERY,
                    isInitialized = true,
                    isUnlocked = true,
                    isDecoy = isDecoyNow,
                    onboardingRecoveryWords = emptyList(),
                    onboardingKeyfileEnabled = false,
                    vaultQueueJobs = if (isDecoyNow) emptyList() else VaultDownloadQueue.jobs.value,
                    isVaultQueuePaused = if (isDecoyNow) false else VaultDownloadQueue.isPausedAll.value,
                    failedVaultDownloads = if (isDecoyNow) emptyList() else uiState.failedVaultDownloads,
                    unresolvedExportCleanups = if (isDecoyNow) emptyList() else uiState.unresolvedExportCleanups,
                    unreadableVaultItems = if (isDecoyNow) emptyList() else uiState.unreadableVaultItems,
                )
                loadGallery()
            }
        }
    }

    private fun clearOnboardingSecrets() {
        pendingOnboardingPasswordChars?.fill('\u0000')
        pendingOnboardingPasswordChars = null
        pendingOnboardingKeyfile?.wipe()
        pendingOnboardingKeyfile = null
        pendingOnboardingAutoWipeThreshold = VaultSettings.DEFAULT_AUTO_WIPE_THRESHOLD
    }

    private var sensitiveClipboardPending = false

    private fun scrubSensitiveClipboardIfPending() {
        if (sensitiveClipboardPending) {
            sensitiveClipboardPending = false
            VaultRuntimeGuard.scrubClipboard(applicationContext)
        }
    }

    private fun copySensitiveToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
        sensitiveClipboardPending = true
        // Auto-scrub the sensitive recovery phrase after 60 seconds even if VaultActivity closes.
        val appCtx = applicationContext
        Handler(Looper.getMainLooper()).postDelayed(
            {
                sensitiveClipboardPending = false
                VaultRuntimeGuard.scrubClipboard(appCtx)
            },
            CLIPBOARD_AUTO_SCRUB_DELAY_MS
        )
    }

    private fun handleCreateVault(pw: CharArray, conf: CharArray, autoWipeThreshold: Int) {
        if (!VaultPasswordPolicy.accepts(pw)) {
            pw.fill('\u0000')
            conf.fill('\u0000')
            uiState = uiState.copy(setupError = getString(R.string.vault_password_requirements))
            return
        }
        if (!pw.contentEquals(conf)) {
            pw.fill('\u0000')
            conf.fill('\u0000')
            uiState = uiState.copy(setupError = getString(R.string.vault_password_mismatch))
            return
        }
        conf.fill('\u0000')
        clearOnboardingSecrets()
        pendingOnboardingPasswordChars = pw
        pendingOnboardingKeyfile = VaultKeyfile.generate()
        pendingOnboardingAutoWipeThreshold = autoWipeThreshold.coerceAtLeast(0)
        uiState = uiState.copy(
            stage = VaultStage.SETUP_KEYFILE,
            setupError = null,
            onboardingRecoveryWords = emptyList(),
            onboardingKeyfileEnabled = false,
        )
        applyCurrentWindowSecurity()
    }

    private fun handleOnboardingCreateKeyfile() {
        if (pendingOnboardingPasswordChars == null || pendingOnboardingKeyfile == null) {
            clearOnboardingSecrets()
            uiState = uiState.copy(stage = VaultStage.SETUP, setupError = null)
            return
        }
        uiState = uiState.copy(setupError = null)
        setExternalOverlayInFlight(true)
        runCatching {
            saveOnboardingKeyfileLauncher.launch("vault_keyfile.ytdlkey")
        }.onFailure { err ->
            setExternalOverlayInFlight(false)
            uiState = uiState.copy(setupError = err.message ?: "Error")
        }
    }

    private fun handleOnboardingSkipKeyfile() {
        showBusy(getString(R.string.vault_creating_vault))
        lifecycleScope.launch {
            finalizeOnboardingVaultCreation(withKeyfile = false)
        }
    }

    private suspend fun finalizeOnboardingVaultCreation(withKeyfile: Boolean) {
        val pw = pendingOnboardingPasswordChars
        val generated = pendingOnboardingKeyfile
        val autoWipe = pendingOnboardingAutoWipeThreshold
        if (pw == null || generated == null) {
            hideBusy()
            clearOnboardingSecrets()
            uiState = uiState.copy(stage = VaultStage.SETUP, setupError = null)
            return
        }
        val outcome = runCatching {
            VaultRepository.createVault(
                context = this@VaultActivity,
                passwordChars = pw.copyOf(),
                keyfileBytes = if (withKeyfile) generated.keyfileBytes.copyOf() else null,
                recoverySecretBytes = generated.recoverySecretBytes.copyOf(),
                autoWipeThreshold = autoWipe,
            )
        }
        hideBusy()
        outcome.onSuccess {
            pendingOnboardingPasswordChars?.fill('\u0000')
            pendingOnboardingPasswordChars = null
            uiState = uiState.copy(
                stage = VaultStage.SETUP_RECOVERY,
                isInitialized = true,
                isUnlocked = true,
                setupError = null,
                onboardingRecoveryWords = generated.recoveryWords,
                onboardingKeyfileEnabled = withKeyfile,
            )
            syncRuntimeProtections()
            if (withKeyfile) {
                Toast.makeText(this@VaultActivity, R.string.vault_keyfile_enabled_toast, Toast.LENGTH_SHORT).show()
            }
        }.onFailure { err ->
            uiState = uiState.copy(
                stage = VaultStage.SETUP_KEYFILE,
                setupError = err.message ?: "Error",
            )
        }
    }

    private fun handleOnboardingCopyRecoveryPhrase() {
        val phrase = pendingOnboardingKeyfile?.recoveryPhrase
            ?: uiState.onboardingRecoveryWords.takeIf { it.isNotEmpty() }?.joinToString(" ")
            ?: return
        copySensitiveToClipboard("Vault Recovery Phrase", phrase)
        preserveClipboardOnce = true
        Toast.makeText(this, R.string.vault_onboarding_recovery_copied, Toast.LENGTH_SHORT).show()
    }

    private fun handleOnboardingFinishRecovery() {
        clearOnboardingSecrets()
        uiState = uiState.copy(
            onboardingRecoveryWords = emptyList(),
            onboardingKeyfileEnabled = false,
        )
        if (setupOnlyMode) {
            setResult(RESULT_OK)
            VaultSessionManager.lockAndZeroize()
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        } else {
            renderCurrentState(autoTriggerBiometrics = false)
        }
    }

    private fun configureUnlockScreen(autoTriggerBiometrics: Boolean) {
        var env = when (val loadState = VaultRepository.loadEnvelopeState(this)) {
            is com.deniscerri.ytdl.vault.VaultEnvelopeLoadState.Loaded -> loadState.envelope
            is com.deniscerri.ytdl.vault.VaultEnvelopeLoadState.Missing -> return
            is com.deniscerri.ytdl.vault.VaultEnvelopeLoadState.Corrupted -> {
                uiState = uiState.copy(
                    stage = VaultStage.UNLOCK,
                    isInitialized = true,
                    isUnlocked = false,
                    isBlackout = false,
                    unlockForConfidentialBrowser = openCbAfterUnlock,
                    canBiometricUnlock = false,
                    unlockError = getString(R.string.vault_envelope_corrupted_error),
                )
                applyCurrentWindowSecurity()
                return
            }
        }
        var invalidatedNow = env.biometricInvalidated
        if (env.biometricEnabled && !env.keyfileEnabled) {
            val keyValid = !env.biometricWrappedDekIvB64.isNullOrBlank() &&
                !env.biometricWrappedDekCtB64.isNullOrBlank() &&
                VaultBiometrics.checkEnrolledKeyStillValid(this, env.biometricWrappedDekIvB64)
            if (!keyValid) {
                VaultRepository.clearBiometricEnrollment(this, dueToChange = true)
                env = VaultRepository.loadEnvelopeOrNull(this) ?: env
                invalidatedNow = true
            }
        }

        val remLockoutMs = VaultRepository.getRemainingLockoutMs(this, env)
        val isLockedOut = remLockoutMs > 0L
        if (isLockedOut) {
            startLockoutTicker(remLockoutMs)
        }

        // V-08: Never offer biometric bypass while 2FA Keyfile is enabled.
        val canBio = !invalidatedNow &&
            !env.keyfileEnabled &&
            env.biometricEnabled &&
            !env.biometricWrappedDekIvB64.isNullOrBlank() &&
            !env.biometricWrappedDekCtB64.isNullOrBlank() &&
            VaultBiometrics.isSupported(this)

        val remResetMs = VaultRepository.getRemainingResetCooldownMs(this, env)
        val remAutoWipeMs = VaultRepository.getRemainingAutoWipeCooldownMs(this, env)

        uiState = uiState.copy(
            stage = VaultStage.UNLOCK,
            isInitialized = true,
            isUnlocked = false,
            isBlackout = false,
            unlockForConfidentialBrowser = openCbAfterUnlock,
            unlockError = if (invalidatedNow && !env.keyfileEnabled) getString(R.string.vault_biometric_invalidated) else null,
            canBiometricUnlock = canBio,
            hasPendingReset = env.pendingResetAtMs > 0L,
            pendingResetRemainingMs = remResetMs,
            hasPendingAutoWipe = env.hasPendingAutoWipe(),
            pendingAutoWipeRemainingMs = remAutoWipeMs,
            keyfileRequired = env.keyfileEnabled,
            allowPasswordManagerAutofill = env.passwordManagerEnabled,
        )
        applyCurrentWindowSecurity()

        if (canBio && autoTriggerBiometrics && !isLockedOut) {
            triggerBiometricUnlock()
        }
    }

    private fun triggerBiometricUnlock() {
        val authGeneration = VaultSessionManager.generation()
        val env = VaultRepository.loadEnvelopeOrNull(this) ?: return
        // V-08: Refuse biometric unlock when 2FA keyfile is active or lockout timer is running.
        if (env.keyfileEnabled) {
            uiState = uiState.copy(canBiometricUnlock = false)
            return
        }
        val remLockoutMs = VaultRepository.getRemainingLockoutMs(this, env)
        if (remLockoutMs > 0L) {
            startLockoutTicker(remLockoutMs)
            return
        }
        val iv = env.biometricWrappedDekIvB64 ?: return
        val ct = env.biometricWrappedDekCtB64 ?: return
        cancelActiveBiometrics()
        setExternalOverlayInFlight(true)
        activeBiometricCancellation = VaultBiometrics.unlockWithBiometrics(
            context = this,
            title = if (openCbAfterUnlock) {
                "Unlock Confidential Browser"
            } else {
                getString(R.string.vault_biometric_title)
            },
            subtitle = if (openCbAfterUnlock) {
                "Private RAM browsing"
            } else {
                getString(R.string.vault_biometric_subtitle)
            },
            cancelText = getString(R.string.cancel),
            ivB64 = iv,
            ctB64 = ct,
            onSuccess = { dek ->
                activeBiometricCancellation = null
                setExternalOverlayInFlight(false)
                lifecycleScope.launch {
                    showBusy(getString(R.string.vault_unlock_button))
                    val unlocked = VaultRepository.finishBiometricUnlock(this@VaultActivity, dek, authGeneration)
                    hideBusy()
                    if (unlocked) {
                        renderCurrentState()
                    } else {
                        configureUnlockScreen(autoTriggerBiometrics = false)
                    }
                }
            },
            onInvalidated = {
                activeBiometricCancellation = null
                setExternalOverlayInFlight(false)
                VaultRepository.clearBiometricEnrollment(this, dueToChange = true)
                uiState = uiState.copy(
                    canBiometricUnlock = false,
                    unlockError = getString(R.string.vault_biometric_invalidated)
                )
            },
            onError = { msg ->
                activeBiometricCancellation = null
                setExternalOverlayInFlight(false)
                if (msg.contains("invalidat", ignoreCase = true) ||
                    msg.contains("permanently", ignoreCase = true)
                ) {
                    VaultRepository.clearBiometricEnrollment(this, dueToChange = true)
                    uiState = uiState.copy(
                        canBiometricUnlock = false,
                        unlockError = getString(R.string.vault_biometric_invalidated)
                    )
                }
            }
        )
    }

    private fun handlePasswordUnlock(chars: CharArray, recoveryPhraseChars: CharArray?) {
        if (chars.isEmpty()) {
            recoveryPhraseChars?.fill('\u0000')
            return
        }
        val env = VaultRepository.loadEnvelopeOrNull(this)
        val keyfileBytes: ByteArray? = if (env?.keyfileEnabled == true) {
            when {
                recoveryPhraseChars != null && recoveryPhraseChars.any { !it.isWhitespace() } -> {
                    val recovered = try {
                        VaultKeyfile.recoverFromPhraseChars(recoveryPhraseChars)
                    } finally {
                        recoveryPhraseChars.fill('\u0000')
                    }
                    if (recovered == null) {
                        chars.fill('\u0000')
                        uiState = uiState.copy(unlockError = getString(R.string.vault_recovery_phrase_invalid))
                        return
                    }
                    recovered
                }
                selectedUnlockKeyfileBytes != null -> {
                    recoveryPhraseChars?.fill('\u0000')
                    selectedUnlockKeyfileBytes!!.copyOf()
                }
                else -> {
                    // Allow password-only attempts even when Primary requires a keyfile so Decoy
                    // password unlocks seamlessly without leaking a keyfile-existence oracle.
                    recoveryPhraseChars?.fill('\u0000')
                    null
                }
            }
        } else {
            recoveryPhraseChars?.fill('\u0000')
            null
        }
        uiState = uiState.copy(unlockError = null)
        showBusy(getString(R.string.vault_unlock_button))
        lifecycleScope.launch {
            val outcome = runCatching {
                VaultRepository.unlockWithPassword(this@VaultActivity, chars, keyfileBytes = keyfileBytes)
            }
            hideBusy()
            outcome.onSuccess { res ->
                when (res) {
                    is VaultEnvelopeEngine.UnlockOutcome.Success -> {
                        selectedUnlockKeyfileBytes?.fill(0)
                        selectedUnlockKeyfileBytes = null
                        uiState = uiState.copy(selectedKeyfileLabel = null)
                        renderCurrentState()
                    }
                    is VaultEnvelopeEngine.UnlockOutcome.LockedOut -> {
                        startLockoutTicker(res.remainingMs)
                    }
                    is VaultEnvelopeEngine.UnlockOutcome.WrongPassword -> {
                        if (res.autoWiped) {
                            Toast.makeText(
                                this@VaultActivity,
                                R.string.vault_auto_wiped,
                                Toast.LENGTH_LONG
                            ).show()
                            renderCurrentState()
                        } else if (res.pendingAutoWipeScheduled) {
                            val remStr = com.deniscerri.ytdl.ui.compose.vault.formatVaultCooldownRemaining(
                                res.pendingAutoWipeRemainingMs
                            )
                            uiState = uiState.copy(
                                unlockError = getString(R.string.vault_auto_wipe_pending_scheduled, remStr),
                                hasPendingAutoWipe = true,
                                pendingAutoWipeRemainingMs = res.pendingAutoWipeRemainingMs,
                            )
                            if (res.backoffMs > 0L) {
                                startLockoutTicker(res.backoffMs)
                            }
                        } else {
                            val errText = res.remainingBeforeWipe?.let {
                                getString(R.string.vault_wrong_password_remaining, it)
                            } ?: getString(R.string.vault_wrong_password)
                            uiState = uiState.copy(unlockError = errText)
                            if (res.backoffMs > 0L) {
                                startLockoutTicker(res.backoffMs)
                            }
                        }
                    }
                }
            }.onFailure { err ->
                val errMsg = if (err is VaultEnvelopeEngine.KdfUnavailableException) {
                    getString(R.string.vault_kdf_unavailable)
                } else {
                    err.message ?: getString(R.string.vault_wrong_password)
                }
                uiState = uiState.copy(unlockError = errMsg)
            }
        }
    }

    private fun startLockoutTicker(remainingMs: Long) {
        stopLockoutTicker()
        // V-11: Count down using monotonic elapsedRealtime so manual OS clock changes cannot bypass it.
        val deadlineElapsed = SystemClock.elapsedRealtime() + remainingMs.coerceAtLeast(0L)
        val runnable = object : Runnable {
            override fun run() {
                val remMs = deadlineElapsed - SystemClock.elapsedRealtime()
                if (remMs <= 0L) {
                    uiState = uiState.copy(lockoutRemainingSeconds = null, unlockError = null)
                    lockoutRunnable = null
                } else {
                    val secs = ((remMs + 999L) / 1000L).toInt()
                    uiState = uiState.copy(lockoutRemainingSeconds = secs)
                    handler.postDelayed(this, 400L)
                }
            }
        }
        lockoutRunnable = runnable
        handler.post(runnable)
    }

    private fun stopLockoutTicker() {
        lockoutRunnable?.let { handler.removeCallbacks(it) }
        lockoutRunnable = null
    }

    private fun openInAppVideoPicker() {
        if (!VaultSessionManager.isUnlocked.value) return
        if (isSelectionMode) exitSelectionMode()
        selectedPickerIds.clear()
        uiState = uiState.copy(
            stage = VaultStage.PICKER,
            pickerState = uiState.pickerState.copy(
                selectedIds = emptySet(),
                searchQuery = "",
                hasPermission = DevicePermissions.hasVideo(this),
                isGridMode = vaultViewSettings.pickerLayoutMode == VaultLayoutMode.GRID,
                visibleFields = vaultViewSettings.pickerVisibleFields
            )
        )
        loadPickerVideos()
    }

    private fun closeInAppVideoPicker() {
        selectedPickerIds.clear()
        uiState = uiState.copy(stage = VaultStage.GALLERY)
    }

    private fun loadPickerVideos() {
        if (!VaultSessionManager.isUnlocked.value) return
        if (!DevicePermissions.hasVideo(this)) {
            allPickerVideos = emptyList()
            visiblePickerVideos = emptyList()
            uiState = uiState.copy(
                pickerState = uiState.pickerState.copy(
                    hasPermission = false,
                    isLoading = false,
                    allVideos = emptyList(),
                    visibleVideos = emptyList(),
                    selectedIds = emptySet()
                )
            )
            return
        }
        uiState = uiState.copy(
            pickerState = uiState.pickerState.copy(
                hasPermission = true,
                isLoading = true
            )
        )
        lifecycleScope.launch {
            val loaded = runCatching {
                pickerRepo.load(folderPath = null, includeAudio = false, includeVideo = true)
            }.getOrDefault(emptyList())
            if (!VaultSessionManager.isUnlocked.value) return@launch
            allPickerVideos = loaded
            val validIds = loaded.mapTo(hashSetOf()) { it.mediaId }
            selectedPickerIds.retainAll(validIds)
            filterPickerVideos(uiState.pickerState.searchQuery)
            if (loaded.isNotEmpty()) {
                launch(Dispatchers.IO) { runCatching { pickerThumbnails.warmUp(loaded) } }
            }
        }
    }

    private fun filterPickerVideos(query: String) {
        val sorted = sortDeviceMedia(
            items = allPickerVideos,
            sort = vaultViewSettings.pickerSortBy.toDeviceSort(),
            newestFirst = vaultViewSettings.pickerSortDescending,
            playedAt = emptyMap(),
            statusFor = { DevicePlayStatus.NEW }
        )
        val q = query.trim()
        val filtered = if (q.isEmpty()) {
            sorted
        } else {
            sorted.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.folderName.contains(q, ignoreCase = true)
            }
        }
        visiblePickerVideos = filtered
        uiState = uiState.copy(
            pickerState = uiState.pickerState.copy(
                hasPermission = DevicePermissions.hasVideo(this),
                isLoading = false,
                allVideos = allPickerVideos,
                visibleVideos = filtered,
                selectedIds = selectedPickerIds.toSet()
            )
        )
    }

    private fun togglePickerSelection(media: DeviceMedia) {
        if (!selectedPickerIds.add(media.mediaId)) {
            selectedPickerIds.remove(media.mediaId)
        }
        uiState = uiState.copy(
            pickerState = uiState.pickerState.copy(
                selectedIds = selectedPickerIds.toSet()
            )
        )
    }

    private fun togglePickerSelectAll() {
        val visibleIds = visiblePickerVideos.map { it.mediaId }
        if (visibleIds.isEmpty()) return
        if (visibleIds.all { it in selectedPickerIds }) {
            selectedPickerIds.removeAll(visibleIds.toSet())
        } else {
            selectedPickerIds.addAll(visibleIds)
        }
        uiState = uiState.copy(
            pickerState = uiState.pickerState.copy(
                selectedIds = selectedPickerIds.toSet()
            )
        )
    }

    private fun importSelectedPickerVideos() {
        if (!VaultSessionManager.isUnlocked.value) return
        val selected = allPickerVideos.filter { it.mediaId in selectedPickerIds }
        if (selected.isEmpty()) return
        val requests = selected.map { media ->
            VaultImporter.MoveSourceRequest(
                filePath = media.filePath,
                contentUri = media.contentUri,
                title = media.title,
                originalFileName = media.displayName,
                mimeType = media.mimeType,
                durationMs = media.durationMs,
                sizeBytes = media.sizeBytes,
                width = media.width,
                height = media.height,
                playbackMediaId = media.mediaId,
            )
        }
        showBatchImportDisclosureAndMove(requests, closePickerOnComplete = true)
    }

    private fun launchExternalDocumentPicker() {
        if (!VaultSessionManager.isUnlocked.value) return
        setExternalOverlayInFlight(true)
        try {
            pickVideoLauncher.launch(arrayOf("video/*"))
        } catch (_: Exception) {
            try {
                pickVideoFallbackLauncher.launch("video/*")
            } catch (e: Exception) {
                setExternalOverlayInFlight(false)
                Toast.makeText(this, e.message ?: "Failed to open picker", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun handlePickedExternalUris(uris: List<Uri>) {
        if (!VaultSessionManager.isUnlocked.value || uris.isEmpty()) return
        // VA-H11: Leave title empty and originalFileName null so VaultImporter resolves the real
        // OpenableColumns.DISPLAY_NAME instead of raw SAF document IDs like "primary:Movies/...".
        val requests = uris.map { uri ->
            VaultImporter.MoveSourceRequest(
                contentUri = uri,
                title = "",
                originalFileName = null,
            )
        }
        showBatchImportDisclosureAndMove(requests, closePickerOnComplete = false)
    }

    private fun enterSelectionModeWith(item: VaultUiItem) {
        if (!isSelectionMode) {
            isSelectionMode = true
        }
        selectedIds.add(item.meta.id)
        syncSelectionUi()
    }

    private fun toggleItemSelection(item: VaultUiItem) {
        if (!selectedIds.add(item.meta.id)) {
            selectedIds.remove(item.meta.id)
        }
        if (selectedIds.isEmpty()) {
            exitSelectionMode()
        } else {
            syncSelectionUi()
        }
    }

    private fun toggleSelectAll() {
        val visibleIds = visibleItems.map { it.meta.id }
        if (visibleIds.isEmpty()) return
        if (visibleIds.all { it in selectedIds }) {
            exitSelectionMode()
        } else {
            selectedIds.addAll(visibleIds)
            syncSelectionUi()
        }
    }

    private fun exitSelectionMode() {
        if (!isSelectionMode && selectedIds.isEmpty()) return
        isSelectionMode = false
        selectedIds.clear()
        syncSelectionUi()
    }

    private fun syncSelectionUi() {
        val active = isSelectionMode && selectedIds.isNotEmpty()
        isSelectionMode = active
        uiState = uiState.copy(
            isSelectionMode = active,
            selectedIds = selectedIds.toSet()
        )
    }

    private fun loadGallery() {
        if (!VaultSessionManager.isUnlocked.value) return
        lifecycleScope.launch {
            val loadedSettings = withContext(Dispatchers.IO) { VaultRepository.loadSettings(this@VaultActivity) }
            val galleryResult = VaultRepository.listItemsWithDiagnostics(
                context = this@VaultActivity,
                decoyConfigured = loadedSettings.decoyConfigured,
            )
            val loaded = galleryResult.items
            val decoy = VaultSessionManager.isDecoySession
            val failedList = if (decoy) {
                emptyList()
            } else {
                VaultRepository.listSealedFailedDownloads(
                    this@VaultActivity,
                    activeJobUuids = VaultDownloadQueue.activeJobUuids()
                )
            }
            val unresolvedExports = if (decoy) {
                emptyList()
            } else {
                VaultRepository.listUnresolvedExportCleanups(this@VaultActivity)
            }
            if (!VaultSessionManager.isUnlocked.value) return@launch
            vaultViewSettings = loadedSettings
            com.deniscerri.ytdl.playback.audio.EqualizerStore.loadVaultState(
                loadedSettings.vaultEqualizerState.copy(enabled = loadedSettings.equalizerEnabled)
            )
            com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore.loadVaultStyle(
                loadedSettings.seekbarStyle
            )
            syncRuntimeProtections()
            allItems = loaded
            val validIds = loaded.mapTo(hashSetOf()) { it.meta.id }
            selectedIds.retainAll(validIds)
            if (isSelectionMode && selectedIds.isEmpty()) {
                isSelectionMode = false
            }
            uiState = uiState.copy(
                vaultQueueJobs = if (decoy) emptyList() else VaultDownloadQueue.jobs.value,
                isVaultQueuePaused = if (decoy) false else VaultDownloadQueue.isPausedAll.value,
                failedVaultDownloads = failedList,
                unresolvedExportCleanups = unresolvedExports,
                unreadableVaultItems = if (decoy) emptyList() else galleryResult.unreadableItems,
            )
            filterGallery(uiState.searchQuery)
            syncSelectionUi()
        }
    }

    private fun handleRetryUnresolvedExportCleanups() {
        if (!VaultSessionManager.isUnlocked.value || VaultSessionManager.isDecoySession) return
        lifecycleScope.launch {
            val cleaned = VaultRepository.retryUnresolvedExportCleanups(this@VaultActivity)
            val remaining = VaultRepository.listUnresolvedExportCleanups(this@VaultActivity)
            if (!VaultSessionManager.isUnlocked.value) return@launch
            uiState = uiState.copy(unresolvedExportCleanups = remaining)
            val msg = when {
                remaining.isEmpty() -> "Interrupted export cleanup completed"
                cleaned > 0 -> "Cleaned $cleaned file(s); ${remaining.size} still need manual removal or folder permission"
                else -> "Still unable to remove ${remaining.size} file(s) — check storage permission or delete manually"
            }
            Toast.makeText(this@VaultActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun handleDismissUnresolvedExportCleanup(item: VaultRepository.UnresolvedExportCleanupItem) {
        if (!VaultSessionManager.isUnlocked.value || VaultSessionManager.isDecoySession) return
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Dismiss Cleanup Warning?")
            .setMessage(
                "Dismissing stops reminding you about \"${item.targetLabel}\". " +
                    "Make sure you have already deleted any partial file outside the Vault."
            )
            .setPositiveButton("Dismiss") { _, _ ->
                lifecycleScope.launch {
                    VaultRepository.dismissUnresolvedExportCleanup(this@VaultActivity, item.txId)
                    val remaining = VaultRepository.listUnresolvedExportCleanups(this@VaultActivity)
                    if (VaultSessionManager.isUnlocked.value) {
                        uiState = uiState.copy(unresolvedExportCleanups = remaining)
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        showVaultDialog(dialog)
    }

    private fun showUnreadableItemsDialog() {
        val damaged = uiState.unreadableVaultItems
        if (damaged.isEmpty() || VaultSessionManager.isDecoySession) return
        val details = buildString {
            append("The following encrypted entries could not be opened. Their files are kept untouched unless you remove them:\n\n")
            damaged.take(10).forEach { entry ->
                append("• ${entry.uuid.take(8)}… — ${entry.reason}\n")
            }
            if (damaged.size > 10) {
                append("\n…and ${damaged.size - 10} more.")
            }
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Unreadable Vault Items (${damaged.size})")
            .setMessage(details)
            .setPositiveButton("Keep Files", null)
            .setNeutralButton("Remove Damaged") { _, _ ->
                showBusy("Cleaning damaged entries…")
                lifecycleScope.launch {
                    try {
                        val res = VaultRepository.removeUnreadableItems(
                            context = this@VaultActivity,
                            uuids = damaged.map { it.uuid },
                            decoyConfigured = vaultViewSettings.decoyConfigured,
                        )
                        if (VaultSessionManager.isUnlocked.value) {
                            val msg = when {
                                res.allSucceeded -> "Removed ${res.deletedUuids.size} damaged entry(s)"
                                res.deletedUuids.isNotEmpty() || res.partialCleanupUuids.isNotEmpty() ->
                                    "Removed ${res.deletedUuids.size}; ${res.failedUuids.size + res.partialCleanupUuids.size} incomplete"
                                else -> "Could not remove damaged entries"
                            }
                            Toast.makeText(this@VaultActivity, msg, Toast.LENGTH_LONG).show()
                            loadGallery()
                        }
                    } finally {
                        hideBusy()
                    }
                }
            }
            .create()
        showVaultDialog(dialog)
    }

    private fun openConfidentialBrowserFromVault() {
        if (!VaultSessionManager.isUnlocked.value) return
        val meta = com.deniscerri.ytdl.cb.CbStorage.loadPublicMeta(this)
        if (meta.initialized && meta.authMode == com.deniscerri.ytdl.cb.CbAuthMode.LINKED_TO_VAULT) {
            internalChildInFlight = true
            val launched = com.deniscerri.ytdl.cb.CbLauncher.launchFromUnlockedVault(
                context = this,
                lockVaultOnClose = false,
            )
            if (!launched) {
                internalChildInFlight = false
            }
        } else {
            // Standalone or uninitialized Confidential Browser does not share a death-linked Vault
            // session — lock Private Vault immediately before handing off so Vault keys are never
            // left unlocked in RAM behind a Standalone browser.
            VaultSessionManager.lockAndZeroize()
            com.deniscerri.ytdl.cb.CbLauncher.launch(this)
            finish()
        }
    }

    private fun handlePauseResumeVaultQueue() {
        if (!VaultSessionManager.isUnlocked.value || VaultSessionManager.isDecoySession) return
        if (VaultDownloadQueue.isPausedAll.value) {
            VaultDownloadQueue.resumeAll(this)
        } else {
            VaultDownloadQueue.pauseAll(this)
        }
    }

    private fun handleRetryFailedVaultDownload(failed: VaultFailedDownload) {
        if (!VaultSessionManager.isUnlocked.value || VaultSessionManager.isDecoySession) return
        lifecycleScope.launch {
            val queued = VaultDownloadQueue.retryFailed(this@VaultActivity, failed)
            if (queued) {
                Toast.makeText(this@VaultActivity, R.string.vault_direct_url_queued, Toast.LENGTH_SHORT).show()
            }
            loadGallery()
        }
    }

    private fun handleDismissFailedVaultDownload(failed: VaultFailedDownload) {
        if (!VaultSessionManager.isUnlocked.value || VaultSessionManager.isDecoySession) return
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                VaultRepository.dismissSealedFailedDownload(this@VaultActivity, failed.id)
            }
            loadGallery()
        }
    }

    private fun filterGallery(query: String) {
        val sorted = sortVaultItems(allItems, vaultViewSettings.sortBy, vaultViewSettings.sortDescending)
        val q = query.trim()
        val filtered = if (q.isEmpty()) {
            sorted
        } else {
            sorted.filter {
                it.meta.title.contains(q, ignoreCase = true) ||
                    it.meta.author.contains(q, ignoreCase = true) ||
                    it.meta.website.contains(q, ignoreCase = true)
            }
        }
        visibleItems = filtered
        uiState = uiState.copy(
            allItems = allItems,
            visibleItems = filtered,
            layoutMode = vaultViewSettings.layoutMode,
            visibleFields = vaultViewSettings.visibleFields,
            sortBy = vaultViewSettings.sortBy,
            sortDescending = vaultViewSettings.sortDescending,
            selectedIds = selectedIds.toSet(),
            isSelectionMode = isSelectionMode
        )
    }

    private fun openVaultViewOptions() {
        if (!VaultSessionManager.isUnlocked.value) return
        if (supportFragmentManager.findFragmentByTag(MediaViewOptionsSheet.TAG) != null) return
        if (VaultSessionManager.isDecoySession) {
            MediaViewOptionsSheet.newVaultInstance(vaultViewSettings)
                .show(supportFragmentManager, MediaViewOptionsSheet.TAG)
            return
        }
        lifecycleScope.launch {
            val latest = withContext(Dispatchers.IO) {
                VaultRepository.loadSettings(this@VaultActivity)
            }
            if (!VaultSessionManager.isUnlocked.value || isFinishing || isDestroyed) return@launch
            if (supportFragmentManager.findFragmentByTag(MediaViewOptionsSheet.TAG) != null) return@launch
            vaultViewSettings = latest
            MediaViewOptionsSheet.newVaultInstance(latest)
                .show(supportFragmentManager, MediaViewOptionsSheet.TAG)
        }
    }

    private fun openVaultPickerViewOptions() {
        if (!VaultSessionManager.isUnlocked.value) return
        if (supportFragmentManager.findFragmentByTag(MediaViewOptionsSheet.TAG) != null) return
        if (VaultSessionManager.isDecoySession) {
            MediaViewOptionsSheet.newVaultPickerInstance(vaultViewSettings)
                .show(supportFragmentManager, MediaViewOptionsSheet.TAG)
            return
        }
        lifecycleScope.launch {
            val latest = withContext(Dispatchers.IO) {
                VaultRepository.loadSettings(this@VaultActivity)
            }
            if (!VaultSessionManager.isUnlocked.value || isFinishing || isDestroyed) return@launch
            if (supportFragmentManager.findFragmentByTag(MediaViewOptionsSheet.TAG) != null) return@launch
            vaultViewSettings = latest
            MediaViewOptionsSheet.newVaultPickerInstance(latest)
                .show(supportFragmentManager, MediaViewOptionsSheet.TAG)
        }
    }

    private fun onVaultViewOptionsResult(bundle: Bundle) {
        val layout = runCatching {
            VaultLayoutMode.valueOf(bundle.getString(MediaViewOptionsSheet.RESULT_VAULT_LAYOUT).orEmpty())
        }.getOrDefault(VaultLayoutMode.GRID)
        val sort = runCatching {
            VaultSortBy.valueOf(bundle.getString(MediaViewOptionsSheet.RESULT_VAULT_SORT).orEmpty())
        }.getOrDefault(VaultSortBy.DATE)
        val descending = bundle.getBoolean(MediaViewOptionsSheet.RESULT_VAULT_DESCENDING, true)
        val fields = bundle.getStringArrayList(MediaViewOptionsSheet.RESULT_VAULT_FIELDS)
            ?.mapNotNull { runCatching { VaultField.valueOf(it) }.getOrNull() }
            ?.toSet()
            ?: VaultSettings.DEFAULT_VISIBLE_FIELDS

        val layoutChanged = uiState.layoutMode != layout
        val optimistic = vaultViewSettings.copy(
            layoutMode = layout,
            sortBy = sort,
            sortDescending = descending,
            visibleFields = fields
        )
        vaultViewSettings = optimistic
        uiState = uiState.copy(
            layoutMode = if (layoutChanged) uiState.layoutMode else layout,
            sortBy = sort,
            sortDescending = descending,
            visibleFields = fields
        )
        filterGallery(uiState.searchQuery)
        if (layoutChanged) {
            // Brief settle beat so the View Options sheet clears before the List↔Grid morph plays
            lifecycleScope.launch {
                kotlinx.coroutines.delay(130L)
                if (!isFinishing && !isDestroyed && VaultSessionManager.isUnlocked.value) {
                    uiState = uiState.copy(layoutMode = layout)
                }
            }
        }

        if (VaultSessionManager.isUnlocked.value) {
            lastSettingsJob = lifecycleScope.launch {
                settingsIoMutex.withLock {
                    withContext(Dispatchers.IO) {
                        val base = if (VaultSessionManager.isDecoySession) {
                            optimistic
                        } else {
                            VaultRepository.loadSettings(this@VaultActivity)
                        }
                        val updated = base.copy(
                            layoutMode = layout,
                            sortBy = sort,
                            sortDescending = descending,
                            visibleFields = fields
                        )
                        VaultRepository.updateViewSettings(this@VaultActivity, updated)
                    }
                }
            }
        }
    }

    private fun onVaultPickerViewOptionsResult(bundle: Bundle) {
        val layout = runCatching {
            VaultLayoutMode.valueOf(bundle.getString(MediaViewOptionsSheet.RESULT_PICKER_LAYOUT).orEmpty())
        }.getOrDefault(VaultLayoutMode.GRID)
        val sort = runCatching {
            com.deniscerri.ytdl.vault.VaultPickerSortBy.valueOf(
                bundle.getString(MediaViewOptionsSheet.RESULT_PICKER_SORT).orEmpty()
            )
        }.getOrDefault(com.deniscerri.ytdl.vault.VaultPickerSortBy.DATE)
        val descending = bundle.getBoolean(MediaViewOptionsSheet.RESULT_PICKER_DESCENDING, true)
        val fields = bundle.getStringArrayList(MediaViewOptionsSheet.RESULT_PICKER_FIELDS)
            ?.mapNotNull { runCatching { VaultPickerField.valueOf(it) }.getOrNull() }
            ?.toSet()
            ?: VaultSettings.DEFAULT_PICKER_VISIBLE_FIELDS

        val targetGrid = layout == VaultLayoutMode.GRID
        val layoutChanged = uiState.pickerState.isGridMode != targetGrid
        val optimistic = vaultViewSettings.copy(
            pickerLayoutMode = layout,
            pickerSortBy = sort,
            pickerSortDescending = descending,
            pickerVisibleFields = fields
        )
        vaultViewSettings = optimistic
        uiState = uiState.copy(
            pickerState = uiState.pickerState.copy(
                isGridMode = if (layoutChanged) uiState.pickerState.isGridMode else targetGrid,
                visibleFields = fields
            )
        )
        filterPickerVideos(uiState.pickerState.searchQuery)
        if (layoutChanged) {
            lifecycleScope.launch {
                kotlinx.coroutines.delay(130L)
                if (!isFinishing && !isDestroyed && VaultSessionManager.isUnlocked.value) {
                    uiState = uiState.copy(
                        pickerState = uiState.pickerState.copy(isGridMode = targetGrid)
                    )
                }
            }
        }

        if (VaultSessionManager.isUnlocked.value) {
            lastSettingsJob = lifecycleScope.launch {
                settingsIoMutex.withLock {
                    withContext(Dispatchers.IO) {
                        val base = if (VaultSessionManager.isDecoySession) {
                            optimistic
                        } else {
                            VaultRepository.loadSettings(this@VaultActivity)
                        }
                        val updated = base.copy(
                            pickerLayoutMode = layout,
                            pickerSortBy = sort,
                            pickerSortDescending = descending,
                            pickerVisibleFields = fields
                        )
                        VaultRepository.updateViewSettings(this@VaultActivity, updated)
                    }
                }
            }
        }
    }

    private fun openVaultPlayer(item: VaultUiItem) {
        if (!VaultSessionManager.isUnlocked.value) return
        val orderedList = visibleItems.ifEmpty { allItems }
        val uuids = ArrayList<String>(orderedList.size)
        val titles = ArrayList<String>(orderedList.size)
        orderedList.forEach { entry ->
            uuids.add(entry.meta.id)
            titles.add(entry.meta.title)
        }
        val startIndex = uuids.indexOf(item.meta.id).coerceAtLeast(0)
        val launchPlayer = {
            if (VaultSessionManager.isUnlocked.value && !panicExited && !smoothExitInFlight) {
                internalChildInFlight = true
                startActivity(
                    VaultVideoPlayerActivity.createIntent(
                        context = this,
                        uuid = item.meta.id,
                        title = item.meta.title,
                        playlistUuids = uuids,
                        playlistTitles = titles,
                        startIndex = startIndex,
                    )
                )
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
        val pendingSave = lastSettingsJob
        if (pendingSave != null && pendingSave.isActive) {
            lifecycleScope.launch {
                pendingSave.join()
                launchPlayer()
            }
        } else {
            launchPlayer()
        }
    }

    private fun confirmDeleteSelected() {
        val targets = allItems.filter { it.meta.id in selectedIds }
        if (targets.isEmpty()) return
        showDeleteConfirmDialog(targets)
    }

    private fun showVaultItemInfo(item: VaultUiItem) {
        if (!VaultSessionManager.isUnlocked.value) return
        val decoy = VaultSessionManager.isDecoySession
        val itemsDir = com.deniscerri.ytdl.vault.VaultStorage.itemsDir(this, decoy = decoy, createIfMissing = false)
        val screenshotPref = if (decoy) {
            vaultViewSettings.screenshotProtectionEnabled
        } else {
            VaultRepository.isScreenshotProtectionEnabled(this)
        }
        val protect = shouldForceSecureWindow() || screenshotPref
        val cachedBmp = item.thumbnail?.takeIf { !it.isRecycled }
            ?: com.deniscerri.ytdl.vault.VaultThumbnailCache.getCached(item.meta.id, VaultSessionManager.generation())
        com.deniscerri.ytdl.ui.compose.play.showMediaInfoBottomSheetDialog(
            context = this,
            titleHint = item.meta.title,
            isVideoHint = true,
            isVault = true,
            secureWindow = protect,
            vaultThumbnail = cachedBmp,
            loadDetails = {
                com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.inspectVaultItem(
                    context = this,
                    meta = item.meta,
                    itemsDir = itemsDir,
                )
            },
            onDialogCreated = { d ->
                activeDialogs.add(d)
            },
            onDialogVisibilityChange = { visible ->
                if (!visible) {
                    activeDialogs.removeAll { !it.isShowing }
                }
                onInternalOverlayChanged(visible)
            },
        )
    }

    private fun confirmRepairVaultVideo(item: VaultUiItem) {
        if (!VaultSessionManager.isUnlocked.value) return
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.vault_repair_video)
            .setMessage(R.string.vault_repair_confirm_message)
            .setPositiveButton(R.string.vault_repair_video) { _, _ ->
                runRepairVaultVideo(item)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        showVaultDialog(dialog)
    }

    private fun runRepairVaultVideo(item: VaultUiItem) {
        if (!VaultSessionManager.isUnlocked.value) return
        showBusy(getString(R.string.vault_repairing_progress))
        lifecycleScope.launch {
            try {
                val result = com.deniscerri.ytdl.vault.ingest.VaultVideoRepairer.repairVaultVideo(
                    context = this@VaultActivity,
                    uuid = item.meta.id,
                    onProgress = { pct, stageLabel ->
                        inactivityWatchdog.poke()
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed && uiState.isBusy) {
                                uiState = uiState.copy(
                                    busyLabel = if (pct in 1..99) "$stageLabel ($pct%)" else stageLabel
                                )
                            }
                        }
                    }
                )
                hideBusy()
                if (!VaultSessionManager.isUnlocked.value) return@launch
                when (result) {
                    is com.deniscerri.ytdl.vault.ingest.VaultVideoRepairer.RepairResult.Repaired -> {
                        loadGallery()
                        Toast.makeText(
                            this@VaultActivity,
                            getString(R.string.vault_repair_success),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    is com.deniscerri.ytdl.vault.ingest.VaultVideoRepairer.RepairResult.Failed -> {
                        if (!result.lockedDuringRepair) {
                            Toast.makeText(
                                this@VaultActivity,
                                "${getString(R.string.vault_repair_failed)}: ${result.reason}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                hideBusy()
                throw ce
            } catch (err: Throwable) {
                hideBusy()
                if (VaultSessionManager.isUnlocked.value) {
                    val detail = com.deniscerri.ytdl.util.VideoPlayerUtil.sanitizeTechnicalErrorText(err.message)
                    val msg = if (detail != null) {
                        "${getString(R.string.vault_repair_failed)}: $detail"
                    } else {
                        getString(R.string.vault_repair_failed)
                    }
                    Toast.makeText(this@VaultActivity, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showRenameDialog(item: VaultUiItem) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val input = TextInputEditText(this).apply {
            setText(item.meta.title)
            VaultUiHelpers.hardenSensitiveEditText(this)
        }
        container.addView(input)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.vault_rename)
            .setView(container)
            .setPositiveButton(R.string.ok) { _, _ ->
                val newTitle = input.text?.toString()?.trim().orEmpty()
                if (newTitle.isNotEmpty()) {
                    lifecycleScope.launch {
                        VaultRepository.renameItem(this@VaultActivity, item.meta.id, newTitle)
                        loadGallery()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        showVaultDialog(dialog) {
            input.text?.clear()
        }
    }

    private fun runRestore(uuids: List<String>, deleteFromVaultAfter: Boolean) {
        if (uuids.isEmpty()) return
        showBusy(getString(R.string.vault_exporting_progress))
        lifecycleScope.launch {
            try {
                val batch = VaultRepository.restoreVaultItemsDetailed(
                    context = this@VaultActivity,
                    uuids = uuids,
                    deleteFromVaultAfter = deleteFromVaultAfter,
                    onProgress = { idx, count, written, total ->
                        // MED-07: Keep inactivity watchdog alive during active multi-GB decrypt/export.
                        inactivityWatchdog.poke()
                        if (total > 0L) {
                            val pct = ((written * 100L) / total).toInt().coerceIn(0, 100)
                            val prefix = if (count > 1) "${idx + 1}/$count · " else ""
                            uiState = uiState.copy(
                                busyLabel = "${getString(R.string.vault_exporting_progress)} ($prefix$pct%)"
                            )
                        }
                    }
                )
                hideBusy()
                exitSelectionMode()
                if (!VaultSessionManager.isUnlocked.value) return@launch
                if (deleteFromVaultAfter && batch.exported.isNotEmpty()) {
                    loadGallery()
                }
                val hasVaultDeleteIssue = batch.exported.any { it.vaultDeleteIncomplete }
                if (batch.allSucceeded && !hasVaultDeleteIssue && batch.exported.isNotEmpty()) {
                    val msg = if (batch.exported.size == 1) {
                        val item = batch.exported.first()
                        val folderName = java.io.File(item.destinationLabel).name.ifBlank { item.destinationLabel }
                        getString(
                            if (deleteFromVaultAfter) R.string.vault_decrypted_single_generic else R.string.vault_decrypted_copy_single_generic,
                            folderName
                        )
                    } else {
                        getString(
                            if (deleteFromVaultAfter) R.string.vault_decrypted_multi else R.string.vault_decrypted_copy_multi,
                            batch.exported.size
                        )
                    }
                    Toast.makeText(this@VaultActivity, msg, Toast.LENGTH_LONG).show()
                } else if (batch.exported.isNotEmpty()) {
                    val summary = buildString {
                        append("Exported ${batch.exported.size} video${if (batch.exported.size == 1) "" else "s"} outside the Vault:\n")
                        batch.exported.take(5).forEach { item ->
                            val folder = java.io.File(item.destinationLabel).name.ifBlank { item.destinationLabel }
                            append("• ${item.title} → $folder")
                            if (item.vaultDeleteIncomplete) append(" (Vault copy removal incomplete)")
                            append("\n")
                        }
                        if (batch.exported.size > 5) {
                            append("• +${batch.exported.size - 5} more exported\n")
                        }
                        if (batch.failed.isNotEmpty()) {
                            append("\nFailed (${batch.failed.size}):\n")
                            batch.failed.take(4).forEach { f ->
                                append("• ${f.title}: ${f.reason}\n")
                            }
                        }
                        if (batch.unattemptedCount > 0) {
                            append("\nNot started: ${batch.unattemptedCount}")
                        }
                    }
                    val dialog = MaterialAlertDialogBuilder(this@VaultActivity)
                        .setTitle("Export Completed Partially")
                        .setMessage(summary.trim())
                        .setPositiveButton(R.string.ok, null)
                        .create()
                    showVaultDialog(dialog)
                } else {
                    val reason = batch.failed.firstOrNull()?.reason
                        ?: if (batch.stoppedByLock) "Vault locked during export" else "Decrypt failed"
                    Toast.makeText(this@VaultActivity, reason, Toast.LENGTH_LONG).show()
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                hideBusy()
                throw ce
            } catch (err: Throwable) {
                hideBusy()
                if (VaultSessionManager.isUnlocked.value) {
                    Toast.makeText(this@VaultActivity, err.message ?: "Decrypt failed", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showDeleteConfirmDialog(items: List<VaultUiItem>) {
        if (items.isEmpty()) return
        val message = if (items.size == 1) {
            getString(R.string.vault_delete_confirm, items.first().meta.title)
        } else {
            getString(R.string.vault_delete_confirm_multi, items.size)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete)
            .setMessage(message)
            .setPositiveButton(R.string.delete) { _, _ ->
                showBusy(getString(R.string.delete))
                lifecycleScope.launch {
                    try {
                        val delResult = VaultRepository.deleteItems(this@VaultActivity, items.map { it.meta.id })
                        exitSelectionMode()
                        if (VaultSessionManager.isUnlocked.value) {
                            when {
                                delResult.allSucceeded -> {
                                    Toast.makeText(this@VaultActivity, R.string.vault_deleted, Toast.LENGTH_SHORT).show()
                                }
                                delResult.failedUuids.isNotEmpty() -> {
                                    val msg = buildString {
                                        if (delResult.deletedUuids.isNotEmpty()) {
                                            append("Deleted ${delResult.deletedUuids.size} item(s). ")
                                        }
                                        append("${delResult.failedUuids.size} item(s) could not be removed and were kept visible so you can retry.")
                                        if (delResult.partialCleanupUuids.isNotEmpty()) {
                                            append(" ${delResult.partialCleanupUuids.size} metadata cleanup(s) queued for automatic retry.")
                                        }
                                    }
                                    Toast.makeText(this@VaultActivity, msg, Toast.LENGTH_LONG).show()
                                }
                                else -> {
                                    Toast.makeText(
                                        this@VaultActivity,
                                        "Video removed; ${delResult.partialCleanupUuids.size} leftover metadata file(s) scheduled for automatic cleanup.",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                            loadGallery()
                        }
                    } finally {
                        hideBusy()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        showVaultDialog(dialog)
    }

    private fun showBatchImportDisclosureAndMove(
        requests: List<VaultImporter.MoveSourceRequest>,
        closePickerOnComplete: Boolean
    ) {
        if (isFinishing || isDestroyed || !VaultSessionManager.isUnlocked.value || requests.isEmpty()) return
        val message = if (requests.size == 1) {
            val req = requests.first()
            val label = req.title.ifBlank { req.originalFileName ?: "Selected Video" }
            getString(R.string.vault_import_disclosure_msg, label)
        } else {
            getString(R.string.vault_import_disclosure_multi_msg, requests.size)
        }
        val dialog = MaterialAlertDialogBuilder(this@VaultActivity)
            .setTitle(R.string.vault_import_title)
            .setMessage(message)
            .setPositiveButton(R.string.vault_import_continue) { _, _ ->
                executeBatchMoveInVault(requests, closePickerOnComplete)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        showVaultDialog(dialog)
    }

    private fun executeBatchMoveInVault(
        requests: List<VaultImporter.MoveSourceRequest>,
        closePickerOnComplete: Boolean
    ) {
        batchTotal = requests.size
        batchMovedAndDeleted = 0
        batchNeedsManualDelete = 0
        batchFailed = 0
        batchLastError = null
        batchClosePickerOnComplete = closePickerOnComplete
        pendingOsDeletes.clear()
        activeOsDelete = null

        val baseLabel = getString(R.string.vault_moving_progress)
        showBusy(if (batchTotal > 1) "$baseLabel (1/$batchTotal)" else baseLabel)

        lifecycleScope.launch {
            for ((index, req) in requests.withIndex()) {
                if (isFinishing || isDestroyed || !VaultSessionManager.isUnlocked.value) break
                val prefix = if (batchTotal > 1) "${index + 1}/$batchTotal · " else ""
                uiState = uiState.copy(busyLabel = "$baseLabel (${prefix}0%)")
                val result = runCatching {
                    VaultImporter.moveVideoToVault(
                        context = this@VaultActivity,
                        request = req,
                        onProgress = { written, total ->
                            // MED-07: Keep inactivity watchdog alive during active multi-GB vault import.
                            inactivityWatchdog.poke()
                            if (total > 0L) {
                                val pct = ((written * 100L) / total).toInt().coerceIn(0, 100)
                                uiState = uiState.copy(busyLabel = "$baseLabel ($prefix$pct%)")
                            }
                        }
                    )
                }
                result.onSuccess { outcome ->
                    when (outcome) {
                        is VaultImporter.MoveOutcome.MovedAndDeleted -> {
                            batchMovedAndDeleted++
                        }
                        is VaultImporter.MoveOutcome.RequiresOsDeletePermission -> {
                            pendingOsDeletes.addLast(
                                PendingOsDelete(
                                    cleanupToken = outcome.cleanupToken,
                                    intentSender = outcome.intentSender
                                )
                            )
                        }
                        is VaultImporter.MoveOutcome.ImportedNeedsManualDelete -> {
                            batchNeedsManualDelete++
                        }
                    }
                }.onFailure { err ->
                    batchFailed++
                    batchLastError = err.message ?: "Error"
                }
            }

            if (!launchNextPickerOsDelete()) {
                finishBatchImportInVault()
            }
        }
    }

    private fun launchNextPickerOsDelete(): Boolean {
        val next = pendingOsDeletes.removeFirstOrNull() ?: return false
        activeOsDelete = next
        setExternalOverlayInFlight(true)
        osDeleteLauncher.launch(IntentSenderRequest.Builder(next.intentSender).build())
        return true
    }

    private fun finishBatchImportInVault() {
        hideBusy()
        val totalImported = batchMovedAndDeleted + batchNeedsManualDelete
        if (batchTotal <= 1) {
            when {
                batchMovedAndDeleted == 1 -> Toast.makeText(
                    this,
                    R.string.vault_import_success_generic,
                    Toast.LENGTH_SHORT
                ).show()
                batchNeedsManualDelete == 1 -> Toast.makeText(
                    this,
                    R.string.vault_import_needs_delete_generic,
                    Toast.LENGTH_LONG
                ).show()
                else -> Toast.makeText(
                    this,
                    getString(R.string.vault_import_failed, batchLastError ?: "Error"),
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            val msg = when {
                totalImported == 0 ->
                    getString(R.string.vault_import_failed, batchLastError ?: "Error")
                batchFailed == 0 && batchNeedsManualDelete == 0 ->
                    getString(R.string.vault_import_batch_success, totalImported)
                batchFailed == 0 ->
                    getString(R.string.vault_import_batch_needs_delete, totalImported, batchNeedsManualDelete)
                else ->
                    getString(R.string.vault_import_batch_partial, totalImported, batchFailed)
            }
            Toast.makeText(
                this,
                msg,
                if (batchFailed > 0 || batchNeedsManualDelete > 0 || totalImported == 0) {
                    Toast.LENGTH_LONG
                } else {
                    Toast.LENGTH_SHORT
                }
            ).show()
        }
        if (totalImported > 0) {
            if (batchClosePickerOnComplete) {
                closeInAppVideoPicker()
            }
            loadGallery()
        }
    }

    private fun persistQuickSettings(
        autoWipeThreshold: Int? = null,
        stealthMode: Boolean? = null,
        keepOpenOnPlayerBack: Boolean? = null,
        liveScrubPreview: Boolean? = null,
        biometricsEnabled: Boolean? = null,
        passwordManagerEnabled: Boolean? = null,
        resetCooldownEnabled: Boolean? = null,
        screenshotProtectionEnabled: Boolean? = null,
        inactivityLockSeconds: Int? = null,
        theftLockSensitivity: VaultTheftSensitivity? = null,
        deviceBoundEnabled: Boolean? = null,
        keyfileEnabled: Boolean? = null,
        concurrentDownloads: Int? = null,
        concurrentFragments: Int? = null,
        videoEndBehavior: com.deniscerri.ytdl.vault.VaultVideoEndBehavior? = null,
        endCountdownEnabled: Boolean? = null,
        equalizerEnabled: Boolean? = null,
        vaultEqualizerState: com.deniscerri.ytdl.playback.audio.EqualizerState? = null,
        seekbarStyle: com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig? = null,
        onPersisted: (() -> Unit)? = null,
    ) {
        if (!VaultSessionManager.isUnlocked.value) return
        val clampedDownloads = concurrentDownloads?.coerceIn(
            VaultSettings.MIN_CONCURRENT_DOWNLOADS,
            VaultSettings.MAX_CONCURRENT_DOWNLOADS
        )
        val clampedFragments = concurrentFragments?.coerceIn(
            VaultSettings.MIN_CONCURRENT_FRAGMENTS,
            VaultSettings.MAX_CONCURRENT_FRAGMENTS
        )
        // Optimistic immediate UI update so toggles never stutter on disk/Keystore fsync.
        val curUi = uiState.settingsData
        uiState = uiState.copy(
            settingsData = curUi.copy(
                autoWipeThreshold = autoWipeThreshold ?: curUi.autoWipeThreshold,
                stealthEnabled = stealthMode ?: curUi.stealthEnabled,
                keepOpenInSession = keepOpenOnPlayerBack ?: curUi.keepOpenInSession,
                liveScrubPreview = liveScrubPreview ?: curUi.liveScrubPreview,
                videoEndBehavior = videoEndBehavior ?: curUi.videoEndBehavior,
                endCountdownEnabled = endCountdownEnabled ?: curUi.endCountdownEnabled,
                equalizerEnabled = equalizerEnabled ?: curUi.equalizerEnabled,
                seekbarStyle = seekbarStyle ?: curUi.seekbarStyle,
                biometricEnabled = biometricsEnabled ?: curUi.biometricEnabled,
                passwordManagerEnabled = passwordManagerEnabled ?: curUi.passwordManagerEnabled,
                resetCooldownEnabled = resetCooldownEnabled ?: curUi.resetCooldownEnabled,
                screenshotProtectionEnabled = screenshotProtectionEnabled ?: curUi.screenshotProtectionEnabled,
                inactivityLockSeconds = inactivityLockSeconds ?: curUi.inactivityLockSeconds,
                theftLockSensitivity = theftLockSensitivity ?: curUi.theftLockSensitivity,
                deviceBoundEnabled = deviceBoundEnabled ?: curUi.deviceBoundEnabled,
                keyfileEnabled = keyfileEnabled ?: curUi.keyfileEnabled,
                concurrentDownloads = clampedDownloads ?: curUi.concurrentDownloads,
                concurrentFragments = clampedFragments ?: curUi.concurrentFragments,
            )
        )

        lastSettingsJob = lifecycleScope.launch {
            settingsIoMutex.withLock {
                if (!VaultSessionManager.isUnlocked.value) return@withLock
                val saved = withContext(Dispatchers.IO) {
                    val decoy = VaultSessionManager.isDecoySession
                    val cur = VaultRepository.loadSettings(this@VaultActivity)
                    val env = if (decoy) null else VaultRepository.loadEnvelopeOrNull(this@VaultActivity)
                    val updated = cur.copy(
                        autoWipeThreshold = autoWipeThreshold ?: cur.autoWipeThreshold,
                        stealthMode = stealthMode ?: (env?.stealthEnabled ?: cur.stealthMode),
                        keepOpenOnPlayerBack = keepOpenOnPlayerBack ?: cur.keepOpenOnPlayerBack,
                        liveScrubPreview = liveScrubPreview ?: cur.liveScrubPreview,
                        videoEndBehavior = videoEndBehavior ?: cur.videoEndBehavior,
                        endCountdownEnabled = endCountdownEnabled ?: cur.endCountdownEnabled,
                        equalizerEnabled = equalizerEnabled ?: cur.equalizerEnabled,
                        vaultEqualizerState = (vaultEqualizerState ?: cur.vaultEqualizerState).copy(
                            enabled = equalizerEnabled ?: cur.equalizerEnabled,
                            applyToVideo = true,
                        ),
                        seekbarStyle = seekbarStyle ?: cur.seekbarStyle,
                        biometricsEnabled = biometricsEnabled ?: (env?.biometricEnabled ?: cur.biometricsEnabled),
                        passwordManagerEnabled = passwordManagerEnabled ?: cur.passwordManagerEnabled,
                        resetCooldownEnabled = resetCooldownEnabled ?: cur.resetCooldownEnabled,
                        screenshotProtectionEnabled = screenshotProtectionEnabled ?: (env?.screenshotProtectionEnabled ?: cur.screenshotProtectionEnabled),
                        inactivityLockSeconds = inactivityLockSeconds ?: cur.inactivityLockSeconds,
                        theftLockSensitivity = theftLockSensitivity ?: cur.theftLockSensitivity,
                        deviceBoundEnabled = if (decoy) (deviceBoundEnabled ?: cur.deviceBoundEnabled) else cur.deviceBoundEnabled,
                        keyfileEnabled = if (decoy) (keyfileEnabled ?: cur.keyfileEnabled) else cur.keyfileEnabled,
                        concurrentDownloads = (clampedDownloads ?: cur.concurrentDownloads)
                            .coerceIn(VaultSettings.MIN_CONCURRENT_DOWNLOADS, VaultSettings.MAX_CONCURRENT_DOWNLOADS),
                        concurrentFragments = (clampedFragments ?: cur.concurrentFragments)
                            .coerceIn(VaultSettings.MIN_CONCURRENT_FRAGMENTS, VaultSettings.MAX_CONCURRENT_FRAGMENTS),
                    )
                    if (!decoy && stealthMode == true && env?.hasStealthPin() == true && !env.stealthEnabled) {
                        VaultRepository.updateSettings(this@VaultActivity, updated.copy(stealthMode = true))
                    } else {
                        VaultRepository.updateSettings(this@VaultActivity, updated)
                    }
                    updated
                }
                vaultViewSettings = saved
                val refreshed = loadSettingsDataOnIo()
                if (!isFinishing && !isDestroyed && VaultSessionManager.isUnlocked.value) {
                    uiState = uiState.copy(settingsData = refreshed)
                    onPersisted?.invoke()
                }
            }
        }
    }

    private suspend fun loadSettingsDataOnIo(): VaultSettingsData = withContext(Dispatchers.IO) {
        val decoy = VaultSessionManager.isDecoySession
        val currentSettings = VaultRepository.loadSettings(this@VaultActivity)
        vaultViewSettings = currentSettings
        if (VaultSessionManager.isUnlocked.value) {
            com.deniscerri.ytdl.playback.audio.EqualizerStore.loadVaultState(
                currentSettings.vaultEqualizerState.copy(enabled = currentSettings.equalizerEnabled)
            )
            com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore.loadVaultStyle(
                currentSettings.seekbarStyle
            )
        }
        val rawEnv = VaultRepository.loadEnvelopeOrNull(this@VaultActivity)
        val env = if (decoy) null else rawEnv
        val kdfText = when {
            rawEnv?.kdfAlgorithm == com.deniscerri.ytdl.vault.VaultEnvelope.KDF_ARGON2ID -> "Argon2id · 64 MiB"
            rawEnv != null -> "PBKDF2 · 600k"
            VaultArgon2.isAvailable -> "Argon2id · 64 MiB"
            else -> "PBKDF2 · 600k"
        }
        VaultSettingsData(
            biometricEnabled = if (decoy) currentSettings.biometricsEnabled else env?.biometricEnabled == true,
            biometricAvailable = VaultBiometrics.isSupported(this@VaultActivity),
            biometricInvalidated = if (decoy) false else env?.biometricInvalidated == true,
            passwordManagerEnabled = if (decoy) currentSettings.passwordManagerEnabled else (env?.passwordManagerEnabled ?: currentSettings.passwordManagerEnabled),
            stealthEnabled = if (decoy) currentSettings.stealthMode else env?.stealthEnabled == true,
            stealthPinConfigured = if (decoy) currentSettings.stealthMode else env?.hasStealthPin() == true,
            decoyConfigured = if (decoy) false else (currentSettings.decoyConfigured || env?.hasLegacyDecoy() == true),
            autoWipeThreshold = if (decoy) currentSettings.autoWipeThreshold else (env?.autoWipeThreshold ?: currentSettings.autoWipeThreshold),
            keepOpenInSession = currentSettings.keepOpenOnPlayerBack,
            liveScrubPreview = currentSettings.liveScrubPreview,
            videoEndBehavior = currentSettings.videoEndBehavior,
            endCountdownEnabled = currentSettings.endCountdownEnabled,
            equalizerEnabled = currentSettings.equalizerEnabled,
            seekbarStyle = currentSettings.seekbarStyle,
            resetCooldownEnabled = env?.resetCooldownEnabled ?: currentSettings.resetCooldownEnabled,
            screenshotProtectionEnabled = env?.screenshotProtectionEnabled ?: currentSettings.screenshotProtectionEnabled,
            inactivityLockSeconds = currentSettings.inactivityLockSeconds,
            theftLockSensitivity = currentSettings.theftLockSensitivity,
            deviceBoundEnabled = if (decoy) currentSettings.deviceBoundEnabled else env?.deviceBoundEnabled == true,
            deviceBoundSupported = VaultDevicePepper.isAvailable(),
            keyfileEnabled = if (decoy) currentSettings.keyfileEnabled else env?.keyfileEnabled == true,
            concurrentDownloads = currentSettings.concurrentDownloads,
            concurrentFragments = currentSettings.concurrentFragments,
            kdfLabel = kdfText,
        )
    }

    private fun openVaultSettings() {
        if (!VaultSessionManager.isUnlocked.value) return
        refreshSettingsState()
        uiState = uiState.copy(stage = VaultStage.SETTINGS)
    }

    private fun closeVaultSettings() {
        uiState = uiState.copy(stage = VaultStage.GALLERY)
        if (allItems.isEmpty() && VaultSessionManager.isUnlocked.value) {
            loadGallery()
        }
    }

    private fun openVaultSeekbarStyle() {
        if (!VaultSessionManager.isUnlocked.value) return
        uiState = uiState.copy(stage = VaultStage.SEEKBAR_STYLE)
    }

    private fun closeVaultSeekbarStyle() {
        if (!VaultSessionManager.isUnlocked.value) return
        uiState = uiState.copy(stage = VaultStage.SETTINGS)
    }

    private fun refreshSettingsState() {
        lifecycleScope.launch {
            settingsIoMutex.withLock {
                if (!VaultSessionManager.isUnlocked.value) return@withLock
                val data = loadSettingsDataOnIo()
                if (!isFinishing && !isDestroyed && VaultSessionManager.isUnlocked.value) {
                    uiState = uiState.copy(settingsData = data)
                }
            }
        }
    }

    private fun handleSetConcurrentDownloads(value: Int) {
        val clamped = value.coerceIn(
            VaultSettings.MIN_CONCURRENT_DOWNLOADS,
            VaultSettings.MAX_CONCURRENT_DOWNLOADS
        )
        persistQuickSettings(concurrentDownloads = clamped) {
            if (!VaultSessionManager.isDecoySession) {
                VaultDownloadQueue.notifyTuningChanged(this)
            }
        }
    }

    private fun handleSetConcurrentFragments(value: Int) {
        val clamped = value.coerceIn(
            VaultSettings.MIN_CONCURRENT_FRAGMENTS,
            VaultSettings.MAX_CONCURRENT_FRAGMENTS
        )
        persistQuickSettings(concurrentFragments = clamped) {
            if (!VaultSessionManager.isDecoySession) {
                VaultDownloadQueue.notifyTuningChanged(this)
            }
        }
    }

    private fun handleToggleBiometric(enable: Boolean) {
        if (VaultSessionManager.isDecoySession) {
            persistQuickSettings(biometricsEnabled = enable)
            return
        }
        if (!enable) {
            uiState = uiState.copy(settingsData = uiState.settingsData.copy(biometricEnabled = false))
            lastSettingsJob = lifecycleScope.launch {
                settingsIoMutex.withLock {
                    withContext(Dispatchers.IO) {
                        VaultRepository.clearBiometricEnrollment(this@VaultActivity)
                    }
                    val data = loadSettingsDataOnIo()
                    if (!isFinishing && !isDestroyed && VaultSessionManager.isUnlocked.value) {
                        uiState = uiState.copy(settingsData = data)
                    }
                }
            }
        } else {
            lifecycleScope.launch {
                val env = withContext(Dispatchers.IO) {
                    VaultRepository.loadEnvelopeOrNull(this@VaultActivity)
                }
                if (isFinishing || isDestroyed || !VaultSessionManager.isUnlocked.value) return@launch
                // V-08: Biometric Quick Unlock cannot be enabled while 2FA Keyfile is active.
                if (env?.keyfileEnabled == true) {
                    Toast.makeText(this@VaultActivity, R.string.vault_biometric_disabled_by_keyfile, Toast.LENGTH_SHORT).show()
                    refreshSettingsState()
                    return@launch
                }
                cancelActiveBiometrics()
                setExternalOverlayInFlight(true)
                activeBiometricCancellation = VaultBiometrics.enrollBiometricDek(
                    context = this@VaultActivity,
                    title = getString(R.string.vault_setting_biometrics),
                    subtitle = getString(R.string.vault_biometric_subtitle),
                    cancelText = getString(R.string.cancel),
                    dekProvider = { VaultSessionManager.getKeyCopyOrNull() },
                    onResult = { res ->
                        activeBiometricCancellation = null
                        setExternalOverlayInFlight(false)
                        res.onSuccess { (iv, ct) ->
                            lastSettingsJob = lifecycleScope.launch {
                                settingsIoMutex.withLock {
                                    withContext(Dispatchers.IO) {
                                        VaultRepository.finishBiometricEnrollment(this@VaultActivity, iv, ct)
                                    }
                                    val data = loadSettingsDataOnIo()
                                    if (!isFinishing && !isDestroyed && VaultSessionManager.isUnlocked.value) {
                                        uiState = uiState.copy(settingsData = data)
                                    }
                                }
                            }
                        }.onFailure {
                            refreshSettingsState()
                        }
                    }
                )
            }
        }
    }

    private fun handleTogglePasswordManager(enable: Boolean) {
        persistQuickSettings(passwordManagerEnabled = enable)
    }

    private fun handleToggleKeepOpen(enable: Boolean) {
        persistQuickSettings(keepOpenOnPlayerBack = enable)
    }

    private fun handleToggleLiveScrubPreview(enabled: Boolean) {
        persistQuickSettings(liveScrubPreview = enabled)
    }

    private fun handleToggleResetCooldown(enable: Boolean) {
        persistQuickSettings(resetCooldownEnabled = enable)
    }

    private fun handleToggleScreenshotProtection(enable: Boolean) {
        persistQuickSettings(screenshotProtectionEnabled = enable) {
            applyCurrentWindowSecurity()
        }
    }

    private fun promptSelectInactivityLock() {
        val currentSec = uiState.settingsData.inactivityLockSeconds
        val idx = inactivityOptions.indexOf(currentSec).let { if (it < 0) 2 else it }
        val next = inactivityOptions[(idx + 1) % inactivityOptions.size]
        inactivityWatchdog.configure(next)
        persistQuickSettings(inactivityLockSeconds = next)
    }

    private fun handleSelectTheftSensitivity(mode: VaultTheftSensitivity) {
        if (VaultSessionManager.isUnlocked.value) {
            theftDetector.start(mode)
        }
        persistQuickSettings(theftLockSensitivity = mode)
    }

    /**
     * Handles failed credential verification in Settings (`changeMasterPassword`, `updateKeyProtection`,
     * `verifyPrimaryPasswordForKeyProtection`). If the failed attempt triggered an immediate auto-wipe
     * or locked the session, exits Settings immediately instead of leaving the user trapped (VA-H26).
     */
    private fun handleSettingsCredentialFailure(fallbackToastRes: Int? = R.string.vault_wrong_password): Boolean {
        if (!VaultSessionManager.isUnlocked.value) {
            dismissAllVaultDialogs()
            allItems = emptyList()
            visibleItems = emptyList()
            selectedIds.clear()
            isSelectionMode = false
            uiState = uiState.copy(
                isUnlocked = false,
                isDecoy = false,
                allItems = emptyList(),
                visibleItems = emptyList(),
                selectedIds = emptySet(),
                isSelectionMode = false,
                vaultQueueJobs = emptyList(),
                failedVaultDownloads = emptyList(),
                unresolvedExportCleanups = emptyList(),
                unreadableVaultItems = emptyList(),
                settingsData = VaultSettingsData(),
            )
            if (!VaultRepository.isInitialized(this)) {
                Toast.makeText(this, R.string.vault_auto_wiped, Toast.LENGTH_LONG).show()
            }
            renderCurrentState(autoTriggerBiometrics = false)
            return true
        }
        if (fallbackToastRes != null) {
            Toast.makeText(this, fallbackToastRes, Toast.LENGTH_SHORT).show()
        }
        return false
    }

    private fun handleToggleDeviceBound(enable: Boolean) {
        if (VaultSessionManager.isDecoySession) {
            // VA-M14: Maintain plausible UX in Decoy mode without touching Primary's envelope.
            promptPasswordForKeyProtection(
                title = if (enable) getString(R.string.vault_device_bound_enabled_toast) else getString(R.string.vault_device_bound_disabled_toast),
                requireCurrentKeyfile = false,
            ) { pwChars, _ ->
                pwChars.fill('\u0000')
                persistQuickSettings(deviceBoundEnabled = enable)
                Toast.makeText(
                    this,
                    if (enable) R.string.vault_device_bound_enabled_toast else R.string.vault_device_bound_disabled_toast,
                    Toast.LENGTH_SHORT,
                ).show()
            }
            return
        }
        lifecycleScope.launch {
            val env = withContext(Dispatchers.IO) {
                VaultRepository.loadEnvelopeOrNull(this@VaultActivity)
            } ?: return@launch
            if (isFinishing || isDestroyed || !VaultSessionManager.isUnlocked.value) return@launch
            promptPasswordForKeyProtection(
                title = if (enable) getString(R.string.vault_device_bound_enabled_toast) else getString(R.string.vault_device_bound_disabled_toast),
                requireCurrentKeyfile = env.keyfileEnabled
            ) { pwChars, currentKeyfileBytes ->
                showBusy(getString(R.string.vault_setting_change_password))
                lifecycleScope.launch {
                    val ok = VaultRepository.updateKeyProtection(
                        context = this@VaultActivity,
                        currentPasswordChars = pwChars,
                        currentKeyfileBytes = currentKeyfileBytes,
                        enableDeviceBound = enable,
                        newKeyfileBytes = if (env.keyfileEnabled) currentKeyfileBytes?.copyOf() else null,
                    )
                    hideBusy()
                    if (!ok && handleSettingsCredentialFailure(R.string.vault_wrong_password)) return@launch
                    refreshSettingsState()
                    if (ok) {
                        Toast.makeText(
                            this@VaultActivity,
                            if (enable) R.string.vault_device_bound_enabled_toast else R.string.vault_device_bound_disabled_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    private fun handleToggleKeyfile(enable: Boolean) {
        if (VaultSessionManager.isDecoySession) {
            // VA-M14: Update Decoy's local settings slot plausibly without writing a Primary keyfile.
            promptPasswordForKeyProtection(
                title = getString(if (enable) R.string.vault_keyfile_enabled_toast else R.string.vault_keyfile_disabled_toast),
                requireCurrentKeyfile = false,
            ) { pwChars, _ ->
                pwChars.fill('\u0000')
                persistQuickSettings(
                    keyfileEnabled = enable,
                    biometricsEnabled = if (enable) false else null,
                )
                Toast.makeText(
                    this,
                    if (enable) R.string.vault_keyfile_enabled_toast else R.string.vault_keyfile_disabled_toast,
                    Toast.LENGTH_SHORT,
                ).show()
            }
            return
        }
        lifecycleScope.launch {
            val env = withContext(Dispatchers.IO) {
                VaultRepository.loadEnvelopeOrNull(this@VaultActivity)
            } ?: return@launch
            if (isFinishing || isDestroyed || !VaultSessionManager.isUnlocked.value) return@launch
            if (enable) {
                promptPasswordForKeyProtection(
                    title = getString(R.string.vault_keyfile_recovery_title),
                    requireCurrentKeyfile = false
                ) { pwChars, _ ->
                    // VA-M21: Verify Master Password BEFORE generating/writing any `.ytdlkey` file.
                    showBusy(getString(R.string.vault_setting_change_password))
                    lifecycleScope.launch {
                        val verified = VaultRepository.verifyPrimaryPasswordForKeyProtection(
                            context = this@VaultActivity,
                            currentPasswordChars = pwChars.copyOf(),
                        )
                        hideBusy()
                        if (!verified) {
                            pwChars.fill('\u0000')
                            if (!handleSettingsCredentialFailure(R.string.vault_wrong_password)) {
                                refreshSettingsState()
                            }
                            return@launch
                        }
                        val generated = VaultKeyfile.generate()
                        showKeyfileRecoveryDialog(generated, pwChars, env.deviceBoundEnabled)
                    }
                }
            } else {
                promptPasswordForKeyProtection(
                    title = getString(R.string.vault_keyfile_disabled_toast),
                    requireCurrentKeyfile = env.keyfileEnabled
                ) { pwChars, currentKeyfileBytes ->
                    showBusy(getString(R.string.vault_setting_change_password))
                    lifecycleScope.launch {
                        val ok = VaultRepository.updateKeyProtection(
                            context = this@VaultActivity,
                            currentPasswordChars = pwChars,
                            currentKeyfileBytes = currentKeyfileBytes,
                            enableDeviceBound = env.deviceBoundEnabled,
                            newKeyfileBytes = null,
                        )
                        hideBusy()
                        if (!ok && handleSettingsCredentialFailure(R.string.vault_wrong_password)) return@launch
                        refreshSettingsState()
                        if (ok) {
                            Toast.makeText(
                                this@VaultActivity,
                                R.string.vault_keyfile_disabled_toast,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        }
    }

    private fun promptPasswordForKeyProtection(
        title: String,
        requireCurrentKeyfile: Boolean,
        onConfirmed: (passwordChars: CharArray, currentKeyfileBytes: ByteArray?) -> Unit,
    ) {
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val pwLayout = TextInputLayout(this).apply {
            hint = getString(R.string.vault_current_password_hint)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val pwInput = TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        pwLayout.addView(pwInput)
        VaultUiHelpers.colorOnReveal(pwLayout, pwInput)
        container.addView(pwLayout)

        var phraseInput: RecoveryWordGrid? = null
        var pickedKeyfileBytes: ByteArray? = null
        if (requireCurrentKeyfile) {
            val pickBtn = MaterialButton(this).apply {
                text = getString(R.string.vault_pick_keyfile_button)
                isAllCaps = false
            }
            pickBtn.setOnClickListener {
                onDialogKeyfilePicked = { bytes, label ->
                    pickedKeyfileBytes?.fill(0)
                    pickedKeyfileBytes = bytes
                    pickBtn.text = getString(R.string.vault_keyfile_selected_label, label)
                    phraseInput?.clearText()
                }
                setExternalOverlayInFlight(true)
                runCatching {
                    pickDialogKeyfileLauncher.launch(arrayOf("*/*"))
                }.onFailure {
                    setExternalOverlayInFlight(false)
                    onDialogKeyfilePicked = null
                }
            }
            container.addView(pickBtn)

            phraseInput = RecoveryWordGrid(this, allowLegacy = true).also { container.addView(it) }
        }

        val d = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(R.string.vault_device_bound_confirm_msg)
            .setView(android.widget.ScrollView(this).apply { addView(container) })
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel) { _, _ -> refreshSettingsState() }
            .create()
        showVaultDialog(d, forceSecure = true) {
            pwInput.text?.clear()
            phraseInput?.clearText()
            pickedKeyfileBytes?.fill(0)
            pickedKeyfileBytes = null
            onDialogKeyfilePicked = null
        }

        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            pwLayout.error = null
            val pwChars = VaultUiHelpers.readChars(pwInput)
            if (pwChars.size < 4) {
                pwChars.fill('\u0000')
                pwLayout.error = getString(R.string.vault_password_too_short)
                return@setOnClickListener
            }
            var kfBytes: ByteArray? = null
            if (requireCurrentKeyfile) {
                val phraseChars = phraseInput?.readChars()
                kfBytes = when {
                    phraseChars != null && phraseChars.any { !it.isWhitespace() } -> {
                        try {
                            VaultKeyfile.recoverFromPhraseChars(phraseChars)
                        } finally {
                            phraseChars.fill('\u0000')
                        }
                    }
                    pickedKeyfileBytes != null -> {
                        phraseChars?.fill('\u0000')
                        pickedKeyfileBytes!!.copyOf()
                    }
                    else -> {
                        phraseChars?.fill('\u0000')
                        null
                    }
                }
                if (kfBytes == null) {
                    pwChars.fill('\u0000')
                    Toast.makeText(this, R.string.vault_recovery_phrase_invalid, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
            }
            pwInput.text?.clear()
            phraseInput?.clearText()
            d.dismiss()
            onConfirmed(pwChars, kfBytes)
        }
    }

    private fun showKeyfileRecoveryDialog(
        generated: VaultKeyfile.GeneratedKeyfile,
        pwChars: CharArray,
        deviceBound: Boolean,
    ) {
        val density = resources.displayMetrics.density
        val padH = (24 * density).toInt()
        val padV = (12 * density).toInt()
        val rowPadV = (5 * density).toInt()
        val colGap = (12 * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV / 2)
        }
        val descView = android.widget.TextView(this).apply {
            text = getString(R.string.vault_keyfile_recovery_desc)
            textSize = 14f
            setPadding(0, 0, 0, (14 * density).toInt())
        }
        root.addView(descView)

        val rows = generated.recoveryWords.chunked(2)
        rows.forEachIndexed { rowIdx, rowWords ->
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, rowPadV, 0, rowPadV)
            }
            rowWords.forEachIndexed { colIdx, word ->
                val number = rowIdx * 2 + colIdx + 1
                val cell = android.widget.TextView(this).apply {
                    text = "$number. $word"
                    typeface = android.graphics.Typeface.MONOSPACE
                    textSize = 14f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIdx == 0) marginEnd = colGap
                    }
                }
                rowLayout.addView(cell)
            }
            if (rowWords.size == 1) {
                rowLayout.addView(
                    android.view.View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 0, 1f)
                    }
                )
            }
            root.addView(rowLayout)
        }

        val scroll = android.widget.ScrollView(this).apply {
            addView(root)
        }

        var proceeded = false
        val d = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.vault_keyfile_recovery_title)
            .setView(scroll)
            .setNeutralButton(R.string.vault_keyfile_copy_phrase, null)
            .setPositiveButton(R.string.vault_keyfile_save_and_enable) { _, _ ->
                proceeded = true
                pendingGeneratedKeyfile?.wipe()
                pendingKeyfilePasswordChars?.fill('\u0000')
                pendingGeneratedKeyfile = generated
                pendingKeyfilePasswordChars = pwChars
                pendingKeyfileDeviceBound = deviceBound
                setExternalOverlayInFlight(true)
                runCatching {
                    saveKeyfileLauncher.launch("vault_keyfile.ytdlkey")
                }.onFailure {
                    setExternalOverlayInFlight(false)
                    pendingGeneratedKeyfile?.wipe()
                    pendingKeyfilePasswordChars?.fill('\u0000')
                    pendingGeneratedKeyfile = null
                    pendingKeyfilePasswordChars = null
                    refreshSettingsState()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        showVaultDialog(d, forceSecure = true) {
            if (!proceeded) {
                generated.wipe()
                pwChars.fill('\u0000')
                refreshSettingsState()
            }
        }
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            copySensitiveToClipboard("Vault Recovery Phrase", generated.recoveryPhrase)
            Toast.makeText(this, R.string.vault_keyfile_phrase_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun promptSelectAutoWipe() {
        val currentThreshold = uiState.settingsData.autoWipeThreshold
        val idx = autoWipeOptions.indexOf(currentThreshold).let { if (it < 0) 2 else it }
        val next = autoWipeOptions[(idx + 1) % autoWipeOptions.size]
        persistQuickSettings(autoWipeThreshold = next)
    }

    private fun handleToggleStealth(enable: Boolean) {
        if (VaultSessionManager.isDecoySession) {
            if (!enable) {
                persistQuickSettings(stealthMode = false)
            } else {
                uiState = uiState.copy(
                    settingsData = uiState.settingsData.copy(stealthEnabled = true)
                )
            }
            return
        }
        if (!enable) {
            persistQuickSettings(stealthMode = false)
        } else if (uiState.settingsData.stealthPinConfigured) {
            persistQuickSettings(stealthMode = true)
        } else {
            // Reveal PIN setup card so user can save their initial stealth PIN
            uiState = uiState.copy(
                settingsData = uiState.settingsData.copy(stealthEnabled = true)
            )
        }
    }

    private fun handleSaveStealthPin(pinChars: CharArray) {
        if (pinChars.size < 4) {
            pinChars.fill('\u0000')
            Toast.makeText(this, R.string.vault_password_too_short, Toast.LENGTH_SHORT).show()
            return
        }
        showBusy(getString(R.string.vault_saving_stealth))
        lifecycleScope.launch {
            settingsIoMutex.withLock {
                if (!VaultSessionManager.isUnlocked.value) {
                    pinChars.fill('\u0000')
                    return@withLock
                }
                withContext(Dispatchers.IO) {
                    val cur = VaultRepository.loadSettings(this@VaultActivity)
                    VaultRepository.updateSettings(
                        context = this@VaultActivity,
                        newSettings = cur.copy(stealthMode = true),
                        newStealthPinChars = pinChars
                    )
                }
            }
            hideBusy()
            if (VaultSessionManager.isUnlocked.value) {
                refreshSettingsState()
                Toast.makeText(this@VaultActivity, R.string.vault_stealth_pin_active, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun handleClearDecoy() {
        val dialog = MaterialAlertDialogBuilder(this)
            .setMessage(R.string.vault_clear_decoy_warning)
            .setPositiveButton(R.string.vault_setting_clear_decoy) { _, _ -> confirmClearDecoy() }
            .setNegativeButton(R.string.cancel, null).create()
        showVaultDialog(dialog, forceSecure = true) {}
    }

    private fun confirmClearDecoy() {
        showBusy(getString(R.string.vault_removing_decoy))
        lifecycleScope.launch {
            VaultRepository.clearDecoyPassword(this@VaultActivity)
            hideBusy()
            refreshSettingsState()
            Toast.makeText(this@VaultActivity, R.string.vault_setting_decoy_not_set, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showChangePasswordDialog() {
        val pmEnabled = isPasswordManagerEnabled()
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        fun field(hintRes: Int, autofillHint: String): Pair<TextInputLayout, TextInputEditText> {
            val l = TextInputLayout(this).apply {
                hint = getString(hintRes)
                endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            }
            val e = TextInputEditText(this).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    importantForAutofill = if (pmEnabled) {
                        android.view.View.IMPORTANT_FOR_AUTOFILL_YES
                    } else {
                        android.view.View.IMPORTANT_FOR_AUTOFILL_NO
                    }
                    if (pmEnabled) {
                        setAutofillHints(autofillHint)
                    }
                }
            }
            l.addView(e)
            VaultUiHelpers.colorOnReveal(l, e)
            container.addView(l)
            return l to e
        }

        val curHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) android.view.View.AUTOFILL_HINT_PASSWORD else "password"
        val newHint = "newPassword"
        val (curLayout, curInput) = field(R.string.vault_current_password_hint, curHint)
        val (newLayout, newInput) = field(R.string.vault_new_password_hint, newHint)
        val (confLayout, confInput) = field(R.string.vault_confirm_password_hint, newHint)
        newLayout.helperText = getString(R.string.vault_password_requirements)

        // V-12: When 2FA Keyfile is active, require either the .ytdlkey file or 12-word recovery phrase
        // so changing the Master Password works seamlessly instead of always failing verification.
        val requireKeyfile = !VaultSessionManager.isDecoySession &&
            VaultRepository.loadEnvelopeOrNull(this)?.keyfileEnabled == true
        var phraseInput: RecoveryWordGrid? = null
        var pickedKeyfileBytes: ByteArray? = null
        if (requireKeyfile) {
            val pickBtn = MaterialButton(this).apply {
                text = getString(R.string.vault_pick_keyfile_button)
                isAllCaps = false
            }
            pickBtn.setOnClickListener {
                onDialogKeyfilePicked = { bytes, label ->
                    pickedKeyfileBytes?.fill(0)
                    pickedKeyfileBytes = bytes
                    pickBtn.text = getString(R.string.vault_keyfile_selected_label, label)
                    phraseInput?.clearText()
                }
                setExternalOverlayInFlight(true)
                runCatching {
                    pickDialogKeyfileLauncher.launch(arrayOf("*/*"))
                }.onFailure {
                    setExternalOverlayInFlight(false)
                    onDialogKeyfilePicked = null
                }
            }
            container.addView(pickBtn)

            phraseInput = RecoveryWordGrid(this, allowLegacy = true).also { container.addView(it) }
        }

        val d = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.vault_setting_change_password)
            .setView(android.widget.ScrollView(this).apply { addView(container) })
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        showVaultDialog(d, forceSecure = true, allowAutofill = pmEnabled) {
            curInput.text?.clear()
            newInput.text?.clear()
            confInput.text?.clear()
            phraseInput?.clearText()
            pickedKeyfileBytes?.fill(0)
            pickedKeyfileBytes = null
            onDialogKeyfilePicked = null
        }

        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            curLayout.error = null
            newLayout.error = null
            confLayout.error = null
            val cur = VaultUiHelpers.readChars(curInput)
            val nw = VaultUiHelpers.readChars(newInput)
            val cf = VaultUiHelpers.readChars(confInput)
            if (cur.isEmpty()) {
                cur.fill('\u0000'); nw.fill('\u0000'); cf.fill('\u0000')
                curLayout.error = getString(R.string.vault_wrong_password)
                return@setOnClickListener
            }
            if (!VaultPasswordPolicy.accepts(nw)) {
                cur.fill('\u0000'); nw.fill('\u0000'); cf.fill('\u0000')
                newLayout.error = getString(R.string.vault_password_requirements)
                return@setOnClickListener
            }
            if (!nw.contentEquals(cf)) {
                cur.fill('\u0000'); nw.fill('\u0000'); cf.fill('\u0000')
                confLayout.error = getString(R.string.vault_password_mismatch)
                return@setOnClickListener
            }
            cf.fill('\u0000')

            var kfBytes: ByteArray? = null
            if (requireKeyfile) {
                val phraseChars = phraseInput?.readChars()
                kfBytes = when {
                    phraseChars != null && phraseChars.any { !it.isWhitespace() } -> {
                        try {
                            VaultKeyfile.recoverFromPhraseChars(phraseChars)
                        } finally {
                            phraseChars.fill('\u0000')
                        }
                    }
                    pickedKeyfileBytes != null -> {
                        phraseChars?.fill('\u0000')
                        pickedKeyfileBytes!!.copyOf()
                    }
                    else -> {
                        phraseChars?.fill('\u0000')
                        null
                    }
                }
                if (kfBytes == null) {
                    cur.fill('\u0000'); nw.fill('\u0000')
                    Toast.makeText(this, R.string.vault_recovery_phrase_invalid, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
            }

            curInput.text?.clear()
            newInput.text?.clear()
            confInput.text?.clear()
            showBusy(getString(R.string.vault_setting_change_password))
            lifecycleScope.launch {
                val ok = VaultRepository.changeMasterPassword(
                    context = this@VaultActivity,
                    currentPasswordChars = cur,
                    newPasswordChars = nw,
                    currentKeyfileBytes = kfBytes,
                )
                hideBusy()
                if (ok) {
                    Toast.makeText(this@VaultActivity, R.string.vault_password_changed, Toast.LENGTH_SHORT).show()
                    d.dismiss()
                } else if (!handleSettingsCredentialFailure(fallbackToastRes = null)) {
                    curLayout.error = getString(R.string.vault_wrong_password)
                }
            }
        }
    }

    private fun showDecoyPasswordDialog() {
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        fun passwordRow(hintRes: Int): Pair<TextInputLayout, TextInputEditText> {
            val l = TextInputLayout(this).apply {
                hint = getString(hintRes)
                endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            }
            val e = TextInputEditText(this).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                VaultUiHelpers.hardenSensitiveEditText(this)
            }
            l.addView(e)
            VaultUiHelpers.colorOnReveal(l, e)
            container.addView(l)
            return l to e
        }

        val decoyExists = uiState.settingsData.decoyConfigured
        val keyfileActive = uiState.settingsData.keyfileEnabled
        var resetDecoyMode = false

        val oldPair = if (decoyExists) passwordRow(R.string.vault_decoy_current_password_hint) else null
        val (newLayout, newInput) = passwordRow(R.string.vault_decoy_new_password_hint)
        newLayout.helperText = getString(R.string.vault_password_requirements)

        val resetSwitch = if (decoyExists) {
            android.widget.CheckBox(this).apply {
                text = getString(R.string.vault_decoy_reset_mode_label)
                isChecked = false
                setPadding(0, (8 * density).toInt(), 0, (4 * density).toInt())
                container.addView(this)
            }
        } else null

        val primaryPair = if (keyfileActive || decoyExists) {
            passwordRow(R.string.vault_master_auth_hint).also { (l, _) ->
                l.visibility = if (keyfileActive) android.view.View.VISIBLE else android.view.View.GONE
            }
        } else null

        var phrase: RecoveryWordGrid? = null
        var pickedKeyfileBytes: ByteArray? = null
        if (keyfileActive) {
            val pickBtn = MaterialButton(this).apply {
                text = getString(R.string.vault_pick_keyfile_button)
                isAllCaps = false
            }
            pickBtn.setOnClickListener {
                onDialogKeyfilePicked = { bytes, label ->
                    pickedKeyfileBytes?.fill(0)
                    pickedKeyfileBytes = bytes
                    pickBtn.text = getString(R.string.vault_keyfile_selected_label, label)
                    phrase?.clearText()
                }
                setExternalOverlayInFlight(true)
                runCatching {
                    pickDialogKeyfileLauncher.launch(arrayOf("*/*"))
                }.onFailure {
                    setExternalOverlayInFlight(false)
                    onDialogKeyfilePicked = null
                }
            }
            container.addView(pickBtn)
            phrase = RecoveryWordGrid(this, allowLegacy = true).also { container.addView(it) }
        }

        resetSwitch?.setOnCheckedChangeListener { _, checked ->
            resetDecoyMode = checked
            oldPair?.first?.visibility = if (checked) android.view.View.GONE else android.view.View.VISIBLE
            if (checked) oldPair?.second?.text?.clear()
            primaryPair?.first?.visibility = if (checked || keyfileActive) android.view.View.VISIBLE else android.view.View.GONE
        }

        val d = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.vault_setting_decoy_password)
            .setMessage(R.string.vault_setting_decoy_summary)
            .setView(android.widget.ScrollView(this).apply { addView(container) })
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        showVaultDialog(d, forceSecure = true) {
            newInput.text?.clear()
            oldPair?.second?.text?.clear()
            primaryPair?.second?.text?.clear()
            phrase?.clearText()
            pickedKeyfileBytes?.fill(0)
            pickedKeyfileBytes = null
            onDialogKeyfilePicked = null
        }

        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            newLayout.error = null
            oldPair?.first?.error = null
            primaryPair?.first?.error = null

            val chars = VaultUiHelpers.readChars(newInput)
            if (!VaultPasswordPolicy.accepts(chars)) {
                chars.fill('\u0000')
                newLayout.error = getString(R.string.vault_password_requirements)
                return@setOnClickListener
            }

            val needCurrentDecoy = decoyExists && !resetDecoyMode
            val current = if (needCurrentDecoy) {
                VaultUiHelpers.readChars(oldPair!!.second).also {
                    if (it.isEmpty()) {
                        it.fill('\u0000')
                        chars.fill('\u0000')
                        oldPair.first.error = getString(R.string.vault_wrong_password)
                        return@setOnClickListener
                    }
                }
            } else null

            val needPrimaryAuth = keyfileActive || resetDecoyMode
            val master = if (needPrimaryAuth) {
                VaultUiHelpers.readChars(primaryPair!!.second).also {
                    if (it.isEmpty()) {
                        it.fill('\u0000')
                        current?.fill('\u0000')
                        chars.fill('\u0000')
                        primaryPair.first.error = getString(R.string.vault_wrong_password)
                        return@setOnClickListener
                    }
                }
            } else null

            var keyfile: ByteArray? = null
            if (keyfileActive) {
                val phraseChars = phrase?.readChars()
                keyfile = when {
                    phraseChars != null && phraseChars.any { !it.isWhitespace() } -> {
                        try { VaultKeyfile.recoverFromPhraseChars(phraseChars) } finally { phraseChars.fill('\u0000') }
                    }
                    pickedKeyfileBytes != null -> {
                        phraseChars?.fill('\u0000')
                        pickedKeyfileBytes!!.copyOf()
                    }
                    else -> {
                        phraseChars?.fill('\u0000')
                        null
                    }
                }
                if (keyfile == null) {
                    chars.fill('\u0000')
                    current?.fill('\u0000')
                    master?.fill('\u0000')
                    Toast.makeText(this, R.string.vault_recovery_phrase_invalid, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
            }

            newInput.text?.clear()
            oldPair?.second?.text?.clear()
            primaryPair?.second?.text?.clear()
            phrase?.clearText()
            val forceReset = resetDecoyMode
            d.dismiss()
            showBusy(getString(R.string.vault_creating_decoy))
            lifecycleScope.launch {
                val ok = VaultRepository.setDecoyPassword(
                    context = this@VaultActivity,
                    decoyPasswordChars = chars,
                    current = current,
                    keyfile = keyfile,
                    master = master,
                    forceResetChaffedDecoy = forceReset,
                )
                hideBusy()
                refreshSettingsState()
                Toast.makeText(
                    this@VaultActivity,
                    if (ok) R.string.vault_setting_decoy_active else R.string.vault_decoy_update_error,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun confirmWipeVault() {
        showDeleteVaultDialog = true
    }

    private fun executeConfirmedVaultDelete() {
        if (isDeletingVault) return
        isDeletingVault = true
        val wasDecoy = VaultSessionManager.isDecoySession
        lifecycleScope.launch {
            val wipeResult = withContext(Dispatchers.IO) {
                VaultRepository.deleteActiveVaultSessionResult(this@VaultActivity)
            }
            VaultSessionManager.lockAndZeroize()
            isDeletingVault = false
            showDeleteVaultDialog = false
            wasUnlockedInSession = false
            clearOnboardingSecrets()
            allItems = emptyList()
            visibleItems = emptyList()
            selectedIds.clear()
            isSelectionMode = false
            val stillInitialized = VaultRepository.isInitialized(this@VaultActivity)
            uiState = uiState.copy(
                isUnlocked = false,
                isInitialized = stillInitialized,
                isDecoy = false,
                isSelectionMode = false,
                selectedIds = emptySet(),
                allItems = emptyList(),
                visibleItems = emptyList(),
                vaultQueueJobs = emptyList(),
                isVaultQueuePaused = false,
                failedVaultDownloads = emptyList(),
                unresolvedExportCleanups = emptyList(),
                unreadableVaultItems = emptyList(),
                settingsData = VaultSettingsData(),
            )
            // MED-06: Explicitly surface unverified external cleanup instead of implying verified removal.
            when {
                !wipeResult.allClean -> {
                    Toast.makeText(this@VaultActivity, R.string.vault_wipe_incomplete_warn, Toast.LENGTH_LONG).show()
                }
                !wipeResult.externalCleanupVerified || wipeResult.unresolvedExternalCount > 0 -> {
                    Toast.makeText(
                        this@VaultActivity,
                        "Vault keys erased, but external temporary cleanup could not be fully verified.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                wasDecoy -> {
                    Toast.makeText(this@VaultActivity, R.string.vault_deleted, Toast.LENGTH_SHORT).show()
                }
            }
            // Primary delete -> Setup onboarding; Decoy-only delete -> Unlock screen (Primary intact).
            renderCurrentState(autoTriggerBiometrics = false)
        }
    }

    private fun showBusy(text: String) {
        uiState = uiState.copy(isBusy = true, busyLabel = text)
    }

    private fun hideBusy() {
        uiState = uiState.copy(isBusy = false, busyLabel = "")
    }

    private fun applyCloseTransition(enterAnim: Int, exitAnim: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, enterAnim, exitAnim)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(enterAnim, exitAnim)
        }
    }

    private fun handleBackAction() {
        if (uiState.isBusy) return
        when (uiState.stage) {
            VaultStage.SETUP_KEYFILE -> {
                clearOnboardingSecrets()
                uiState = uiState.copy(stage = VaultStage.SETUP, setupError = null)
                applyCurrentWindowSecurity()
            }
            VaultStage.SETUP_RECOVERY -> {
                val warn = MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.vault_onboarding_recovery_leave_title)
                    .setMessage(R.string.vault_onboarding_recovery_leave_msg)
                    .setPositiveButton(R.string.vault_onboarding_recovery_leave_continue) { _, _ ->
                        handleOnboardingFinishRecovery()
                    }
                    .setNegativeButton(R.string.vault_onboarding_recovery_leave_stay, null)
                    .create()
                showVaultDialog(warn, forceSecure = true)
            }
            VaultStage.PICKER -> closeInAppVideoPicker()
            VaultStage.SEEKBAR_STYLE -> closeVaultSeekbarStyle()
            VaultStage.SETTINGS -> closeVaultSettings()
            VaultStage.GALLERY -> {
                if (uiState.isSelectionMode) {
                    exitSelectionMode()
                } else {
                    smoothLockAndFinish()
                }
            }
            else -> smoothLockAndFinish()
        }
    }

    private fun smoothExitOnly() {
        if (panicExited) return
        smoothExitInFlight = true
        panicExited = true
        stopLockoutTicker()
        finish()
        applyCloseTransition(0, 0)
    }

    private fun smoothLockAndFinish() {
        if (panicExited) return
        smoothExitInFlight = true
        panicExited = true
        cancelActiveBiometrics()
        setExternalOverlayInFlight(false)
        dismissAllVaultDialogs()
        stopLockoutTicker()
        theftDetector.stop()
        inactivityWatchdog.disarm()
        scrubSensitiveClipboardIfPending()
        selectedUnlockKeyfileBytes?.fill(0)
        selectedUnlockKeyfileBytes = null
        clearOnboardingSecrets()
        allItems = emptyList()
        VaultSessionManager.lockAndZeroize()
        if (setupOnlyMode) {
            finish()
        } else {
            finishAndRemoveTask()
        }
        applyCloseTransition(0, 0)
    }

    private fun panicLockAndFinish() {
        if (panicExited) return
        panicExited = true
        cancelActiveBiometrics()
        setExternalOverlayInFlight(false)
        dismissAllVaultDialogs()
        stopLockoutTicker()
        theftDetector.stop()
        inactivityWatchdog.disarm()
        scrubSensitiveClipboardIfPending()
        selectedUnlockKeyfileBytes?.fill(0)
        selectedUnlockKeyfileBytes = null
        onDialogKeyfilePicked = null
        pendingGeneratedKeyfile?.wipe()
        pendingGeneratedKeyfile = null
        pendingKeyfilePasswordChars?.fill('\u0000')
        pendingKeyfilePasswordChars = null
        clearOnboardingSecrets()
        showProtectedResetDialog = false
        showDeleteVaultDialog = false
        uiState = uiState.copy(isBlackout = true, onboardingRecoveryWords = emptyList())
        allItems = emptyList()
        VaultSessionManager.lockAndZeroize()
        finishAndRemoveTask()
        applyCloseTransition(0, 0)
    }

    private fun shouldAllowPasswordManagerPause(): Boolean =
        !VaultSessionManager.isUnlocked.value &&
            uiState.stage == VaultStage.UNLOCK &&
            !showProtectedResetDialog &&
            isPasswordManagerEnabled()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::theftDetector.isInitialized) {
            theftDetector.notifyOrientationChanged()
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (isInMultiWindowMode) {
            panicLockAndFinish()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!internalChildInFlight &&
            !externalOverlayInFlight &&
            !smoothExitInFlight &&
            !shouldAllowPasswordManagerPause()
        ) {
            panicLockAndFinish()
        }
    }

    override fun onPause() {
        if (uiState.hasPendingAutoWipe || uiState.hasPendingReset) {
            lifecycleScope.launch(Dispatchers.IO) { runCatching { VaultRepository.checkpointWipes(applicationContext) } }
        }
        theftDetector.stop()
        inactivityWatchdog.disarm()
        val allowPmPause = shouldAllowPasswordManagerPause()
        if (!externalOverlayInFlight) {
            cancelActiveBiometrics()
        }
        if (!smoothExitInFlight && !allowPmPause && !externalOverlayInFlight && !internalChildInFlight) {
            uiState = uiState.copy(isBlackout = true)
        }
        super.onPause()
        if (!internalChildInFlight &&
            !externalOverlayInFlight &&
            !smoothExitInFlight &&
            !allowPmPause &&
            !panicExited
        ) {
            panicLockAndFinish()
        }
    }

    override fun onStop() {
        super.onStop()
        // Finish VaultActivity cleanly AFTER Confidential Browser has painted on top,
        // eliminating the dark gap during `:cb` cold start while leaving zero stale Vault behind.
        if (finishOnStopForCbHandoff && !isFinishing) {
            finishOnStopForCbHandoff = false
            stopLockoutTicker()
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode) {
            panicLockAndFinish()
            return
        }
        val returningFromChild = internalChildInFlight
        internalChildInFlight = false
        if (finishOnStopForCbHandoff) {
            finishOnStopForCbHandoff = false
            smoothExitInFlight = false
            uiState = uiState.copy(isBusy = false, busyLabel = "")
        }
        if (activeBiometricCancellation == null && !dialogAuthOverlayInFlight) {
            setExternalOverlayInFlight(false)
        }
        if (panicExited) return

        if ((returningFromChild || wasUnlockedInSession) && !VaultSessionManager.isUnlocked.value) {
            allItems = emptyList()
            finishAndRemoveTask()
            applyCloseTransition(0, 0)
            return
        }

        uiState = uiState.copy(isBlackout = false)
        applyCurrentWindowSecurity()
        if (VaultSessionManager.isUnlocked.value && uiState.stage != VaultStage.SETUP_RECOVERY) {
            loadGallery()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        setupOnlyMode = intent.getBooleanExtra(EXTRA_SETUP_ONLY, false)
        openCbAfterUnlock = intent.getBooleanExtra(EXTRA_OPEN_CB_AFTER_UNLOCK, false)
        uiState = uiState.copy(
            unlockForConfidentialBrowser = openCbAfterUnlock,
            isBlackout = false,
        )
        // MED-07: Never wipe the one-time 12-word recovery phrase onboarding screen on re-launch.
        if (uiState.stage == VaultStage.SETUP_RECOVERY) return
        renderCurrentState(autoTriggerBiometrics = !VaultSessionManager.isUnlocked.value)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && uiState.isBlackout && !panicExited) {
            uiState = uiState.copy(isBlackout = false)
            return
        }
        if (!panicExited &&
            !smoothExitInFlight &&
            !internalChildInFlight &&
            !externalOverlayInFlight &&
            VaultSessionManager.isUnlocked.value
        ) {
            val modalOpen = internalOverlayCount > 0 || showDeleteVaultDialog || showProtectedResetDialog
            uiState = uiState.copy(isBlackout = !hasFocus && !modalOpen)
        }
    }

    override fun onDestroy() {
        cancelActiveBiometrics()
        setExternalOverlayInFlight(false)
        dismissAllVaultDialogs()
        stopLockoutTicker()
        theftDetector.stop()
        inactivityWatchdog.disarm()
        scrubSensitiveClipboardIfPending()
        selectedUnlockKeyfileBytes?.fill(0)
        selectedUnlockKeyfileBytes = null
        onDialogKeyfilePicked = null
        clearOnboardingSecrets()
        pendingGeneratedKeyfile?.wipe()
        pendingGeneratedKeyfile = null
        pendingKeyfilePasswordChars?.fill('\u0000')
        pendingKeyfilePasswordChars = null
        supportFragmentManager.unregisterFragmentLifecycleCallbacks(dialogFragmentOverlayCallbacks)
        VaultSessionManager.unregisterOnLockListener(sessionLockListener)
        if (::pickerThumbnails.isInitialized) {
            runCatching { pickerThumbnails.close() }
        }
        runCatching { unregisterReceiver(screenOffReceiver) }
        rootComposeView = null
        allItems = emptyList()
        if (!internalChildInFlight) {
            VaultSessionManager.lockAndZeroize()
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_SETUP_ONLY = "vault_setup_only"
        const val EXTRA_OPEN_CB_AFTER_UNLOCK = "vault_open_cb_after_unlock"
        private const val EXTERNAL_OVERLAY_MAX_GRACE_MS = 90_000L
        private const val CLIPBOARD_AUTO_SCRUB_DELAY_MS = 60_000L

        fun createIntent(context: Context): Intent =
            Intent(context, VaultActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

        fun createSetupIntent(context: Context): Intent =
            Intent(context, VaultActivity::class.java).apply {
                putExtra(EXTRA_SETUP_ONLY, true)
            }
    }
}
