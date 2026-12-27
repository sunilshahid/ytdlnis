package com.deniscerri.ytdl.cb.ui

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.res.Configuration
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbAuthMode
import com.deniscerri.ytdl.cb.CbCryptoEngine
import com.deniscerri.ytdl.cb.CbDockPosition
import com.deniscerri.ytdl.cb.CbFireBehavior
import com.deniscerri.ytdl.cb.CbKeyBridgeService
import com.deniscerri.ytdl.cb.CbProfileSlot
import com.deniscerri.ytdl.cb.CbPublicMeta
import com.deniscerri.ytdl.cb.CbSessionManager
import com.deniscerri.ytdl.cb.CbStorage
import com.deniscerri.ytdl.cb.CbVpnGuard
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.ui.compose.vault.VaultNoPersonalizedLearningProvider
import com.deniscerri.ytdl.vault.VaultRuntimeGuard
import com.deniscerri.ytdl.vault.VaultTheftDetector
import com.deniscerri.ytdl.vault.ui.VaultActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Isolated Confidential Browser host running strictly in `android:process=":cb"`.
 *
 * Lifecycle & security guarantees:
 * - Always sets `FLAG_SECURE`, Recents snapshot block, tapjacking filter, and Incognito IME.
 * - Claims linked Browser Data Keys (BDK) exclusively over the UID-verified non-exported
 *   [CbKeyBridgeService] RAM Binder (never via Intent extras).
 * - Immediately burns RAM and kills `:cb` when 🔥 Fire is triggered, when snatch/theft motion
 *   is detected, or when the linked Private Vault locks in the main process.
 */
class ConfidentialBrowserActivity : AppCompatActivity() {

    private enum class Stage {
        LOADING,
        SETUP,
        UNLOCK,
        VPN_GATE,
        BROWSER,
    }

    private var stage by mutableStateOf(Stage.LOADING)
    private var publicMeta by mutableStateOf(CbPublicMeta())
    private var vaultBridgeStatus by mutableStateOf(
        CbKeyBridgeService.VaultBridgeStatus(
            initialized = false,
            unlocked = false,
            stealthEnabled = false,
            ingestPublicKeyB64 = null,
        )
    )
    private var isBusy by mutableStateOf(false)
    private var errorText by mutableStateOf<String?>(null)
    private var lockoutRemainingMs by mutableLongStateOf(0L)
    private var showConfirmFireDialog by mutableStateOf(false)

    private lateinit var vpnGuard: CbVpnGuard
    private lateinit var theftDetector: VaultTheftDetector

    private var bridgeBinder: IBinder? = null
    private var bridgeBound = false
    private var pendingHandoffToken: String? = null
    private var lastCopiedBrowserText: String? = null
    private var backgroundLockAtElapsedMs: Long = 0L
    private val mainHandler = Handler(Looper.getMainLooper())

    private val remoteVaultLockCallback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == CbKeyBridgeService.CALLBACK_ON_VAULT_LOCKED) {
                data.enforceInterface(CbKeyBridgeService.CALLBACK_DESCRIPTOR)
                mainHandler.post {
                    if (publicMeta.authMode == CbAuthMode.LINKED_TO_VAULT && CbSessionManager.isUnlocked.value) {
                        clearBrowserClipboardIfNeeded()
                        CbSessionManager.lockAndZeroize(applicationContext, persistCurrentState = true)
                        finishAndRemoveTask()
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                }
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF && CbSessionManager.isUnlocked.value) {
                lockAndClose()
            }
        }
    }

    private val bridgeConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bridgeBinder = service
            if (service != null) {
                CbKeyBridgeService.clientRegisterLockCallback(service, remoteVaultLockCallback)
            }
            lifecycleScope.launch { resolveInitialStage(service) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bridgeBinder = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        VaultRuntimeGuard.applyWindowSecurity(this, protectScreenshots = true)
        VaultRuntimeGuard.hardenView(window.decorView, allowAutofill = false)

        pendingHandoffToken = intent?.getStringExtra(EXTRA_HANDOFF_TOKEN)
        intent?.removeExtra(EXTRA_HANDOFF_TOKEN)

        publicMeta = CbStorage.loadPublicMeta(applicationContext)
        vpnGuard = CbVpnGuard(applicationContext)
        theftDetector = VaultTheftDetector(
            context = applicationContext,
            onSnatchDetected = {
                mainHandler.post { executeFireBurn() }
            },
        )

        runCatching {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenOffReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(screenOffReceiver, filter)
            }
        }

        val bindIntent = Intent(this, CbKeyBridgeService::class.java)
        bridgeBound = bindService(bindIntent, bridgeConnection, Context.BIND_AUTO_CREATE)
        if (!bridgeBound) {
            lifecycleScope.launch { resolveInitialStage(null) }
        }

        setContent {
            YtdlnisTheme {
                VaultNoPersonalizedLearningProvider {
                    val vpnStatus by vpnGuard.status.collectAsState()
                    ConfidentialBrowserRoot(
                        stage = stage,
                        publicMeta = publicMeta,
                        vaultInitialized = vaultBridgeStatus.initialized,
                        vpnStatus = vpnStatus,
                        isBusy = isBusy,
                        errorText = errorText,
                        lockoutRemainingMs = lockoutRemainingMs,
                        showConfirmFireDialog = showConfirmFireDialog,
                        onDismissConfirmFire = { showConfirmFireDialog = false },
                        onConfirmFire = {
                            showConfirmFireDialog = false
                            executeFireBurn()
                        },
                        onCompleteSetup = { submission -> handleCompleteSetup(submission) },
                        onUnlockStandalone = { chars -> handleStandaloneUnlock(chars) },
                        onRecoverStandalone = { phrase, newPwd -> handleStandaloneRecovery(phrase, newPwd) },
                        onUnlockWithVault = { openVaultForLinkedUnlock() },
                        onResetBrowserData = { handleWipeAllBrowserData() },
                        onOpenVpnApp = { vpn ->
                            vpnGuard.createLaunchIntent(vpn.packageName)?.let { launchIntent ->
                                runCatching { startActivity(launchIntent) }
                            }
                        },
                        onRefreshVpn = { vpnGuard.refresh() },
                        onVpnGateContinue = { dontRemind ->
                            if (dontRemind) {
                                val nextMeta = publicMeta.copy(vpnReminderEnabled = false)
                                CbStorage.savePublicMeta(applicationContext, nextMeta)
                                publicMeta = nextMeta
                            }
                            enterBrowserWorkspace()
                        },
                        onFireTap = {
                            if (CbSessionManager.settings.fireBehavior == CbFireBehavior.CONFIRM_BEFORE_BURN) {
                                showConfirmFireDialog = true
                            } else {
                                executeFireBurn()
                            }
                        },
                        onLockAndExit = { lockAndClose() },
                        onExitBeforeUnlock = {
                            finishAndRemoveTask()
                        },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vpnGuard.start()
        if (CbSessionManager.isUnlocked.value && backgroundLockAtElapsedMs > 0L) {
            val timeoutSec = CbSessionManager.settings.autoLockSeconds
            if (timeoutSec > 0 && SystemClock.elapsedRealtime() - backgroundLockAtElapsedMs >= timeoutSec * 1000L) {
                lockAndClose()
                return
            }
            backgroundLockAtElapsedMs = 0L
        }
    }

    override fun onResume() {
        super.onResume()
        vpnGuard.refresh()
        if (stage == Stage.VPN_GATE && vpnGuard.status.value.isVpnActive) {
            enterBrowserWorkspace()
        }
        if (CbSessionManager.isUnlocked.value && stage == Stage.BROWSER) {
            theftDetector.start(publicMeta.theftSensitivity)
        }
    }

    override fun onPause() {
        super.onPause()
        theftDetector.stop()
        if (CbSessionManager.isUnlocked.value) {
            val timeoutSec = CbSessionManager.settings.autoLockSeconds
            if (timeoutSec == 0) {
                lockAndClose()
            } else {
                backgroundLockAtElapsedMs = SystemClock.elapsedRealtime()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        theftDetector.notifyOrientationChanged()
    }

    override fun onDestroy() {
        vpnGuard.stop()
        theftDetector.stop()
        runCatching { unregisterReceiver(screenOffReceiver) }
        if (bridgeBound) {
            bridgeBinder?.let { CbKeyBridgeService.clientUnregisterLockCallback(it, remoteVaultLockCallback) }
            runCatching { unbindService(bridgeConnection) }
            bridgeBound = false
        }
        super.onDestroy()
    }

    private suspend fun resolveInitialStage(remote: IBinder?) {
        val status = withContext(Dispatchers.IO) {
            remote?.let { CbKeyBridgeService.clientQueryVaultStatus(it) }
                ?: CbKeyBridgeService.VaultBridgeStatus(
                    initialized = false,
                    unlocked = false,
                    stealthEnabled = false,
                    ingestPublicKeyB64 = null,
                )
        }
        vaultBridgeStatus = status
        publicMeta = withContext(Dispatchers.IO) { CbStorage.loadPublicMeta(applicationContext) }

        if (!publicMeta.initialized) {
            stage = Stage.SETUP
            return
        }

        if (CbSessionManager.isUnlocked.value) {
            proceedAfterUnlock()
            return
        }

        if (publicMeta.authMode == CbAuthMode.LINKED_TO_VAULT) {
            val token = pendingHandoffToken
            pendingHandoffToken = null
            if (!token.isNullOrBlank() && remote != null) {
                val claimed = withContext(Dispatchers.IO) {
                    CbKeyBridgeService.clientClaimLinkedSession(remote, token)
                }
                if (claimed != null) {
                    withContext(Dispatchers.IO) {
                        val slot = if (claimed.isDecoy) CbProfileSlot.DECOY else CbProfileSlot.PRIMARY
                        val stagedJson = if (!claimed.isDecoy) {
                            CbKeyBridgeService.clientClaimSetupSettings(remote)
                        } else null
                        if (!stagedJson.isNullOrBlank()) {
                            runCatching {
                                val parsed = CbStorage.parseEncryptedSettings(
                                    com.google.gson.JsonParser.parseString(stagedJson).asJsonObject
                                )
                                CbStorage.saveEncryptedSettings(applicationContext, claimed.bdk, slot, parsed)
                            }
                        }
                        CbSessionManager.unlockWithBdk(
                            context = applicationContext,
                            bdk = claimed.bdk,
                            slot = slot,
                            decoy = claimed.isDecoy,
                            ingestPublicKeyB64 = claimed.ingestPublicKeyB64,
                        )
                    }
                    proceedAfterUnlock()
                    return
                }
            }
            stage = Stage.UNLOCK
        } else {
            refreshStandaloneLockout()
            stage = Stage.UNLOCK
        }
    }

    private fun handleCompleteSetup(submission: CbSetupSubmission) {
        isBusy = true
        errorText = null
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (submission.publicMeta.authMode == CbAuthMode.STANDALONE) {
                        val pwd = submission.standalonePasswordChars
                            ?: error("Missing browser password")
                        val phrase = submission.standaloneRecoveryPhraseChars
                            ?: error("Missing recovery phrase")
                        try {
                            val created = CbCryptoEngine.createStandaloneEnvelope(
                                passwordChars = pwd,
                                recoveryPhraseChars = phrase,
                            )
                            CbStorage.saveStandaloneEnvelope(applicationContext, created.envelope)
                            CbStorage.savePublicMeta(applicationContext, submission.publicMeta)
                            CbStorage.saveEncryptedSettings(
                                applicationContext,
                                created.bdk,
                                CbProfileSlot.STANDALONE,
                                submission.encryptedSettings,
                            )
                            CbSessionManager.unlockWithBdk(
                                context = applicationContext,
                                bdk = created.bdk,
                                slot = CbProfileSlot.STANDALONE,
                                decoy = false,
                                ingestPublicKeyB64 = vaultBridgeStatus.ingestPublicKeyB64,
                            )
                        } finally {
                            pwd.fill('\u0000')
                            phrase.fill('\u0000')
                        }
                    } else {
                        CbStorage.savePublicMeta(applicationContext, submission.publicMeta)
                        bridgeBinder?.let { remote ->
                            CbKeyBridgeService.clientStageSetupSettings(
                                remote,
                                com.google.gson.Gson().toJson(submission.encryptedSettings),
                            )
                        }
                    }
                }
                publicMeta = submission.publicMeta
                if (submission.publicMeta.authMode == CbAuthMode.LINKED_TO_VAULT) {
                    openVaultForLinkedUnlock()
                } else {
                    proceedAfterUnlock()
                }
            } catch (t: Throwable) {
                errorText = t.message ?: "Setup failed"
            } finally {
                isBusy = false
            }
        }
    }

    private fun handleStandaloneUnlock(passwordChars: CharArray) {
        isBusy = true
        errorText = null
        lifecycleScope.launch {
            try {
                val bootCount = currentBootCount()
                val outcome = withContext(Dispatchers.IO) {
                    val env = CbStorage.loadStandaloneEnvelope(applicationContext)
                        ?: error("Standalone browser envelope missing")
                    val res = CbCryptoEngine.unlockStandalone(
                        envelope = env,
                        passwordChars = passwordChars,
                        nowMs = System.currentTimeMillis(),
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                        bootCount = bootCount,
                    )
                    when (res) {
                        is CbCryptoEngine.StandaloneUnlockOutcome.Success -> {
                            CbStorage.saveStandaloneEnvelope(applicationContext, res.updatedEnvelope)
                            CbSessionManager.unlockWithBdk(
                                context = applicationContext,
                                bdk = res.bdk,
                                slot = CbProfileSlot.STANDALONE,
                                decoy = false,
                                ingestPublicKeyB64 = vaultBridgeStatus.ingestPublicKeyB64,
                            )
                        }
                        is CbCryptoEngine.StandaloneUnlockOutcome.WrongPassword -> {
                            CbStorage.saveStandaloneEnvelope(applicationContext, res.updatedEnvelope)
                        }
                        is CbCryptoEngine.StandaloneUnlockOutcome.LockedOut -> Unit
                    }
                    res
                }
                when (outcome) {
                    is CbCryptoEngine.StandaloneUnlockOutcome.Success -> {
                        lockoutRemainingMs = 0L
                        proceedAfterUnlock()
                    }
                    is CbCryptoEngine.StandaloneUnlockOutcome.LockedOut -> {
                        startLockoutCountdown(outcome.remainingMs)
                    }
                    is CbCryptoEngine.StandaloneUnlockOutcome.WrongPassword -> {
                        errorText = "Incorrect password."
                        if (outcome.backoffMs > 0L) {
                            startLockoutCountdown(outcome.backoffMs)
                        }
                    }
                }
            } catch (t: Throwable) {
                errorText = t.message ?: "Unlock failed"
            } finally {
                passwordChars.fill('\u0000')
                isBusy = false
            }
        }
    }

    private fun handleStandaloneRecovery(phraseChars: CharArray, newPasswordChars: CharArray) {
        isBusy = true
        errorText = null
        lifecycleScope.launch {
            try {
                val bootCount = currentBootCount()
                val outcome = withContext(Dispatchers.IO) {
                    val env = CbStorage.loadStandaloneEnvelope(applicationContext)
                        ?: error("Standalone browser envelope missing")
                    val res = CbCryptoEngine.recoverStandalone(
                        envelope = env,
                        recoveryPhraseChars = phraseChars,
                        newPasswordChars = newPasswordChars,
                        nowMs = System.currentTimeMillis(),
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                        bootCount = bootCount,
                    )
                    when (res) {
                        is CbCryptoEngine.StandaloneRecoveryOutcome.Success -> {
                            CbStorage.saveStandaloneEnvelope(applicationContext, res.updatedEnvelope)
                            CbSessionManager.unlockWithBdk(
                                context = applicationContext,
                                bdk = res.bdk,
                                slot = CbProfileSlot.STANDALONE,
                                decoy = false,
                                ingestPublicKeyB64 = vaultBridgeStatus.ingestPublicKeyB64,
                            )
                        }
                        is CbCryptoEngine.StandaloneRecoveryOutcome.InvalidPhrase -> {
                            CbStorage.saveStandaloneEnvelope(applicationContext, res.updatedEnvelope)
                        }
                        is CbCryptoEngine.StandaloneRecoveryOutcome.LockedOut -> Unit
                    }
                    res
                }
                when (outcome) {
                    is CbCryptoEngine.StandaloneRecoveryOutcome.Success -> {
                        Toast.makeText(this@ConfidentialBrowserActivity, "Password reset successfully", Toast.LENGTH_SHORT).show()
                        proceedAfterUnlock()
                    }
                    is CbCryptoEngine.StandaloneRecoveryOutcome.LockedOut -> {
                        startLockoutCountdown(outcome.remainingMs)
                    }
                    is CbCryptoEngine.StandaloneRecoveryOutcome.InvalidPhrase -> {
                        errorText = "Recovery phrase did not match."
                        if (outcome.backoffMs > 0L) startLockoutCountdown(outcome.backoffMs)
                    }
                }
            } catch (t: Throwable) {
                errorText = t.message ?: "Recovery failed"
            } finally {
                phraseChars.fill('\u0000')
                newPasswordChars.fill('\u0000')
                isBusy = false
            }
        }
    }

    private fun handleWipeAllBrowserData() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                CbSessionManager.lockAndZeroize(applicationContext, persistCurrentState = false)
                CbStorage.wipeAllBrowserData(applicationContext)
            }
            publicMeta = CbPublicMeta()
            errorText = null
            stage = Stage.SETUP
        }
    }

    private fun openVaultForLinkedUnlock() {
        val vaultIntent = VaultActivity.createIntent(this).apply {
            putExtra(VaultActivity.EXTRA_OPEN_CB_AFTER_UNLOCK, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(vaultIntent)
        finish()
    }

    private fun proceedAfterUnlock() {
        vpnGuard.refresh()
        val vpnActive = vpnGuard.status.value.isVpnActive
        if (!vpnActive && (publicMeta.vpnReminderEnabled || publicMeta.vpnKillSwitchEnabled)) {
            stage = Stage.VPN_GATE
        } else {
            enterBrowserWorkspace()
        }
    }

    private fun enterBrowserWorkspace() {
        stage = Stage.BROWSER
        theftDetector.start(publicMeta.theftSensitivity)
    }

    private fun executeFireBurn() {
        clearBrowserClipboardIfNeeded()
        theftDetector.stop()
        finishAndRemoveTask()
        CbSessionManager.burnAndKillProcess(applicationContext, terminateProcess = true)
    }

    private fun lockAndClose() {
        clearBrowserClipboardIfNeeded()
        theftDetector.stop()
        CbSessionManager.lockAndZeroize(applicationContext, persistCurrentState = true)
        finishAndRemoveTask()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    fun copySensitiveToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
        lastCopiedBrowserText = text
    }

    private fun clearBrowserClipboardIfNeeded() {
        val expected = lastCopiedBrowserText ?: return
        lastCopiedBrowserText = null
        if (!CbSessionManager.settings.clipboardAutoClear) return
        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            val current = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            if (current == expected) {
                VaultRuntimeGuard.scrubClipboard(this)
            }
        }
    }

    private fun refreshStandaloneLockout() {
        val env = CbStorage.loadStandaloneEnvelope(applicationContext) ?: return
        val rem = env.remainingLockoutMs(
            nowWallMs = System.currentTimeMillis(),
            nowElapsedMs = SystemClock.elapsedRealtime(),
            currentBootCount = currentBootCount(),
        )
        if (rem > 0L) startLockoutCountdown(rem)
    }

    private fun startLockoutCountdown(initialMs: Long) {
        lockoutRemainingMs = initialMs
        lifecycleScope.launch {
            while (lockoutRemainingMs > 0L) {
                delay(1_000L)
                lockoutRemainingMs = (lockoutRemainingMs - 1_000L).coerceAtLeast(0L)
            }
        }
    }

    private fun currentBootCount(): Int = runCatching {
        Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    companion object {
        private const val EXTRA_HANDOFF_TOKEN = "cb_handoff_token"

        fun createIntent(context: Context, handoffToken: String?): Intent {
            return Intent(context, ConfidentialBrowserActivity::class.java).apply {
                if (!handoffToken.isNullOrBlank()) {
                    putExtra(EXTRA_HANDOFF_TOKEN, handoffToken)
                }
            }
        }
    }
}

@Composable
private fun ConfidentialBrowserRoot(
    stage: Enum<*>,
    publicMeta: CbPublicMeta,
    vaultInitialized: Boolean,
    vpnStatus: com.deniscerri.ytdl.cb.CbVpnStatus,
    isBusy: Boolean,
    errorText: String?,
    lockoutRemainingMs: Long,
    showConfirmFireDialog: Boolean,
    onDismissConfirmFire: () -> Unit,
    onConfirmFire: () -> Unit,
    onCompleteSetup: (CbSetupSubmission) -> Unit,
    onUnlockStandalone: (CharArray) -> Unit,
    onRecoverStandalone: (CharArray, CharArray) -> Unit,
    onUnlockWithVault: () -> Unit,
    onResetBrowserData: () -> Unit,
    onOpenVpnApp: (com.deniscerri.ytdl.cb.CbInstalledVpnApp) -> Unit,
    onRefreshVpn: () -> Unit,
    onVpnGateContinue: (Boolean) -> Unit,
    onFireTap: () -> Unit,
    onLockAndExit: () -> Unit,
    onExitBeforeUnlock: () -> Unit,
) {
    when (stage.name) {
        "LOADING" -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        }
        "SETUP" -> {
            CbSetupContent(
                privateVaultInitialized = vaultInitialized,
                isBusy = isBusy,
                errorText = errorText,
                onCompleteSetup = onCompleteSetup,
                onBack = onExitBeforeUnlock,
            )
        }
        "UNLOCK" -> {
            CbUnlockContent(
                authMode = publicMeta.authMode,
                isBusy = isBusy,
                errorText = errorText,
                lockoutRemainingMs = lockoutRemainingMs,
                onUnlockStandalone = onUnlockStandalone,
                onRecoverStandalone = onRecoverStandalone,
                onUnlockWithPrivateVault = onUnlockWithVault,
                onResetBrowserData = onResetBrowserData,
                onBack = onExitBeforeUnlock,
            )
        }
        "VPN_GATE" -> {
            CbVpnGateContent(
                vpnStatus = vpnStatus,
                killSwitchEnabled = publicMeta.vpnKillSwitchEnabled,
                onOpenVpnApp = onOpenVpnApp,
                onRefreshVpn = onRefreshVpn,
                onContinue = onVpnGateContinue,
                onExit = onLockAndExit,
            )
        }
        else -> {
            // Phase 1 verified workspace shell; Phase 2 attaches live GeckoView + tabs + downloads here.
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                if (publicMeta.dockPosition == CbDockPosition.TOP) {
                    Phase1DockBar(vpnActive = vpnStatus.isVpnActive, onFireTap = onFireTap, onLockAndExit = onLockAndExit)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            painter = painterResource(R.drawable.ic_cb_browser),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(56.dp),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "Confidential Browser Ready",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (vpnStatus.isVpnActive) "VPN Active • Isolated :cb Process • RAM Key Unlocked"
                            else "Isolated :cb Process • RAM Key Unlocked",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (publicMeta.dockPosition == CbDockPosition.BOTTOM) {
                    Phase1DockBar(vpnActive = vpnStatus.isVpnActive, onFireTap = onFireTap, onLockAndExit = onLockAndExit)
                }
            }
        }
    }

    if (showConfirmFireDialog) {
        AlertDialog(
            onDismissRequest = onDismissConfirmFire,
            title = { Text("Burn Session & Close?") },
            text = {
                Text("Immediately wipes all non-Fireproof tabs, cookies, and RAM memory and terminates the browser process.")
            },
            confirmButton = {
                TextButton(onClick = onConfirmFire) {
                    Text("Burn Now", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissConfirmFire) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun Phase1DockBar(
    vpnActive: Boolean,
    onFireTap: () -> Unit,
    onLockAndExit: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .weight(1f)
                .height(46.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        painter = painterResource(if (vpnActive) R.drawable.ic_cb_shield_vpn else R.drawable.ic_search_rounded),
                        contentDescription = null,
                        tint = if (vpnActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Search or enter URL",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    painter = painterResource(R.drawable.ic_download_rounded),
                    contentDescription = "Download",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        IconButton(onClick = onFireTap) {
            Icon(
                painter = painterResource(R.drawable.ic_cb_fire),
                contentDescription = "Burn session",
                tint = MaterialTheme.colorScheme.error,
            )
        }
        IconButton(onClick = onLockAndExit) {
            Icon(
                painter = painterResource(R.drawable.ic_lock),
                contentDescription = "Lock browser",
            )
        }
    }
}
