package com.deniscerri.ytdl.ui.play

import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.seekbar.SeekbarScope
import com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore
import com.deniscerri.ytdl.ui.compose.host.ComposeDialogFragment
import com.deniscerri.ytdl.ui.compose.play.seekbar.SeekbarStyleScreen

/**
 * Full-screen Material 3 Expressive Seekbar Style picker opened from Player Settings
 * (supports switching between Audio Player and Public Video Player).
 */
class SeekbarStyleDialogFragment : ComposeDialogFragment() {

    private var initialScope: SeekbarScope = SeekbarScope.AUDIO

    companion object {
        private const val ARG_INITIAL_SCOPE = "initial_scope"

        fun showSafely(
            fragmentManager: FragmentManager,
            tag: String = "seekbarStyleStudio",
            initialScope: SeekbarScope = SeekbarScope.AUDIO,
        ): Boolean {
            if (fragmentManager.isDestroyed) return false
            if (fragmentManager.findFragmentByTag(tag) != null) return false
            val dialog = SeekbarStyleDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_INITIAL_SCOPE, initialScope.name)
                }
            }
            return runCatching {
                fragmentManager.beginTransaction()
                    .add(dialog, tag)
                    .commitAllowingStateLoss()
                true
            }.getOrDefault(false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.FullScreenLyricsTheme)
        arguments?.getString(ARG_INITIAL_SCOPE)?.let { raw ->
            runCatching { SeekbarScope.valueOf(raw) }.getOrNull()?.let { parsed ->
                if (parsed != SeekbarScope.VAULT) initialScope = parsed
            }
        }
        SeekbarStyleStore.init(requireContext().applicationContext)
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setWindowAnimations(R.style.LyricsFullScreenAnimation)
            val isIncognito = context?.let { ctx ->
                runCatching {
                    PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean("incognito", false)
                }.getOrDefault(false)
            } ?: false
            if (isIncognito) {
                addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    @Composable
    override fun Content() {
        SeekbarStyleScreen(
            isVault = false,
            initialScope = initialScope,
            onBackClick = { dismissAllowingStateLoss() },
        )
    }
}
