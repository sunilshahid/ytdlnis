package com.deniscerri.ytdl.ui.compose.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.util.UpdateUtil

@Composable
fun AboutSettingsScreen(
    packageName: String,
    onPackageNameClick: () -> Unit,
    onSourceCodeClick: () -> Unit = {},
    onDiscordClick: () -> Unit,
    onTelegramClick: () -> Unit,
    onTranslatorsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScreenColumn(modifier = modifier) {
        // App Info
        SettingsGroup(title = stringResource(R.string.about)) {
            SettingsPreference(
                title = stringResource(R.string.package_name),
                summary = packageName,
                iconRes = R.drawable.baseline_exit_to_app_24,
                onClick = onPackageNameClick,
            )

            SettingsPreference(
                title = stringResource(R.string.source_code),
                summary = UpdateUtil.APP_REPO_URL,
                iconRes = R.drawable.ic_code,
                showChevron = true,
                showDivider = false,
                onClick = onSourceCodeClick,
            )
        }

        // Community
        SettingsGroup(title = "Community") {
            SettingsPreference(
                title = "Discord",
                summary = "https://discord.gg/WW3KYWxAPm",
                iconRes = R.drawable.ic_discord,
                showChevron = true,
                onClick = onDiscordClick,
            )

            SettingsPreference(
                title = "Telegram",
                summary = "https://t.me/ytdlnis",
                iconRes = R.drawable.ic_telegram,
                showChevron = true,
                showDivider = false,
                onClick = onTelegramClick,
            )
        }

        // Contributions
        SettingsGroup(title = stringResource(R.string.translators)) {
            SettingsPreference(
                title = stringResource(R.string.translators),
                summary = stringResource(R.string.translators_summary),
                iconRes = R.drawable.ic_translate,
                showChevron = true,
                showDivider = false,
                onClick = onTranslatorsClick,
            )
        }
    }
}
