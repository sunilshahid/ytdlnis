package com.deniscerri.ytdl.vault.ui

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
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.ui.compose.vault.VaultImportScreen
import com.deniscerri.ytdl.ui.compose.vault.VaultImportStage
import com.deniscerri.ytdl.ui.compose.vault.VaultImportUiState
import com.deniscerri.ytdl.ui.compose.vault.VaultProtectedResetDialog
import com.deniscerri.ytdl.vault.VaultBiometrics
import com.deniscerri.ytdl.vault.VaultEnvelopeEngine
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultRuntimeGuard
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.deniscerri.ytdl.vault.VaultSettings
import com.deniscerri.ytdl.vault.VaultTheftDetector
import com.deniscerri.ytdl.vault.crypto.VaultKeyfile
import com.deniscerri.ytdl.vault.ingest.VaultImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Isolated secure modal flow for Flow B ("Move to Vault") triggered from Play tab, Device Files
 * tab, or Downloads History. Supports single or multi-video batches with `FLAG_SECURE`,
 * Master Password / Biometric authentication, honest disclosure, encrypted container verification,
 * OS delete permission fallback (Android 10+), and immediate session key wipe on completion.
 */
class VaultImportActivity : AppCompatActivity() {

    private data class PendingOsDelete(
        val cleanupToken: VaultImporter.PendingTraceCleanup,
        val intentSender: android.content.IntentSender
    )

    private var uiState by mutableStateOf(VaultImportUiState())
    private var showProtectedResetDialog by mutableStateOf(false)

    private var batchTotalCount = 0
    private var movedAndDeletedCount = 0
    private var needsManualDeleteCount = 0
    private var failedCount = 0
    private var lastFailureMessage: String? = null
    private val pendingOsDeletes = ArrayDeque<PendingOsDelete>()
    private var activeOsDelete: PendingOsDelete? = null

    private var externalPromptInFlight = false
    private var dialogAuthOverlayInFlight = false
    private var unlockingInFlight = false
    private var importingInFlight = false
    private var completedOrAborted = false
    private var lockoutJob: Job? = null
    private var rootComposeView: ComposeView? = null
    private var cachedRequests: List<VaultImporter.MoveSourceRequest> = emptyList()
    private var selectedKeyfileBytes: ByteArray? = null
    private var pendingOnboardingPasswordChars: CharArray? = null
    private var pendingOnboardingKeyfile: VaultKeyfile.GeneratedKeyfile? = null
    private var pendingOnboardingAutoWipeThreshold: Int = VaultSettings.DEFAULT_AUTO_WIPE_THRESHOLD
    private var activeBiometricCancellation: CancellationSignal? = null
    private lateinit var theftDetector: VaultTheftDetector
    private lateinit var inactivityWatchdog: VaultRuntimeGuard.InactivityWatchdog
    private val handler = Handler(Looper.getMainLooper())
    private var overlayTimeoutRunnable: Runnable? = null

    private val saveOnboardingKeyfileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        setExternalPromptInFlight(false)
        val generated = pendingOnboardingKeyfile
        if (uri == null || generated == null) return@registerForActivityResult
        unlockingInFlight = true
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
                unlockingInFlight = false
                uiState = uiState.copy(
                    stage = VaultImportStage.SETUP_KEYFILE,
                    setupError = getString(R.string.vault_keyfile_needed_error),
                )
                return@launch
            }
            finalizeOnboardingVaultCreation(withKeyfile = true)
        }
    }

    private val pickKeyfileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        setExternalPromptInFlight(false)
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val norm = contentResolver.openInputStream(uri)?.use {
                        VaultKeyfile.normalizeKeyfileStream(it)
                    } ?: return@runCatching null
                    val label = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    } ?: uri.lastPathSegment ?: "vault_keyfile.ytdlkey"
                    norm to label
                }.getOrNull()
            }
            if (loaded != null) {
                selectedKeyfileBytes?.fill(0)
                selectedKeyfileBytes = loaded.first
                uiState = uiState.copy(selectedKeyfileLabel = loaded.second, unlockError = null)
            }
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                panicLockAndFinish()
            }
        }
    }

    private val osDeleteLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        setExternalPromptInFlight(false)
        val current = activeOsDelete
        activeOsDelete = null
        lifecycleScope.launch {
            if (current != null) {
                if (result.resultCode == RESULT_OK) {
                    VaultImporter.cleanupTraces(this@VaultImportActivity, current.cleanupToken)
                    movedAndDeletedCount++
                } else {
                    withContext(Dispatchers.IO) {
                        VaultImporter.clearPendingTraceCleanup(
                            this@VaultImportActivity,
                            current.cleanupToken.uuid,
                        )
                    }
                    needsManualDeleteCount++
                }
            }
            if (!launchNextPendingOsDelete()) {
                finishBatchOutcome()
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

        theftDetector = VaultTheftDetector(this) { panicLockAndFinish() }
        inactivityWatchdog = VaultRuntimeGuard.InactivityWatchdog { panicLockAndFinish() }

        val composeView = ComposeView(this).apply {
            rootComposeView = this
            VaultRuntimeGuard.hardenView(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                YtdlnisTheme {
                    VaultImportScreen(
                        state = uiState,
                        onContinueDisclosure = { ensureUnlockedThenMove(cachedRequests) },
                        onCancel = {
                            if (!unlockingInFlight && !importingInFlight) {
                                completeAndLock(RESULT_CANCELED)
                            }
                        },
                        onCreateVault = { pw, conf, autoWipe -> submitSetup(pw, conf, autoWipe) },
                        onOnboardingCreateKeyfile = { handleOnboardingCreateKeyfile() },
                        onOnboardingSkipKeyfile = { handleOnboardingSkipKeyfile() },
                        onOnboardingBackToSetup = {
                            clearOnboardingSecrets()
                            uiState = uiState.copy(stage = VaultImportStage.SETUP, setupError = null)
                            applyCurrentWindowSecurity()
                        },
                        onOnboardingCopyRecoveryPhrase = { handleOnboardingCopyRecoveryPhrase() },
                        onOnboardingFinishRecovery = { handleOnboardingFinishRecovery(cachedRequests) },
                        onUnlockPassword = { pw, recoveryPhrase -> submitPasswordUnlock(pw, recoveryPhrase, cachedRequests) },
                        onPickUnlockKeyfile = {
                            setExternalPromptInFlight(true)
                            runCatching { pickKeyfileLauncher.launch(arrayOf("*/*")) }
                                .onFailure { setExternalPromptInFlight(false) }
                        },
                        onUnlockBiometric = { triggerBiometricUnlock(cachedRequests) },
                        onForgotPassword = {
                            if (!unlockingInFlight && !importingInFlight) {
                                showProtectedResetDialog = true
                                applyCurrentWindowSecurity()
                            }
                        },
                        onCooldownElapsed = { ensureUnlockedThenMove(cachedRequests) },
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
                                showSetupStep()
                            },
                            onRecovered = {
                                showProtectedResetDialog = false
                                dialogAuthOverlayInFlight = false
                                stopLockoutTicker()
                                syncRuntimeProtections()
                                startImport(cachedRequests)
                            },
                            onAuthOverlayStateChange = { inFlight ->
                                dialogAuthOverlayInFlight = inFlight
                                setExternalPromptInFlight(inFlight)
                            },
                            onStateChanged = {
                                lifecycleScope.launch {
                                    val latestEnv = withContext(Dispatchers.IO) {
                                        VaultRepository.loadEnvelopeOrNull(this@VaultImportActivity)
                                    }
                                    uiState = uiState.copy(
                                        hasPendingReset = (latestEnv?.pendingResetAtMs ?: 0L) > 0L,
                                        pendingResetRemainingMs = latestEnv?.let {
                                            VaultRepository.getRemainingResetCooldownMs(this@VaultImportActivity, it)
                                        } ?: 0L,
                                        hasPendingAutoWipe = latestEnv?.hasPendingAutoWipe() == true,
                                        pendingAutoWipeRemainingMs = latestEnv?.let {
                                            VaultRepository.getRemainingAutoWipeCooldownMs(this@VaultImportActivity, it)
                                        } ?: 0L,
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
        setContentView(composeView)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (unlockingInFlight || importingInFlight) return
                when (uiState.stage) {
                    VaultImportStage.SETUP_KEYFILE -> {
                        clearOnboardingSecrets()
                        uiState = uiState.copy(stage = VaultImportStage.SETUP, setupError = null)
                        applyCurrentWindowSecurity()
                    }
                    VaultImportStage.SETUP_RECOVERY -> {
                        val warn = com.google.android.material.dialog.MaterialAlertDialogBuilder(this@VaultImportActivity)
                            .setTitle(R.string.vault_onboarding_recovery_leave_title)
                            .setMessage(R.string.vault_onboarding_recovery_leave_msg)
                            .setPositiveButton(R.string.vault_onboarding_recovery_leave_continue) { _, _ ->
                                handleOnboardingFinishRecovery(cachedRequests)
                            }
                            .setNegativeButton(R.string.vault_onboarding_recovery_leave_stay, null)
                            .create()
                        warn.show()
                        VaultRuntimeGuard.hardenWindow(warn.window, protectScreenshots = true)
                    }
                    else -> completeAndLock(RESULT_CANCELED)
                }
            }
        })

        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))

        val requests = parseRequests(intent)
        cachedRequests = requests
        if (requests.isEmpty()) {
            completeAndLock(RESULT_CANCELED)
            return
        }
        showDisclosureStep(requests)
    }

    private fun isGlobalIncognitoEnabled(): Boolean =
        runCatching { PreferenceManager.getDefaultSharedPreferences(this).getBoolean("incognito", false) }
            .getOrDefault(false)

    private fun applyCurrentWindowSecurity() {
        val stage = uiState.stage
        val forceSecure = stage == VaultImportStage.SETUP ||
            stage == VaultImportStage.SETUP_KEYFILE ||
            stage == VaultImportStage.SETUP_RECOVERY ||
            stage == VaultImportStage.UNLOCK ||
            showProtectedResetDialog ||
            isGlobalIncognitoEnabled()
        VaultRuntimeGuard.applyWindowSecurity(
            this,
            protectScreenshots = forceSecure || VaultRepository.isScreenshotProtectionEnabled(this)
        )
        val allowAutofill = stage == VaultImportStage.UNLOCK &&
            !showProtectedResetDialog &&
            isPasswordManagerEnabled()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            rootComposeView?.importantForAutofill = if (allowAutofill) {
                android.view.View.IMPORTANT_FOR_AUTOFILL_AUTO
            } else {
                android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
        }
    }

    private var externalPromptLeaseToken: Long = 0L

    private fun setExternalPromptInFlight(inFlight: Boolean) {
        externalPromptInFlight = inFlight
        overlayTimeoutRunnable?.let { handler.removeCallbacks(it) }
        overlayTimeoutRunnable = null
        if (externalPromptLeaseToken != 0L) {
            VaultSessionManager.releaseExternalOverlayLease(externalPromptLeaseToken)
            externalPromptLeaseToken = 0L
        }
        if (inFlight) {
            externalPromptLeaseToken = VaultSessionManager.acquireExternalOverlayLease(EXTERNAL_OVERLAY_MAX_GRACE_MS)
            val r = Runnable {
                overlayTimeoutRunnable = null
                externalPromptInFlight = false
                if (externalPromptLeaseToken != 0L) {
                    VaultSessionManager.releaseExternalOverlayLease(externalPromptLeaseToken)
                    externalPromptLeaseToken = 0L
                }
                if (!hasWindowFocus() && !completedOrAborted) {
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

    private fun syncRuntimeProtections() {
        applyCurrentWindowSecurity()
        // VA-H23: Never arm theft/inactivity auto-lock while recording the one-time recovery phrase.
        if (VaultSessionManager.isUnlocked.value && !completedOrAborted && uiState.stage != VaultImportStage.SETUP_RECOVERY) {
            val s = runCatching { VaultRepository.loadSettings(this) }.getOrDefault(VaultSettings())
            theftDetector.start(s.theftLockSensitivity)
            inactivityWatchdog.arm(s.inactivityLockSeconds)
        } else {
            theftDetector.stop()
            inactivityWatchdog.disarm()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::theftDetector.isInitialized) {
            theftDetector.notifyOrientationChanged()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (VaultSessionManager.isUnlocked.value) {
            inactivityWatchdog.poke()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun isPasswordManagerEnabled(): Boolean =
        VaultRepository.loadEnvelopeOrNull(this)?.passwordManagerEnabled == true

    private fun shouldAllowPasswordManagerPause(): Boolean =
        !unlockingInFlight &&
            !importingInFlight &&
            !VaultSessionManager.isUnlocked.value &&
            uiState.stage == VaultImportStage.UNLOCK &&
            !showProtectedResetDialog &&
            isPasswordManagerEnabled()

    private fun parseRequests(i: Intent): List<VaultImporter.MoveSourceRequest> {
        val entries = VaultSessionManager.consumeImportHandoff(i.getStringExtra(EXTRA_IMPORT_HANDOFF_TOKEN))
            ?: return emptyList()
        return entries.mapNotNull { entry ->
            val uri = entry.contentUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
            if (entry.filePath.isNullOrBlank() && uri == null) return@mapNotNull null
            VaultImporter.MoveSourceRequest(
                title = entry.title.ifBlank { "Private Video" },
                filePath = entry.filePath,
                contentUri = uri,
                originalFileName = entry.fileName,
                mimeType = entry.mimeType,
                durationMs = entry.durationMs,
                sizeBytes = entry.sizeBytes,
                width = entry.width,
                height = entry.height,
                playbackMediaId = entry.playbackMediaId,
                historyId = entry.historyId?.takeIf { it > 0L },
            )
        }
    }

    private fun showDisclosureStep(requests: List<VaultImporter.MoveSourceRequest>) {
        val msg = if (requests.size == 1) {
            getString(R.string.vault_import_disclosure_msg, requests.first().title)
        } else {
            getString(R.string.vault_import_disclosure_multi_msg, requests.size)
        }
        uiState = uiState.copy(
            stage = VaultImportStage.DISCLOSURE,
            disclosureMessage = msg
        )
    }

    private fun ensureUnlockedThenMove(requests: List<VaultImporter.MoveSourceRequest>) {
        lifecycleScope.launch {
            val wiped = runCatching { VaultRepository.prepareEntry(this@VaultImportActivity) }.getOrElse {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@VaultImportActivity, R.string.vault_wipe_incomplete_warn, Toast.LENGTH_LONG).show()
                    finish()
                }
                return@launch
            }
            if (isFinishing || isDestroyed) return@launch
            if (wiped) Toast.makeText(this@VaultImportActivity, R.string.vault_auto_wiped, Toast.LENGTH_LONG).show()
            renderPrepared(requests)
        }
    }

    private fun renderPrepared(requests: List<VaultImporter.MoveSourceRequest>) {
        if (VaultSessionManager.isUnlocked.value) {
            startImport(requests)
            return
        }
        if (!VaultRepository.isInitialized(this)) {
            showSetupStep()
        } else {
            showUnlockStep(requests)
        }
    }

    private fun showSetupStep() {
        uiState = uiState.copy(
            stage = VaultImportStage.SETUP,
            setupError = null
        )
        applyCurrentWindowSecurity()
    }

    private fun clearOnboardingSecrets() {
        pendingOnboardingPasswordChars?.fill('\u0000')
        pendingOnboardingPasswordChars = null
        pendingOnboardingKeyfile?.wipe()
        pendingOnboardingKeyfile = null
        pendingOnboardingAutoWipeThreshold = VaultSettings.DEFAULT_AUTO_WIPE_THRESHOLD
    }

    private fun submitSetup(pwChars: CharArray, confChars: CharArray, autoWipeThreshold: Int) {
        if (!com.deniscerri.ytdl.vault.VaultPasswordPolicy.accepts(pwChars)) {
            pwChars.fill('\u0000')
            confChars.fill('\u0000')
            uiState = uiState.copy(setupError = getString(R.string.vault_password_requirements))
            return
        }
        if (!pwChars.contentEquals(confChars)) {
            pwChars.fill('\u0000')
            confChars.fill('\u0000')
            uiState = uiState.copy(setupError = getString(R.string.vault_password_mismatch))
            return
        }
        confChars.fill('\u0000')
        clearOnboardingSecrets()
        pendingOnboardingPasswordChars = pwChars
        pendingOnboardingKeyfile = VaultKeyfile.generate()
        pendingOnboardingAutoWipeThreshold = autoWipeThreshold.coerceAtLeast(0)
        uiState = uiState.copy(
            stage = VaultImportStage.SETUP_KEYFILE,
            setupError = null,
            onboardingRecoveryWords = emptyList(),
            onboardingKeyfileEnabled = false,
        )
        applyCurrentWindowSecurity()
    }

    private fun handleOnboardingCreateKeyfile() {
        if (pendingOnboardingPasswordChars == null || pendingOnboardingKeyfile == null) {
            clearOnboardingSecrets()
            showSetupStep()
            return
        }
        uiState = uiState.copy(setupError = null)
        setExternalPromptInFlight(true)
        runCatching {
            saveOnboardingKeyfileLauncher.launch("vault_keyfile.ytdlkey")
        }.onFailure { err ->
            setExternalPromptInFlight(false)
            uiState = uiState.copy(setupError = err.message ?: "Error")
        }
    }

    private fun handleOnboardingSkipKeyfile() {
        unlockingInFlight = true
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
            unlockingInFlight = false
            clearOnboardingSecrets()
            showSetupStep()
            return
        }
        val outcome = runCatching {
            VaultRepository.createVault(
                context = this@VaultImportActivity,
                passwordChars = pw.copyOf(),
                keyfileBytes = if (withKeyfile) generated.keyfileBytes.copyOf() else null,
                recoverySecretBytes = generated.recoverySecretBytes.copyOf(),
                autoWipeThreshold = autoWipe,
            )
        }
        unlockingInFlight = false
        outcome.onSuccess {
            pendingOnboardingPasswordChars?.fill('\u0000')
            pendingOnboardingPasswordChars = null
            uiState = uiState.copy(
                stage = VaultImportStage.SETUP_RECOVERY,
                setupError = null,
                onboardingRecoveryWords = generated.recoveryWords,
                onboardingKeyfileEnabled = withKeyfile,
            )
            syncRuntimeProtections()
            if (withKeyfile) {
                Toast.makeText(this@VaultImportActivity, R.string.vault_keyfile_enabled_toast, Toast.LENGTH_SHORT).show()
            }
        }.onFailure { err ->
            uiState = uiState.copy(
                stage = VaultImportStage.SETUP_KEYFILE,
                setupError = err.message ?: "Error",
            )
        }
    }

    private var sensitiveClipboardPending = false

    private fun scrubSensitiveClipboardIfPending() {
        if (sensitiveClipboardPending) {
            sensitiveClipboardPending = false
            VaultRuntimeGuard.scrubClipboard(applicationContext)
        }
    }

    private fun handleOnboardingCopyRecoveryPhrase() {
        val phrase = pendingOnboardingKeyfile?.recoveryPhrase
            ?: uiState.onboardingRecoveryWords.takeIf { it.isNotEmpty() }?.joinToString(" ")
            ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = ClipData.newPlainText("Vault Recovery Phrase", phrase)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm?.setPrimaryClip(clip)
        sensitiveClipboardPending = true
        val appCtx = applicationContext
        Handler(Looper.getMainLooper()).postDelayed(
            {
                sensitiveClipboardPending = false
                VaultRuntimeGuard.scrubClipboard(appCtx)
            },
            CLIPBOARD_AUTO_SCRUB_DELAY_MS
        )
        Toast.makeText(this, R.string.vault_onboarding_recovery_copied, Toast.LENGTH_SHORT).show()
    }

    private fun handleOnboardingFinishRecovery(requests: List<VaultImporter.MoveSourceRequest>) {
        clearOnboardingSecrets()
        uiState = uiState.copy(
            onboardingRecoveryWords = emptyList(),
            onboardingKeyfileEnabled = false,
        )
        startImport(requests)
    }

    private fun showUnlockStep(requests: List<VaultImporter.MoveSourceRequest>) {
        var env = when (val loadState = VaultRepository.loadEnvelopeState(this)) {
            is com.deniscerri.ytdl.vault.VaultEnvelopeLoadState.Loaded -> loadState.envelope
            is com.deniscerri.ytdl.vault.VaultEnvelopeLoadState.Missing -> {
                showSetupStep()
                return
            }
            is com.deniscerri.ytdl.vault.VaultEnvelopeLoadState.Corrupted -> {
                uiState = uiState.copy(
                    stage = VaultImportStage.UNLOCK,
                    unlockError = getString(R.string.vault_envelope_corrupted_error),
                    canBiometricUnlock = false,
                )
                applyCurrentWindowSecurity()
                return
            }
        }

        var invalidatedNow = env.biometricInvalidated
        if (env.biometricEnabled && !env.keyfileEnabled) {
            val bioIvCheck = env.biometricWrappedDekIvB64
            val bioCtCheck = env.biometricWrappedDekCtB64
            val keyValid = !bioIvCheck.isNullOrBlank() &&
                !bioCtCheck.isNullOrBlank() &&
                VaultBiometrics.checkEnrolledKeyStillValid(this, bioIvCheck)
            if (!keyValid) {
                VaultRepository.clearBiometricEnrollment(this, dueToChange = true)
                env = VaultRepository.loadEnvelopeOrNull(this) ?: env
                invalidatedNow = true
            }
        }

        val bioIv = env.biometricWrappedDekIvB64
        val bioCt = env.biometricWrappedDekCtB64
        // V-08: Never offer biometric unlock while 2FA Keyfile is enabled.
        val canBio = !invalidatedNow &&
            !env.keyfileEnabled &&
            env.biometricEnabled &&
            !bioIv.isNullOrBlank() &&
            !bioCt.isNullOrBlank() &&
            VaultBiometrics.isSupported(this)

        val remLockoutMs = VaultRepository.getRemainingLockoutMs(this, env)
        if (remLockoutMs > 0L) {
            startLockoutTicker(remLockoutMs)
        }

        val remResetMs = VaultRepository.getRemainingResetCooldownMs(this, env)
        val remAutoWipeMs = VaultRepository.getRemainingAutoWipeCooldownMs(this, env)
        uiState = uiState.copy(
            stage = VaultImportStage.UNLOCK,
            unlockError = if (invalidatedNow && !env.keyfileEnabled) getString(R.string.vault_biometric_invalidated) else null,
            canBiometricUnlock = canBio,
            hasPendingReset = env.pendingResetAtMs > 0L,
            pendingResetRemainingMs = remResetMs,
            hasPendingAutoWipe = env.hasPendingAutoWipe(),
            pendingAutoWipeRemainingMs = remAutoWipeMs,
            keyfileRequired = env.keyfileEnabled,
            allowPasswordManagerAutofill = env.passwordManagerEnabled,
            isBusy = false,
            busyLabel = "",
        )
        applyCurrentWindowSecurity()

        if (canBio && !invalidatedNow && remLockoutMs <= 0L) {
            triggerBiometricUnlock(requests)
        }
    }

    private fun submitPasswordUnlock(
        chars: CharArray,
        recoveryPhraseChars: CharArray?,
        requests: List<VaultImporter.MoveSourceRequest>,
    ) {
        if (unlockingInFlight) {
            chars.fill('\u0000')
            recoveryPhraseChars?.fill('\u0000')
            return
        }
        if (chars.isEmpty()) {
            recoveryPhraseChars?.fill('\u0000')
            return
        }
        val env = VaultRepository.loadEnvelopeOrNull(this)
        val kfBytes: ByteArray? = if (env?.keyfileEnabled == true) {
            when {
                recoveryPhraseChars != null && recoveryPhraseChars.any { !it.isWhitespace() } -> {
                    val rec = try {
                        VaultKeyfile.recoverFromPhraseChars(recoveryPhraseChars)
                    } finally {
                        recoveryPhraseChars.fill('\u0000')
                    }
                    if (rec == null) {
                        chars.fill('\u0000')
                        uiState = uiState.copy(unlockError = getString(R.string.vault_recovery_phrase_invalid))
                        return
                    }
                    rec
                }
                selectedKeyfileBytes != null -> {
                    recoveryPhraseChars?.fill('\u0000')
                    selectedKeyfileBytes!!.copyOf()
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
        uiState = uiState.copy(
            unlockError = null,
            isBusy = true,
            busyLabel = getString(R.string.vault_unlocking_progress),
        )
        unlockingInFlight = true
        lifecycleScope.launch {
            val outcome = runCatching {
                VaultRepository.unlockWithPassword(this@VaultImportActivity, chars, keyfileBytes = kfBytes)
            }
            outcome.onSuccess { res ->
                when (res) {
                    is VaultEnvelopeEngine.UnlockOutcome.Success -> {
                        selectedKeyfileBytes?.fill(0)
                        selectedKeyfileBytes = null
                        if (!isPasswordManagerEnabled()) {
                            VaultRuntimeGuard.scrubClipboard(this@VaultImportActivity)
                        }
                        unlockingInFlight = false
                        uiState = uiState.copy(isBusy = false, busyLabel = "")
                        stopLockoutTicker()
                        syncRuntimeProtections()
                        startImport(requests)
                    }
                    is VaultEnvelopeEngine.UnlockOutcome.LockedOut -> {
                        unlockingInFlight = false
                        uiState = uiState.copy(isBusy = false, busyLabel = "")
                        startLockoutTicker(res.remainingMs)
                    }
                    is VaultEnvelopeEngine.UnlockOutcome.WrongPassword -> {
                        unlockingInFlight = false
                        uiState = uiState.copy(isBusy = false, busyLabel = "")
                        if (res.autoWiped) {
                            Toast.makeText(
                                this@VaultImportActivity,
                                R.string.vault_auto_wiped,
                                Toast.LENGTH_LONG
                            ).show()
                            completeAndLock(RESULT_CANCELED)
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
                unlockingInFlight = false
                val errMsg = if (err is VaultEnvelopeEngine.KdfUnavailableException) {
                    getString(R.string.vault_kdf_unavailable)
                } else {
                    err.message ?: getString(R.string.vault_wrong_password)
                }
                uiState = uiState.copy(isBusy = false, busyLabel = "", unlockError = errMsg)
            }
        }
    }

    private fun triggerBiometricUnlock(requests: List<VaultImporter.MoveSourceRequest>) {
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
        val bioIv = env.biometricWrappedDekIvB64 ?: return
        val bioCt = env.biometricWrappedDekCtB64 ?: return
        if (unlockingInFlight) return
        cancelActiveBiometrics()
        setExternalPromptInFlight(true)
        activeBiometricCancellation = VaultBiometrics.unlockWithBiometrics(
            context = this,
            title = getString(R.string.vault_biometric_title),
            subtitle = getString(R.string.vault_biometric_subtitle),
            cancelText = getString(R.string.cancel),
            ivB64 = bioIv,
            ctB64 = bioCt,
            onSuccess = { dek ->
                activeBiometricCancellation = null
                setExternalPromptInFlight(false)
                unlockingInFlight = true
                uiState = uiState.copy(
                    isBusy = true,
                    busyLabel = getString(R.string.vault_unlocking_progress),
                )
                lifecycleScope.launch {
                    val ok = VaultRepository.finishBiometricUnlock(this@VaultImportActivity, dek, authGeneration)
                    unlockingInFlight = false
                    uiState = uiState.copy(isBusy = false, busyLabel = "")
                    if (ok) {
                        if (!isPasswordManagerEnabled()) {
                            VaultRuntimeGuard.scrubClipboard(this@VaultImportActivity)
                        }
                        stopLockoutTicker()
                        syncRuntimeProtections()
                        startImport(requests)
                    } else {
                        showUnlockStep(requests)
                    }
                }
            },
            onInvalidated = {
                activeBiometricCancellation = null
                setExternalPromptInFlight(false)
                unlockingInFlight = false
                VaultRepository.clearBiometricEnrollment(this, dueToChange = true)
                uiState = uiState.copy(
                    canBiometricUnlock = false,
                    unlockError = getString(R.string.vault_biometric_invalidated)
                )
            },
            onError = {
                activeBiometricCancellation = null
                setExternalPromptInFlight(false)
                unlockingInFlight = false
            }
        )
    }

    private fun startLockoutTicker(remainingMs: Long) {
        stopLockoutTicker()
        // V-11: Count down using monotonic elapsedRealtime so manual OS clock changes cannot bypass it.
        val deadlineElapsed = SystemClock.elapsedRealtime() + remainingMs.coerceAtLeast(0L)
        lockoutJob = lifecycleScope.launch {
            while (isActive) {
                val remMs = deadlineElapsed - SystemClock.elapsedRealtime()
                if (remMs <= 0L) {
                    uiState = uiState.copy(lockoutRemainingSeconds = null, unlockError = null)
                    break
                }
                val secs = ((remMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                uiState = uiState.copy(
                    lockoutRemainingSeconds = secs,
                    unlockError = getString(R.string.vault_locked_out, secs)
                )
                delay(500L)
            }
        }
    }

    private fun stopLockoutTicker() {
        lockoutJob?.cancel()
        lockoutJob = null
    }

    private fun startImport(requests: List<VaultImporter.MoveSourceRequest>) {
        importingInFlight = true
        batchTotalCount = requests.size
        movedAndDeletedCount = 0
        needsManualDeleteCount = 0
        failedCount = 0
        lastFailureMessage = null
        pendingOsDeletes.clear()
        activeOsDelete = null

        val baseLabel = getString(R.string.vault_moving_progress)
        showBusy(if (batchTotalCount > 1) "$baseLabel (1/$batchTotalCount)" else baseLabel)
        syncRuntimeProtections()

        lifecycleScope.launch {
            for ((index, req) in requests.withIndex()) {
                if (completedOrAborted) break
                val prefix = if (batchTotalCount > 1) "${index + 1}/$batchTotalCount · " else ""
                uiState = uiState.copy(progressMessage = "$baseLabel (${prefix}0%)")
                val result = runCatching {
                    VaultImporter.moveVideoToVault(
                        context = this@VaultImportActivity,
                        request = req,
                        onProgress = { written, total ->
                            // MED-07: Keep inactivity watchdog alive during active multi-GB encryption.
                            if (::inactivityWatchdog.isInitialized) inactivityWatchdog.poke()
                            if (total > 0L) {
                                val pct = ((written * 100L) / total).toInt().coerceIn(0, 100)
                                uiState = uiState.copy(progressMessage = "$baseLabel ($prefix$pct%)")
                            }
                        }
                    )
                }
                result.onSuccess { outcome ->
                    when (outcome) {
                        is VaultImporter.MoveOutcome.MovedAndDeleted -> {
                            movedAndDeletedCount++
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
                            needsManualDeleteCount++
                        }
                    }
                }.onFailure { err ->
                    failedCount++
                    lastFailureMessage = err.message ?: "Error"
                }
            }

            if (!completedOrAborted && !launchNextPendingOsDelete()) {
                finishBatchOutcome()
            }
        }
    }

    private fun launchNextPendingOsDelete(): Boolean {
        val next = pendingOsDeletes.removeFirstOrNull() ?: return false
        activeOsDelete = next
        setExternalPromptInFlight(true)
        osDeleteLauncher.launch(IntentSenderRequest.Builder(next.intentSender).build())
        return true
    }

    private fun finishBatchOutcome() {
        val totalImported = movedAndDeletedCount + needsManualDeleteCount
        if (batchTotalCount <= 1) {
            when {
                movedAndDeletedCount == 1 -> Toast.makeText(
                    this,
                    R.string.vault_import_success_generic,
                    Toast.LENGTH_SHORT
                ).show()
                needsManualDeleteCount == 1 -> Toast.makeText(
                    this,
                    R.string.vault_import_needs_delete_generic,
                    Toast.LENGTH_LONG
                ).show()
                else -> Toast.makeText(
                    this,
                    getString(R.string.vault_import_failed, lastFailureMessage ?: "Error"),
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            val msg = when {
                totalImported == 0 ->
                    getString(R.string.vault_import_failed, lastFailureMessage ?: "Error")
                failedCount > 0 ->
                    getString(R.string.vault_import_batch_partial, totalImported, failedCount)
                needsManualDeleteCount > 0 ->
                    getString(R.string.vault_import_batch_needs_delete, totalImported, needsManualDeleteCount)
                else ->
                    getString(R.string.vault_import_batch_success, totalImported)
            }
            Toast.makeText(
                this,
                msg,
                if (failedCount > 0 || needsManualDeleteCount > 0 || totalImported == 0) {
                    Toast.LENGTH_LONG
                } else {
                    Toast.LENGTH_SHORT
                }
            ).show()
        }
        completeAndLock(if (totalImported > 0) RESULT_OK else RESULT_CANCELED)
    }

    private fun showBusy(label: String) {
        uiState = uiState.copy(
            stage = VaultImportStage.PROGRESS,
            progressMessage = label
        )
    }

    private fun completeAndLock(resultCode: Int) {
        if (completedOrAborted) return
        completedOrAborted = true
        importingInFlight = false
        cancelActiveBiometrics()
        setExternalPromptInFlight(false)
        if (::theftDetector.isInitialized) theftDetector.stop()
        if (::inactivityWatchdog.isInitialized) inactivityWatchdog.disarm()
        stopLockoutTicker()
        selectedKeyfileBytes?.fill(0)
        selectedKeyfileBytes = null
        clearOnboardingSecrets()
        VaultSessionManager.lockAndZeroize()
        setResult(resultCode)
        finishAndRemoveTask()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun panicLockAndFinish() {
        if (completedOrAborted) return
        completedOrAborted = true
        importingInFlight = false
        cancelActiveBiometrics()
        setExternalPromptInFlight(false)
        if (::theftDetector.isInitialized) theftDetector.stop()
        if (::inactivityWatchdog.isInitialized) inactivityWatchdog.disarm()
        scrubSensitiveClipboardIfPending()
        stopLockoutTicker()
        selectedKeyfileBytes?.fill(0)
        selectedKeyfileBytes = null
        clearOnboardingSecrets()
        showProtectedResetDialog = false
        uiState = uiState.copy(isBlackout = true, onboardingRecoveryWords = emptyList())
        VaultSessionManager.lockAndZeroize()
        setResult(RESULT_CANCELED)
        finishAndRemoveTask()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (isInMultiWindowMode) {
            panicLockAndFinish()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!externalPromptInFlight && !shouldAllowPasswordManagerPause()) {
            panicLockAndFinish()
        }
    }

    override fun onPause() {
        if (uiState.hasPendingAutoWipe || uiState.hasPendingReset) {
            lifecycleScope.launch(Dispatchers.IO) { runCatching { VaultRepository.checkpointWipes(applicationContext) } }
        }
        if (::theftDetector.isInitialized) theftDetector.stop()
        if (::inactivityWatchdog.isInitialized) inactivityWatchdog.disarm()
        val allowPmPause = shouldAllowPasswordManagerPause()
        if (!externalPromptInFlight) {
            cancelActiveBiometrics()
        }
        if (!allowPmPause) {
            uiState = uiState.copy(isBlackout = true)
        }
        super.onPause()
        if (!externalPromptInFlight && !allowPmPause && !completedOrAborted) {
            panicLockAndFinish()
        }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode) {
            panicLockAndFinish()
            return
        }
        if (activeBiometricCancellation == null && !dialogAuthOverlayInFlight) {
            setExternalPromptInFlight(false)
        }
        if (!completedOrAborted) {
            uiState = uiState.copy(isBlackout = false)
            syncRuntimeProtections()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // VA-M20: Only veil on transient focus loss when unlocked (avoid wiping typed passwords on volume/IME popups).
        if (!completedOrAborted &&
            !externalPromptInFlight &&
            !showProtectedResetDialog &&
            VaultSessionManager.isUnlocked.value
        ) {
            uiState = uiState.copy(isBlackout = !hasFocus)
        }
    }

    override fun onDestroy() {
        rootComposeView = null
        cancelActiveBiometrics()
        setExternalPromptInFlight(false)
        if (::theftDetector.isInitialized) theftDetector.stop()
        if (::inactivityWatchdog.isInitialized) inactivityWatchdog.disarm()
        stopLockoutTicker()
        selectedKeyfileBytes?.fill(0)
        selectedKeyfileBytes = null
        clearOnboardingSecrets()
        runCatching { unregisterReceiver(screenOffReceiver) }
        if (!completedOrAborted) {
            VaultSessionManager.lockAndZeroize()
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_IMPORT_HANDOFF_TOKEN = "extra_import_handoff_token"
        private const val EXTERNAL_OVERLAY_MAX_GRACE_MS = 90_000L
        private const val CLIPBOARD_AUTO_SCRUB_DELAY_MS = 60_000L

        fun createIntent(
            context: Context,
            title: String,
            filePath: String? = null,
            contentUri: Uri? = null,
            originalFileName: String? = null,
            mimeType: String? = null,
            durationMs: Long = 0L,
            sizeBytes: Long = 0L,
            width: Int = 0,
            height: Int = 0,
            playbackMediaId: String? = null,
            historyId: Long? = null
        ): Intent {
            val token = VaultSessionManager.stageImportHandoff(
                listOf(
                    VaultSessionManager.ImportHandoffEntry(
                        title = title,
                        filePath = filePath,
                        contentUri = contentUri?.toString(),
                        fileName = originalFileName,
                        historyId = historyId,
                        playbackMediaId = playbackMediaId,
                        mimeType = mimeType,
                        durationMs = durationMs,
                        sizeBytes = sizeBytes,
                        width = width,
                        height = height,
                    )
                )
            )
            return Intent(context, VaultImportActivity::class.java).apply {
                putExtra(EXTRA_IMPORT_HANDOFF_TOKEN, token)
            }
        }

        fun createBatchIntent(
            context: Context,
            requests: List<VaultImporter.MoveSourceRequest>
        ): Intent {
            val entries = requests.map { req ->
                VaultSessionManager.ImportHandoffEntry(
                    title = req.title,
                    filePath = req.filePath,
                    contentUri = req.contentUri?.toString(),
                    fileName = req.originalFileName,
                    historyId = req.historyId,
                    playbackMediaId = req.playbackMediaId,
                    mimeType = req.mimeType,
                    durationMs = req.durationMs,
                    sizeBytes = req.sizeBytes,
                    width = req.width,
                    height = req.height,
                )
            }
            val token = VaultSessionManager.stageImportHandoff(entries)
            return Intent(context, VaultImportActivity::class.java).apply {
                putExtra(EXTRA_IMPORT_HANDOFF_TOKEN, token)
            }
        }
    }
}
