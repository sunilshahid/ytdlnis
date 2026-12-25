package com.deniscerri.ytdl.ui.compose.host

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/**
 * Compose equivalent of the app's many `BottomSheetDialogFragment`s.
 *
 * The sheet chrome still comes from the Material Views bottom sheet; only the content is Compose.
 * This lets sheets adopt Compose without giving up the existing drag/edge-to-edge behaviour.
 */
abstract class ComposeSheetFragment : BottomSheetDialogFragment() {

    @Composable
    protected abstract fun Content()

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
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
                this@ComposeSheetFragment.Content()
            }
        }
    }
}
