package com.deniscerri.ytdl.ui.more.settings.about

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.Composable
import com.deniscerri.ytdl.BuildConfig
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.host.ComposeFragment
import com.deniscerri.ytdl.ui.compose.settings.AboutSettingsScreen
import com.deniscerri.ytdl.ui.more.settings.SettingsActivity
import com.deniscerri.ytdl.ui.more.settings.TranslatorsDialog
import com.deniscerri.ytdl.util.UiUtil
import com.deniscerri.ytdl.util.UpdateUtil

class AboutSettingsFragment : ComposeFragment() {

    override fun onResume() {
        super.onResume()
        (activity as? SettingsActivity)?.changeTopAppbarTitle(getString(R.string.about))
    }

    @Composable
    override fun Content() {
        AboutSettingsScreen(
            packageName = "${BuildConfig.APPLICATION_ID} v${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR})",
            onPackageNameClick = {
                UiUtil.copyToClipboard(BuildConfig.APPLICATION_ID, requireActivity())
            },
            onSourceCodeClick = {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateUtil.APP_REPO_URL)))
                }
            },
            onDiscordClick = {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://discord.gg/WW3KYWxAPm")))
                }
            },
            onTelegramClick = {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/ytdlnis")))
                }
            },
            onTranslatorsClick = {
                TranslatorsDialog.show(requireContext())
            }
        )
    }
}
