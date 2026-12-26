package com.deniscerri.ytdl.ui.compose.vault

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.ExpandPolicy
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.viewinterop.AndroidView
import com.deniscerri.ytdl.vault.VaultPasswordPolicy
import com.deniscerri.ytdl.vault.ui.RecoveryWordGrid

/**
 * Clears sensitive text and immediately purges Compose's undo stack so cleared passwords or
 * Stealth PINs cannot linger in `TextFieldState.undoState` (VA-H20).
 */
@OptIn(ExperimentalFoundationApi::class)
internal fun TextFieldState.wipeAndClear() {
    clearText()
    undoState.clearHistory()
}

@Composable
internal fun rememberRecoveryWords(allowLegacy: Boolean): RecoveryWordGrid {
    val context = LocalContext.current
    return remember(context, allowLegacy) { RecoveryWordGrid(context, allowLegacy) }
}

@Composable
internal fun RecoveryWords(grid: RecoveryWordGrid, enabled: Boolean) {
    val normalArgb = MaterialTheme.colorScheme.onSurface.toArgb()
    val invalidArgb = MaterialTheme.colorScheme.error.toArgb()
    AndroidView(
        factory = { grid },
        modifier = Modifier.fillMaxWidth(),
        update = {
            it.applyColors(normalArgb, invalidArgb)
            it.enableInput(enabled)
        },
    )
}

// Style the editor's own text ranges. No second password string or preview node.
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun passwordDisplay(state: TextFieldState, visible: Boolean): TextObfuscationMode {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    LaunchedEffect(state, visible, dark) {
        val number = SpanStyle(color = if (dark) Color(0xFFFF9595) else Color(0xFFB42318))
        val symbol = SpanStyle(color = if (dark) Color(0xFF75E59A) else Color(0xFF08733C))
        var appliedDesired: List<Triple<Int, Int, SpanStyle>>? = null
        fun refresh() {
            // Skip mutating spans while an IME composition (accent/CJK/swipe) is active (VA-H20).
            if (state.composition != null) return
            val len = state.text.length
            if (len == 0) {
                appliedDesired = emptyList()
                state.undoState.clearHistory()
                return
            }
            val desired = if (visible) {
                val list = ArrayList<Triple<Int, Int, SpanStyle>>()
                val chars = state.text
                var start = 0
                while (start < chars.length) {
                    val cp = Character.codePointAt(chars, start)
                    val end = start + Character.charCount(cp)
                    val style = when {
                        Character.isDigit(cp) -> number
                        VaultPasswordPolicy.special(cp) -> symbol
                        else -> null
                    }
                    if (style != null) list.add(Triple(start, end, style))
                    start = end
                }
                list
            } else {
                emptyList()
            }
            // Skip state.edit entirely when styled digit/symbol ranges already match (VA-H20).
            if (appliedDesired == desired) return
            var mutated = false
            state.edit {
                if (length == 0) return@edit
                val existing = getSpanStyles(TextRange(0, length))
                if (existing.isEmpty() && desired.isEmpty()) return@edit
                mutated = true
                existing.forEach { removeStyle(it) }
                for ((start, end, style) in desired) {
                    if (end <= length) {
                        addStyle(style, TextRange(start, end), ExpandPolicy.InsideOnly)
                    }
                }
            }
            appliedDesired = desired
            if (mutated) {
                state.undoState.clearHistory()
            }
        }
        if (visible) {
            snapshotFlow { state.text to state.composition }.collect { refresh() }
        } else {
            refresh()
        }
    }
    return if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden
}
