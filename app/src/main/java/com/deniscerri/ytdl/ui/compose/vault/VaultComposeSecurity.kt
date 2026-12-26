package com.deniscerri.ytdl.ui.compose.vault

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultRuntimeGuard

/**
 * Wraps Vault Compose UI so every text input (passwords, recovery phrases, Stealth PINs,
 * and Vault search queries) advertises [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING] to the IME.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun VaultNoPersonalizedLearningProvider(
    content: @Composable () -> Unit,
) {
    val interceptor = remember {
        object : PlatformTextInputInterceptor {
            override suspend fun interceptStartInputMethod(
                request: PlatformTextInputMethodRequest,
                nextHandler: PlatformTextInputSession,
            ): Nothing {
                val hardenedRequest = object : PlatformTextInputMethodRequest {
                    override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                        val connection = request.createInputConnection(outAttributes)
                        outAttributes.imeOptions =
                            outAttributes.imeOptions or
                                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                                EditorInfo.IME_FLAG_NO_EXTRACT_UI
                        return connection
                    }
                }
                nextHandler.startInputMethod(hardenedRequest)
            }
        }
    }
    InterceptPlatformTextInput(
        interceptor = interceptor,
        content = content,
    )
}

/**
 * Applies [VaultRuntimeGuard.hardenWindow] (`FLAG_SECURE`, tapjacking filter, accessibility
 * hiding, and autofill exclusion) to the enclosing Compose `Dialog` / `AlertDialog` window.
 */
@Composable
fun HardenComposeDialogWindow(
    protectScreenshots: Boolean = true,
    allowAutofill: Boolean = false,
) {
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window
        VaultRuntimeGuard.hardenWindow(
            window = window,
            protectScreenshots = protectScreenshots,
            allowAutofill = allowAutofill,
        )
    }
}

/**
 * Observes whether Private Vault Stealth Mode is enabled, refreshing automatically on `ON_RESUME`
 * so public tabs hide/show Vault entry points immediately when Stealth Mode changes.
 */
@Composable
fun rememberVaultStealthEnabled(): Boolean {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var stealthEnabled by remember(context) {
        mutableStateOf(runCatching { VaultRepository.isStealthEnabled(context) }.getOrDefault(false))
    }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                stealthEnabled = runCatching { VaultRepository.isStealthEnabled(context) }.getOrDefault(false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return stealthEnabled
}
