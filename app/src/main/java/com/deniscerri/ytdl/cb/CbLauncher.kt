package com.deniscerri.ytdl.cb

import android.content.Context
import android.content.Intent
import com.deniscerri.ytdl.cb.ui.ConfidentialBrowserActivity
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.deniscerri.ytdl.vault.ui.VaultActivity

/**
 * Main-process entry router for Confidential Browser.
 *
 * - Never embeds raw key bytes into an [Intent]; when linked to an unlocked Private Vault,
 *   issues a single-use 10-second RAM handoff token via [CbKeyBridgeService].
 * - Respects Private Vault Stealth Mode: hides the More-menu tile when linked to Vault and
 *   Vault Stealth Mode is enabled.
 */
object CbLauncher {

    /**
     * Returns true when the Confidential Browser Bento card should be visible in the public More tab.
     * Hidden automatically when Confidential Browser is linked to Private Vault AND Vault Stealth
     * Mode is enabled (user opens it from inside the unlocked Vault instead).
     */
    fun shouldShowInMoreMenu(context: Context): Boolean {
        val stealth = runCatching { VaultRepository.isStealthEnabled(context) }.getOrDefault(false)
        if (!stealth) return true
        val meta = CbStorage.loadPublicMeta(context)
        // If not initialized yet OR linked to Vault, respect Vault Stealth Mode so nothing hints at privacy features.
        return meta.initialized && meta.authMode == CbAuthMode.STANDALONE
    }

    /**
     * Launches Confidential Browser cleanly from the main process (More tab or unlocked Vault).
     */
    fun launch(context: Context) {
        val meta = CbStorage.loadPublicMeta(context)

        // First-time setup or Standalone mode opens `:cb` directly.
        if (!meta.initialized || meta.authMode == CbAuthMode.STANDALONE) {
            context.startActivity(ConfidentialBrowserActivity.createIntent(context, handoffToken = null))
            return
        }

        // Linked to Private Vault: if Vault is already unlocked, issue a single-use RAM token.
        if (VaultSessionManager.isUnlocked.value) {
            val token = CbKeyBridgeService.issueLinkedHandoffToken(context)
            if (token != null) {
                context.startActivity(ConfidentialBrowserActivity.createIntent(context, handoffToken = token))
                return
            }
        }

        // Linked to Private Vault and Vault is locked (or uninitialized): route through VaultActivity first.
        val intent = VaultActivity.createIntent(context).apply {
            putExtra(VaultActivity.EXTRA_OPEN_CB_AFTER_UNLOCK, true)
        }
        context.startActivity(intent)
    }

    /**
     * Called directly by [VaultActivity] immediately after a successful Primary or Decoy unlock
     * when launched with [VaultActivity.EXTRA_OPEN_CB_AFTER_UNLOCK].
     */
    fun launchFromUnlockedVault(context: Context, lockVaultOnClose: Boolean = false): Boolean {
        val token = CbKeyBridgeService.issueLinkedHandoffToken(
            context = context,
            lockVaultOnExpire = lockVaultOnClose,
        ) ?: return false
        val intent = ConfidentialBrowserActivity.createIntent(
            context = context,
            handoffToken = token,
            lockVaultOnClose = lockVaultOnClose,
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true
    }
}
