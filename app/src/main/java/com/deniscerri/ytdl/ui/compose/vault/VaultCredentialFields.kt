package com.deniscerri.ytdl.ui.compose.vault

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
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

// Keep the secure editor masked. Only paint this non-selectable preview on explicit reveal.
@Composable
internal fun RevealedPassword(value: CharSequence) {
    val foreground = MaterialTheme.colorScheme.onSurface
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    val number = if (dark) Color(0xFFFF9595) else Color(0xFFB42318)
    val symbol = if (dark) Color(0xFF75E59A) else Color(0xFF08733C)
    val colored = buildAnnotatedString {
        append(value)
        var start = 0
        while (start < value.length) {
            val cp = Character.codePointAt(value, start)
            val end = start + Character.charCount(cp)
            val color = when {
                Character.isDigit(cp) -> number
                VaultPasswordPolicy.special(cp) -> symbol
                else -> foreground
            }
            addStyle(SpanStyle(color = color), start, end)
            start = end
        }
    }
    Text(colored, modifier = Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyLarge)
}
