package com.deniscerri.ytdl.ui.compose.host

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment

/**
 * Lightweight transparent anchor destination used inside NavHostFragment while root bottom tabs
 * stay alive inside MainActivity's persistent tab container.
 */
class ShellTabPlaceholderFragment : Fragment() {
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = FrameLayout(requireContext()).apply {
        visibility = View.GONE
    }
}
