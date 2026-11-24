package com.deniscerri.ytdl.ui.compose.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.deniscerri.ytdl.R

@Composable
fun BackupSettingsScreen(
    backupPath: String,
    automaticBackup: Boolean,
    onBackupClick: () -> Unit,
    onRestoreClick: () -> Unit,
    onAutomaticBackupToggle: (Boolean) -> Unit,
    onBackupPathClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScreenColumn(modifier = modifier) {
        SettingsGroup(title = stringResource(R.string.backup_restore)) {
            // Backup
            SettingsPreference(
                title = stringResource(R.string.backup),
                iconRes = R.drawable.baseline_save_alt_24,
                showChevron = true,
                onClick = onBackupClick,
            )

            // Restore
            SettingsPreference(
                title = stringResource(R.string.restore),
                iconRes = R.drawable.baseline_restore_page_24,
                showChevron = true,
                onClick = onRestoreClick,
            )

            // Automatic backup
            SettingsSwitchPreference(
                title = stringResource(R.string.automatic_backup),
                summary = stringResource(R.string.automatic_backup_summary),
                key = "automatic_backup",
                defaultValue = true,
                checked = automaticBackup,
                iconRes = R.drawable.ic_clock,
                onCheckedChange = onAutomaticBackupToggle,
            )

            // Backup path
            SettingsPreference(
                title = stringResource(R.string.backup_path),
                summary = backupPath.ifBlank { null },
                iconRes = R.drawable.baseline_folder_24,
                showChevron = true,
                showDivider = false,
                onClick = onBackupPathClick,
            )
        }
    }
}
