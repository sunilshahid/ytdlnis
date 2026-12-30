package com.deniscerri.ytdl.ui.compose.host

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/**
 * Compose equivalent of the app's many `BottomSheetDialogFragment`s.
 *
 * Clears the XML `design_bottom_sheet` background to transparent and paints a solid rounded-top
 * Material 3 Expressive [Surface] inside [YtdlnisTheme] so Light, Dark, Dusk, and Pure Black
 * AMOLED modes always render with matching sheet backgrounds (never white XML behind dark pills).
 */
abstract class ComposeSheetFragment : BottomSheetDialogFragment() {

    @Composable
    protected abstract fun Content()

    override fun onStart() {
        super.onStart()
        val sheetDialog = dialog as? BottomSheetDialog ?: return
        sheetDialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
            sheet.setBackgroundColor(Color.TRANSPARENT)
        }
        sheetDialog.behavior.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
            isDraggable = true
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        // Do NOT set isNestedScrollingEnabled = true on ComposeView itself:
        // BottomSheetBehavior.findScrollingChild() stops at the first nested-scrolling view,
        // whereas rememberNestedScrollInteropConnection() dispatches from the child
        // AndroidComposeView (LocalView.current). Leaving ComposeView false lets
        // BottomSheetBehavior bind directly to AndroidComposeView so swipe-to-dismiss works.
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            YtdlnisTheme {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .displayCutoutPadding(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                        modifier = Modifier
                            .widthIn(max = 560.dp)
                            .fillMaxWidth(),
                    ) {
                        this@ComposeSheetFragment.Content()
                    }
                }
            }
        }
    }
}
