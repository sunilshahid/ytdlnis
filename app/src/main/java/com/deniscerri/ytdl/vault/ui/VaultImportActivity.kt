package com.deniscerri.ytdl.vault.ui

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.OpenableColumns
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
        val title: String,
        val cleanupToken: VaultImporter.PendingTraceCleanup,
        val intentSender: android.content.IntentSender
    )

    private var uiState by mutableStateOf(VaultImportUiState())
    private var showProtectedResetDialog by mutableStateOf(false)

    private var batchTotalCount = 0
    private var movedAndDeletedCount = 0
    private var needsManualDeleteCount = 0
    private var failedCount = 0
    private var lastTitle: String = ""
    private var lastFailureMessage: String? = null
    private val pendingOsDeletes = ArrayDeque<PendingOsDelete>()
    private var activeOsDelete: PendingOsDelete? = null

    private var externalPromptInFlight = false
    private var unlockingInFlight = false
    private var importingInFlight = false
    private var completedOrAborted = false
    private var lockoutJob: Job? = null
    private var cachedRequests: List<VaultImporter.MoveSourceRequest> = emptyList()
    private var selectedKeyfileBytes: ByteArray? = null
    private var pendingOnboardingPasswordChars: CharArray? = null
    private var pendingOnboardingKeyfile: VaultKeyfile.GeneratedKeyfile? = null

    private val saveOnboardingKeyfileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        externalPromptInFlight = false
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
        externalPromptInFlight = false
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
                    if (raw.isEmpty()) return@runCatching null
                    val norm = try {
                        VaultKeyfile.normalizeKeyfileBytes(raw)
                    } finally {
                        raw.fill(0)
                    }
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
        externalPromptInFlight = false
        val current = activeOsDelete
        activeOsDelete = null
        lifecycleScope.launch {
            if (current != null) {
                if (result.resultCode == RESULT_OK) {
                    VaultImporter.cleanupTraces(this@VaultImportActivity, current.cleanupToken)
                    movedAndDeletedCount++
                } else {
                    needsManualDeleteCount++
                }
            }
            if (!launchNextPendingOsDelete()) {
                finishBatchOutcome()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        VaultRuntimeGuard.applyWindowSecurity(this, VaultRepository.isScreenshotProtectionEnabled(this))
        super.onCreate(savedInstanceState)

        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)

        val composeView = ComposeView(this).apply {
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
                        onCreateVault = { pw, conf -> submitSetup(pw, conf) },
                        onOnboardingCreateKeyfile = { handleOnboardingCreateKeyfile() },
                        onOnboardingSkipKeyfile = { handleOnboardingSkipKeyfile() },
                        onOnboardingBackToSetup = {
                            clearOnboardingSecrets()
                            uiState = uiState.copy(stage = VaultImportStage.SETUP, setupError = null)
                        },
                        onOnboardingCopyRecoveryPhrase = { handleOnboardingCopyRecoveryPhrase() },
                        onOnboardingFinishRecovery = { handleOnboardingFinishRecovery(cachedRequests) },
                        onUnlockPassword = { pw, recoveryPhrase -> submitPasswordUnlock(pw, recoveryPhrase, cachedRequests) },
                        onPickUnlockKeyfile = {
                            externalPromptInFlight = true
                            runCatching { pickKeyfileLauncher.launch(arrayOf("*/*")) }
                                .onFailure { externalPromptInFlight = false }
                        },
                        onUnlockBiometric = { triggerBiometricUnlock(cachedRequests) },
                        onForgotPassword = { showProtectedResetDialog = true },
                    )

                    if (showProtectedResetDialog) {
                        VaultProtectedResetDialog(
                            onDismiss = { showProtectedResetDialog = false },
                            onResetComplete = {
                                showProtectedResetDialog = false
                                showSetupStep()
                            },
                            onRecovered = {
                                showProtectedResetDialog = false
                                stopLockoutTicker()
                                startImport(cachedRequests)
                            },
                            onAuthOverlayStateChange = { inFlight ->
                                externalPromptInFlight = inFlight
                            },
                            onStateChanged = {
                                val latestEnv = VaultRepository.loadEnvelopeOrNull(this@VaultImportActivity)
                                uiState = uiState.copy(
                                    hasPendingReset = (latestEnv?.pendingResetAtMs ?: 0L) > 0L,
                                    pendingResetRemainingMs = latestEnv?.let {
                                        VaultRepository.getRemainingResetCooldownMs(this@VaultImportActivity, it)
                                    } ?: 0L,
                                )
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
                    }
                    VaultImportStage.SETUP_RECOVERY -> handleOnboardingFinishRecovery(cachedRequests)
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

    private fun isPasswordManagerEnabled(): Boolean =
        VaultRepository.loadEnvelopeOrNull(this)?.passwordManagerEnabled == true

    private fun shouldAllowPasswordManagerPause(): Boolean =
        !unlockingInFlight && !importingInFlight && !VaultSessionManager.isUnlocked.value && isPasswordManagerEnabled()

    private fun parseRequests(i: Intent): List<VaultImporter.MoveSourceRequest> {
        @Suppress("DEPRECATION")
        val bundleList = i.getParcelableArrayListExtra<Bundle>(EXTRA_BATCH_REQUESTS)
        if (!bundleList.isNullOrEmpty()) {
            val parsed = bundleList.mapNotNull(::requestFromBundle)
            if (parsed.isNotEmpty()) return parsed
        }
        return listOfNotNull(requestFromBundle(i.extras))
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
    }

    private fun clearOnboardingSecrets() {
        pendingOnboardingPasswordChars?.fill('\u0000')
        pendingOnboardingPasswordChars = null
        pendingOnboardingKeyfile?.wipe()
        pendingOnboardingKeyfile = null
    }

    private fun submitSetup(pwChars: CharArray, confChars: CharArray) {
        if (pwChars.size < 4) {
            pwChars.fill('\u0000')
            confChars.fill('\u0000')
            uiState = uiState.copy(setupError = getString(R.string.vault_password_too_short))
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
        uiState = uiState.copy(
            stage = VaultImportStage.SETUP_KEYFILE,
            setupError = null,
            onboardingRecoveryWords = emptyList(),
            onboardingKeyfileEnabled = false,
        )
    }

    private fun handleOnboardingCreateKeyfile() {
        if (pendingOnboardingPasswordChars == null || pendingOnboardingKeyfile == null) {
            clearOnboardingSecrets()
            showSetupStep()
            return
        }
        uiState = uiState.copy(setupError = null)
        externalPromptInFlight = true
        runCatching {
            saveOnboardingKeyfileLauncher.launch("vault_keyfile.ytdlkey")
        }.onFailure { err ->
            externalPromptInFlight = false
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
        var env = VaultRepository.loadEnvelopeOrNull(this) ?: run {
            showSetupStep()
            return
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
        uiState = uiState.copy(
            stage = VaultImportStage.UNLOCK,
            unlockError = if (invalidatedNow && !env.keyfileEnabled) getString(R.string.vault_biometric_invalidated) else null,
            canBiometricUnlock = canBio,
            hasPendingReset = env.pendingResetAtMs > 0L,
            pendingResetRemainingMs = remResetMs,
            keyfileRequired = env.keyfileEnabled
        )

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
                    chars.fill('\u0000')
                    recoveryPhraseChars?.fill('\u0000')
                    uiState = uiState.copy(unlockError = getString(R.string.vault_keyfile_needed_error))
                    return
                }
            }
        } else {
            recoveryPhraseChars?.fill('\u0000')
            null
        }
        uiState = uiState.copy(unlockError = null)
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
                        stopLockoutTicker()
                        startImport(requests)
                    }
                    is VaultEnvelopeEngine.UnlockOutcome.LockedOut -> {
                        unlockingInFlight = false
                        startLockoutTicker(res.remainingMs)
                    }
                    is VaultEnvelopeEngine.UnlockOutcome.WrongPassword -> {
                        unlockingInFlight = false
                        if (res.autoWiped) {
                            Toast.makeText(
                                this@VaultImportActivity,
                                R.string.vault_auto_wiped,
                                Toast.LENGTH_LONG
                            ).show()
                            completeAndLock(RESULT_CANCELED)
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
                uiState = uiState.copy(unlockError = err.message ?: getString(R.string.vault_wrong_password))
            }
        }
    }

    private fun triggerBiometricUnlock(requests: List<VaultImporter.MoveSourceRequest>) {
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
        externalPromptInFlight = true
        VaultBiometrics.unlockWithBiometrics(
            context = this,
            title = getString(R.string.vault_biometric_title),
            subtitle = getString(R.string.vault_biometric_subtitle),
            cancelText = getString(R.string.cancel),
            ivB64 = bioIv,
            ctB64 = bioCt,
            onSuccess = { dek ->
                externalPromptInFlight = false
                unlockingInFlight = true
                lifecycleScope.launch {
                    val ok = VaultRepository.finishBiometricUnlock(this@VaultImportActivity, dek)
                    unlockingInFlight = false
                    if (ok) {
                        stopLockoutTicker()
                        startImport(requests)
                    } else {
                        showUnlockStep(requests)
                    }
                }
            },
            onInvalidated = {
                externalPromptInFlight = false
                unlockingInFlight = false
                VaultRepository.clearBiometricEnrollment(this, dueToChange = true)
                uiState = uiState.copy(
                    canBiometricUnlock = false,
                    unlockError = getString(R.string.vault_biometric_invalidated)
                )
            },
            onError = {
                externalPromptInFlight = false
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
        lastTitle = requests.firstOrNull()?.title.orEmpty()
        lastFailureMessage = null
        pendingOsDeletes.clear()
        activeOsDelete = null

        val baseLabel = getString(R.string.vault_moving_progress)
        showBusy(if (batchTotalCount > 1) "$baseLabel (1/$batchTotalCount)" else baseLabel)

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
                            lastTitle = outcome.title
                        }
                        is VaultImporter.MoveOutcome.RequiresOsDeletePermission -> {
                            lastTitle = outcome.title
                            pendingOsDeletes.addLast(
                                PendingOsDelete(
                                    title = outcome.title,
                                    cleanupToken = outcome.cleanupToken,
                                    intentSender = outcome.intentSender
                                )
                            )
                        }
                        is VaultImporter.MoveOutcome.ImportedNeedsManualDelete -> {
                            needsManualDeleteCount++
                            lastTitle = outcome.title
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
        externalPromptInFlight = true
        osDeleteLauncher.launch(IntentSenderRequest.Builder(next.intentSender).build())
        return true
    }

    private fun finishBatchOutcome() {
        val totalImported = movedAndDeletedCount + needsManualDeleteCount
        if (batchTotalCount <= 1) {
            when {
                movedAndDeletedCount == 1 -> Toast.makeText(
                    this,
                    getString(R.string.vault_import_success_deleted, lastTitle),
                    Toast.LENGTH_SHORT
                ).show()
                needsManualDeleteCount == 1 -> Toast.makeText(
                    this,
                    getString(R.string.vault_import_success_needs_delete, lastTitle),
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
        stopLockoutTicker()
        clearOnboardingSecrets()
        VaultSessionManager.lockAndZeroize()
        setResult(resultCode)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun panicLockAndFinish() {
        if (completedOrAborted) return
        completedOrAborted = true
        importingInFlight = false
        stopLockoutTicker()
        clearOnboardingSecrets()
        uiState = uiState.copy(isBlackout = true, onboardingRecoveryWords = emptyList())
        VaultSessionManager.lockAndZeroize()
        setResult(RESULT_CANCELED)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!externalPromptInFlight && !shouldAllowPasswordManagerPause()) {
            panicLockAndFinish()
        }
    }

    override fun onPause() {
        val allowPmPause = shouldAllowPasswordManagerPause()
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
        if (!completedOrAborted) {
            uiState = uiState.copy(isBlackout = false)
        }
    }

    override fun onDestroy() {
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
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_FILE_PATH = "extra_file_path"
        private const val EXTRA_CONTENT_URI = "extra_content_uri"
        private const val EXTRA_FILE_NAME = "extra_file_name"
        private const val EXTRA_MIME_TYPE = "extra_mime_type"
        private const val EXTRA_DURATION_MS = "extra_duration_ms"
        private const val EXTRA_SIZE_BYTES = "extra_size_bytes"
        private const val EXTRA_WIDTH = "extra_width"
        private const val EXTRA_HEIGHT = "extra_height"
        private const val EXTRA_PLAYBACK_MEDIA_ID = "extra_playback_media_id"
        private const val EXTRA_HISTORY_ID = "extra_history_id"
        private const val EXTRA_BATCH_REQUESTS = "extra_batch_requests"

        private fun requestToBundle(req: VaultImporter.MoveSourceRequest): Bundle = Bundle().apply {
            putString(EXTRA_TITLE, req.title)
            putString(EXTRA_FILE_PATH, req.filePath)
            putString(EXTRA_CONTENT_URI, req.contentUri?.toString())
            putString(EXTRA_FILE_NAME, req.originalFileName)
            putString(EXTRA_MIME_TYPE, req.mimeType)
            putLong(EXTRA_DURATION_MS, req.durationMs)
            putLong(EXTRA_SIZE_BYTES, req.sizeBytes)
            putInt(EXTRA_WIDTH, req.width)
            putInt(EXTRA_HEIGHT, req.height)
            putString(EXTRA_PLAYBACK_MEDIA_ID, req.playbackMediaId)
            req.historyId?.let { putLong(EXTRA_HISTORY_ID, it) }
        }

        private fun requestFromBundle(bundle: Bundle?): VaultImporter.MoveSourceRequest? {
            bundle ?: return null
            val filePath = bundle.getString(EXTRA_FILE_PATH)
            val uriString = bundle.getString(EXTRA_CONTENT_URI)
            val uri = uriString?.let { runCatching { Uri.parse(it) }.getOrNull() }
            if (filePath.isNullOrBlank() && uri == null) return null

            val rawTitle = bundle.getString(EXTRA_TITLE).orEmpty().ifBlank { "Private Video" }
            return VaultImporter.MoveSourceRequest(
                title = rawTitle,
                filePath = filePath,
                contentUri = uri,
                originalFileName = bundle.getString(EXTRA_FILE_NAME),
                mimeType = bundle.getString(EXTRA_MIME_TYPE),
                durationMs = bundle.getLong(EXTRA_DURATION_MS, 0L),
                sizeBytes = bundle.getLong(EXTRA_SIZE_BYTES, 0L),
                width = bundle.getInt(EXTRA_WIDTH, 0),
                height = bundle.getInt(EXTRA_HEIGHT, 0),
                playbackMediaId = bundle.getString(EXTRA_PLAYBACK_MEDIA_ID),
                historyId = bundle.getLong(EXTRA_HISTORY_ID, -1L).takeIf { it > 0L }
            )
        }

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
        ): Intent = Intent(context, VaultImportActivity::class.java).apply {
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_FILE_PATH, filePath)
            putExtra(EXTRA_CONTENT_URI, contentUri?.toString())
            putExtra(EXTRA_FILE_NAME, originalFileName)
            putExtra(EXTRA_MIME_TYPE, mimeType)
            putExtra(EXTRA_DURATION_MS, durationMs)
            putExtra(EXTRA_SIZE_BYTES, sizeBytes)
            putExtra(EXTRA_WIDTH, width)
            putExtra(EXTRA_HEIGHT, height)
            putExtra(EXTRA_PLAYBACK_MEDIA_ID, playbackMediaId)
            if (historyId != null) putExtra(EXTRA_HISTORY_ID, historyId)
        }

        fun createBatchIntent(
            context: Context,
            requests: List<VaultImporter.MoveSourceRequest>
        ): Intent = Intent(context, VaultImportActivity::class.java).apply {
            val bundles = ArrayList<Bundle>(requests.size)
            requests.forEach { bundles.add(requestToBundle(it)) }
            putParcelableArrayListExtra(EXTRA_BATCH_REQUESTS, bundles)
        }
    }
}
