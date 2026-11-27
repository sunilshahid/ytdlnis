package com.deniscerri.ytdl.ui.compose.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Compose replacement for the app's `BottomSheetDialogFragment` boilerplate.
 *
 * The sheet still lives in its own window, so `YtdlnisTheme` must be above it in the composition
 * tree (the `ComposeSheetFragment` base does that). Colours come from the same theme bridge as the
 * rest of the app, which keeps the 7 accents and the `Pure` high-contrast overlay working.
 *
 * Prefer this over `ModalBottomSheet` directly so the container colours and drag handle stay
 * consistent across the ~26 migrated sheets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YtdlBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Expanded, SheetValue.Hidden),
    ),
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = {
            Surface(
                modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                shape = CircleShape,
            ) {
                Box(modifier = Modifier.size(width = 32.dp, height = 4.dp))
            }
        },
        content = content,
    )
}
