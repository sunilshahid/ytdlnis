package com.deniscerri.ytdl.ui.compose.host

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.navigation.Navigation
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme

/**
 * Base for screens that are being migrated from XML to Compose while keeping their Fragment
 * navigation contract.
 *
 * The composition is disposed with the Fragment's view lifecycle. Without
 * [ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed], every Fragment view recreation
 * leaves a composition attached to a destroyed view tree.
 */
abstract class ComposeFragment : Fragment() {

    /** Screen content. `YtdlnisTheme` is applied by this base class — do not wrap it again. */
    @Composable
    protected abstract fun Content()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        val mainAct = activity as? MainActivity
        setContent {
            YtdlnisTheme {
                val dockConn = mainAct?.shellDockScrollConnection
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (dockConn != null) Modifier.nestedScroll(dockConn) else Modifier)
                ) {
                    this@ComposeFragment.Content()
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Never trigger a re-entrant FragmentManager commitNow() while the opening tab transaction
        // is executing; MainActivity.initNavController() binds tabContainerView and all tab_*
        // fragments on the next frame once NavHostFragment is attached.
        (activity as? MainActivity)?.findShellNavController(allowInit = false)?.let { nav ->
            Navigation.setViewNavController(view, nav)
        }
    }
}
