package com.deniscerri.ytdl.ui.compose.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.PreferenceCard
import com.deniscerri.ytdl.ui.compose.components.SectionHeader
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.settings.bento.BentoCardSpec
import com.deniscerri.ytdl.ui.compose.settings.bento.BentoGrid
import com.deniscerri.ytdl.ui.compose.settings.bento.BentoReorderSheet
import com.deniscerri.ytdl.ui.compose.settings.bento.orderedCards

/**
 * Root Settings screen rendered as an interactive Material 3 Bento Grid.
 */
@Composable
fun MainSettingsContent(
    state: MainSettingsUiState,
    modifier: Modifier = Modifier,
    onAppearanceClick: () -> Unit = {},
    onGeneralClick: () -> Unit = {},
    onPlayerClick: () -> Unit = {},
    onFoldersClick: () -> Unit = {},
    onDownloadingClick: () -> Unit = {},
    onProcessingClick: () -> Unit = {},
    onUpdatingClick: () -> Unit = {},
    onAdvancedClick: () -> Unit = {},
    onBackupRestoreClick: () -> Unit = {},
    onAboutClick: () -> Unit = {},
    onBackupClick: () -> Unit = {},
    onRestoreClick: () -> Unit = {},
    onAutomaticBackupToggle: (Boolean) -> Unit = {},
    onBackupPathClick: () -> Unit = {},
    onPackageNameClick: () -> Unit = {},
    onDiscordClick: () -> Unit = {},
    onTelegramClick: () -> Unit = {},
    onTranslatorsClick: () -> Unit = {},
    onSearchClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(context) }
    var showReorderSheet by remember { mutableStateOf(false) }

    val allCardSpecs = remember(state) {
        listOf(
            BentoCardSpec(
                id = "downloads",
                title = context.getString(R.string.downloads),
                subtitle = state.downloadingSummary.ifBlank { null },
                iconRes = R.drawable.ic_downloads,
                hue = 250f,
                fullWidth = true,
                minHeight = 175,
            ),
            BentoCardSpec(
                id = "look_and_feel",
                title = context.getString(R.string.look_and_feel),
                subtitle = context.getString(R.string.look_and_feel_summary),
                iconRes = R.drawable.baseline_color_lens_24,
                hue = 295f,
                fullWidth = false,
                minHeight = 150,
            ),
            BentoCardSpec(
                id = "player",
                title = context.getString(R.string.player),
                subtitle = state.playerSummary.ifBlank { null },
                iconRes = R.drawable.ic_music,
                hue = 190f,
                fullWidth = false,
                minHeight = 150,
            ),
            BentoCardSpec(
                id = "folders",
                title = context.getString(R.string.directories),
                subtitle = state.foldersSummary.ifBlank { null },
                iconRes = R.drawable.baseline_folder_24,
                hue = 55f,
                fullWidth = false,
                minHeight = 150,
            ),
            BentoCardSpec(
                id = "general",
                title = context.getString(R.string.general),
                subtitle = state.generalSummary.ifBlank { null },
                iconRes = R.drawable.ic_settings,
                hue = 145f,
                fullWidth = false,
                minHeight = 150,
            ),
            BentoCardSpec(
                id = "processing",
                title = context.getString(R.string.processing),
                subtitle = state.processingSummary.ifBlank { null },
                iconRes = R.drawable.baseline_star_half_24,
                hue = 20f,
                fullWidth = false,
                minHeight = 150,
            ),
            BentoCardSpec(
                id = "updating",
                title = context.getString(R.string.updating),
                subtitle = state.updatingSummary.ifBlank { null },
                iconRes = R.drawable.ic_update,
                hue = 320f,
                fullWidth = false,
                minHeight = 150,
            ),
            BentoCardSpec(
                id = "advanced",
                title = context.getString(R.string.advanced),
                subtitle = state.advancedSummary.ifBlank { null },
                iconRes = R.drawable.baseline_settings_suggest_24,
                hue = 220f,
                fullWidth = false,
                minHeight = 150,
            ),
            BentoCardSpec(
                id = "backup_restore",
                title = context.getString(R.string.backup_restore),
                subtitle = context.getString(R.string.automatic_backup),
                iconRes = R.drawable.baseline_save_alt_24,
                hue = 170f,
                fullWidth = false,
                minHeight = 150,
            ),
            BentoCardSpec(
                id = "about",
                title = context.getString(R.string.about),
                subtitle = "${context.getString(R.string.package_name)}: ${state.packageName}",
                iconRes = R.drawable.ic_info,
                hue = 280f,
                fullWidth = true,
                minHeight = 130,
            ),
        )
    }

    val savedOrder = prefs.getString("settings_bento_order", null)
    var currentCards by remember(allCardSpecs) {
        mutableStateOf(orderedCards(allCardSpecs, savedOrder))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding(),
    ) {
        BentoGrid(
            cards = currentCards,
            onCardClick = { card ->
                when (card.id) {
                    "look_and_feel" -> onAppearanceClick()
                    "downloads" -> onDownloadingClick()
                    "player" -> onPlayerClick()
                    "folders" -> onFoldersClick()
                    "general" -> onGeneralClick()
                    "processing" -> onProcessingClick()
                    "updating" -> onUpdatingClick()
                    "advanced" -> onAdvancedClick()
                    "backup_restore" -> onBackupRestoreClick()
                    "about" -> onAboutClick()
                }
            },
            onCardLongClick = {
                showReorderSheet = true
            },
            header = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                ) {
                    Surface(
                        onClick = onSearchClick,
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_search),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = stringResource(R.string.search_settings_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.drag_to_reorder),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                }
            },
            footer = {
                Spacer(Modifier.height(24.dp))
            }
        )
    }

    if (showReorderSheet) {
        BentoReorderSheet(
            cards = currentCards,
            onMove = { fromIndex, toIndex ->
                if (fromIndex in currentCards.indices && toIndex in currentCards.indices) {
                    val updated = currentCards.toMutableList().apply {
                        add(toIndex, removeAt(fromIndex))
                    }
                    currentCards = updated
                    prefs.edit().putString(
                        "settings_bento_order",
                        updated.joinToString(",") { it.id }
                    ).apply()
                }
            },
            onDismiss = { showReorderSheet = false }
        )
    }
}
