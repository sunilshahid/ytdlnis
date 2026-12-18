package com.deniscerri.ytdl.vault

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Window
import android.view.WindowManager

/**
 * Runtime hardening helpers shared across `VaultActivity`, `VaultVideoPlayerActivity`,
 * and `VaultImportActivity`:
 * - Tapjacking / overlay protection (`filterTouchesWhenObscured = true`)
 * - Accessibility & Autofill snooping defense (`IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS`,
 *   `IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS`)
 * - Screenshot protection (`FLAG_SECURE`) and unconditional Recents snapshot blocking on API 33+
 * - Clipboard scrubbing after unlock when Password Manager support is OFF
 * - Configurable inactivity auto-lock watchdog
 */
object VaultRuntimeGuard {

    fun applyWindowSecurity(activity: Activity, protectScreenshots: Boolean) {
        if (protectScreenshots) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        // Always prevent Android 13+ Recents thumbnails from capturing Vault surfaces,
        // even if the user disabled live screenshot blocking for their own gallery session.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.setRecentsScreenshotEnabled(false)
        }
    }

    fun hardenView(view: View, allowAutofill: Boolean = false) {
        view.filterTouchesWhenObscured = true
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (!allowAutofill && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
    }

    /**
     * Hardens secondary Vault windows (AlertDialogs, BottomSheetDialogs, Compose Dialogs)
     * with screenshot protection, tapjacking defense, accessibility hiding, and autofill blocking.
     */
    fun hardenWindow(
        window: Window?,
        protectScreenshots: Boolean,
        allowAutofill: Boolean = false
    ) {
        val w = window ?: return
        if (protectScreenshots) {
            w.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            w.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        runCatching { hardenView(w.decorView, allowAutofill = allowAutofill) }
    }

    fun scrubClipboard(context: Context) {
        runCatching {
            val cm = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                cm.clearPrimaryClip()
            } else {
                cm.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }
    }

    class InactivityWatchdog(
        private val onTimeout: () -> Unit,
    ) {
        private val handler = Handler(Looper.getMainLooper())
        private var timeoutMs: Long = 0L
        private var armed = false

        private val runnable = Runnable {
            if (armed) {
                armed = false
                VaultSessionManager.lockAndZeroize()
                onTimeout()
            }
        }

        fun configure(timeoutSeconds: Int) {
            timeoutMs = if (timeoutSeconds > 0) timeoutSeconds * 1000L else 0L
            if (timeoutMs <= 0L) {
                disarm()
            } else if (armed) {
                poke()
            }
        }

        fun arm(timeoutSeconds: Int) {
            timeoutMs = if (timeoutSeconds > 0) timeoutSeconds * 1000L else 0L
            if (timeoutMs <= 0L) {
                disarm()
                return
            }
            armed = true
            handler.removeCallbacks(runnable)
            handler.postDelayed(runnable, timeoutMs)
        }

        fun poke() {
            if (!armed || timeoutMs <= 0L) return
            handler.removeCallbacks(runnable)
            handler.postDelayed(runnable, timeoutMs)
        }

        fun disarm() {
            armed = false
            handler.removeCallbacks(runnable)
        }
    }
}
