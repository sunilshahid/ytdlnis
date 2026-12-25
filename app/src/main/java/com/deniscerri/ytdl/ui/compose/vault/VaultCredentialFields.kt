package com.deniscerri.ytdl.ui.compose.vault

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.input.ExpandPolicy
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.viewinterop.AndroidView
import com.deniscerri.ytdl.vault.VaultPasswordPolicy
import com.deniscerri.ytdl.vault.ui.RecoveryWordGrid

@Composable
internal fun rememberRecoveryWords(allowLegacy: Boolean): RecoveryWordGrid {
    val context = LocalContext.current
    return remember(context, allowLegacy) { RecoveryWordGrid(context, allowLegacy) }
}

@Composable
internal fun RecoveryWords(grid: RecoveryWordGrid, enabled: Boolean) {
    AndroidView(factory = { grid }, modifier = Modifier.fillMaxWidth(), update = { it.enableInput(enabled) })
}

// Style the editor's own text ranges. No second password string or preview node.
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun passwordDisplay(state: TextFieldState, visible: Boolean): TextObfuscationMode {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    LaunchedEffect(state, visible, dark) {
        val number = SpanStyle(color = if (dark) Color(0xFFFF9595) else Color(0xFFB42318))
        val symbol = SpanStyle(color = if (dark) Color(0xFF75E59A) else Color(0xFF08733C))
        fun refresh() {
            state.edit {
                if (length == 0) return@edit
                getSpanStyles(TextRange(0, length)).forEach { removeStyle(it) }
                if (!visible) return@edit
                val chars = asCharSequence()
                var start = 0
                while (start < length) {
                    val cp = Character.codePointAt(chars, start)
                    val end = start + Character.charCount(cp)
                    val style = when {
                        Character.isDigit(cp) -> number
                        VaultPasswordPolicy.special(cp) -> symbol
                        else -> null
                    }
                    if (style != null) addStyle(style, TextRange(start, end), ExpandPolicy.InsideOnly)
                    start = end
                }
            }
        }
        if (visible) snapshotFlow { state.text }.collect { refresh() } else refresh()
    }
    return if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden
}
