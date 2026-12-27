package com.deniscerri.ytdl.ui.more

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.settings.bento.BentoCardSpec
import com.deniscerri.ytdl.ui.compose.settings.bento.BentoGrid
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil

/**
 * Stateless content for the More screen rendered as a Material 3 Expressive Bento Grid.
 *
 * Keeps the centered app logo at top, displays semantic pastel Bento tiles with distinct M3
 * morphing shape badges matching Settings, and anchors a tonal Kill App pill at bottom.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
fun MoreContent(
    state: MoreUiState,
    modifier: Modifier = Modifier,
    onTerminalClick: () -> Unit = {},
    onLogsClick: () -> Unit = {},
    onCommandTemplatesClick: () -> Unit = {},
    onDownloadsClick: () -> Unit = {},
    onDownloadQueueClick: () -> Unit = {},
    onCookiesClick: () -> Unit = {},
    onObserveSourcesClick: () -> Unit = {},
    onPrivateVaultClick: () -> Unit = {},
    onConfidentialBrowserClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onTerminateClick: () -> Unit = {},
    onTerminateLongClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    val bentoCards = remember(state, context) {
        buildList {
            add(
                BentoCardSpec(
                    id = "settings",
                    title = context.getString(R.string.settings),
                    subtitle = "${context.getString(R.string.look_and_feel)}, ${context.getString(R.string.downloads)}, ${context.getString(R.string.processing)}",
                    iconRes = R.drawable.ic_settings,
                    hue = 250f,
                    shape = MaterialShapes.Cookie9Sided,
                    fullWidth = true,
                    minHeight = 148,
                )
            )
            if (state.showPrivateVault) {
                add(
                    BentoCardSpec(
                        id = "vault",
                        title = context.getString(R.string.private_vault),
                        subtitle = "Encrypted media & downloads",
                        iconRes = R.drawable.ic_lock,
                        hue = 155f,
                        shape = MaterialShapes.Clover4Leaf,
                        fullWidth = true,
                        minHeight = 132,
                    )
                )
            }
            if (state.showConfidentialBrowser) {
                add(
                    BentoCardSpec(
                        id = "confidential_browser",
                        title = context.getString(R.string.confidential_browser),
                        subtitle = "Private RAM browser • Fire burn",
                        iconRes = R.drawable.ic_cb_browser,
                        hue = 192f,
                        shape = MaterialShapes.Gem,
                        fullWidth = true,
                        minHeight = 132,
                    )
                )
            }
            add(
                BentoCardSpec(
                    id = "cookies",
                    title = context.getString(R.string.cookies),
                    iconRes = R.drawable.baseline_cookie_24,
                    hue = 45f,
                    shape = MaterialShapes.Sunny,
                    fullWidth = !state.showTerminal,
                    minHeight = 146,
                    statusHealthy = state.youtubeCookieHealthy,
                )
            )
            if (state.showTerminal) {
                add(
                    BentoCardSpec(
                        id = "terminal",
                        title = context.getString(R.string.terminal),
                        iconRes = R.drawable.ic_terminal,
                        hue = 200f,
                        shape = MaterialShapes.SoftBurst,
                        fullWidth = false,
                        minHeight = 146,
                    )
                )
            }
            add(
                BentoCardSpec(
                    id = "command_templates",
                    title = context.getString(R.string.command_templates),
                    iconRes = R.drawable.ic_code,
                    hue = 295f,
                    shape = MaterialShapes.Cookie6Sided,
                    fullWidth = true,
                    minHeight = 140,
                )
            )
            if (state.showDownloads) {
                add(
                    BentoCardSpec(
                        id = "downloads",
                        title = context.getString(R.string.downloads),
                        iconRes = R.drawable.ic_downloads,
                        hue = 225f,
                        shape = MaterialShapes.Flower,
                        fullWidth = !state.showDownloadQueue,
                        minHeight = 140,
                    )
                )
            }
            if (state.showDownloadQueue) {
                add(
                    BentoCardSpec(
                        id = "download_queue",
                        title = context.getString(R.string.download_queue),
                        iconRes = R.drawable.baseline_downloading_24,
                        hue = 180f,
                        shape = MaterialShapes.Clover8Leaf,
                        fullWidth = !state.showDownloads,
                        minHeight = 140,
                    )
                )
            }
            add(
                BentoCardSpec(
                    id = "observe_sources",
                    title = context.getString(R.string.observe_sources),
                    iconRes = R.drawable.baseline_calendar_month_24,
                    hue = 125f,
                    shape = MaterialShapes.SoftBurst,
                    fullWidth = false,
                    minHeight = 146,
                )
            )
            add(
                BentoCardSpec(
                    id = "logs",
                    title = context.getString(R.string.logs),
                    iconRes = R.drawable.ic_baseline_file_open_24,
                    hue = 345f,
                    shape = MaterialShapes.Pentagon,
                    fullWidth = false,
                    minHeight = 146,
                )
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        BentoGrid(
            cards = bentoCards,
            contentPadding = PaddingValues(
                start = 14.dp,
                end = 14.dp,
                top = statusBarTop + 12.dp,
                bottom = 110.dp,
            ),
            onCardClick = { card ->
                when (card.id) {
                    "settings" -> onSettingsClick()
                    "vault" -> onPrivateVaultClick()
                    "confidential_browser" -> onConfidentialBrowserClick()
                    "cookies" -> onCookiesClick()
                    "terminal" -> onTerminalClick()
                    "command_templates" -> onCommandTemplatesClick()
                    "downloads" -> onDownloadsClick()
                    "download_queue" -> onDownloadQueueClick()
                    "observe_sources" -> onObserveSourcesClick()
                    "logs" -> onLogsClick()
                }
            },
            onCardLongClick = { card ->
                when (card.id) {
                    "settings" -> onSettingsClick()
                    "vault" -> onPrivateVaultClick()
                    "confidential_browser" -> onConfidentialBrowserClick()
                    "cookies" -> onCookiesClick()
                    "terminal" -> onTerminalClick()
                    "command_templates" -> onCommandTemplatesClick()
                    "downloads" -> onDownloadsClick()
                    "download_queue" -> onDownloadQueueClick()
                    "observe_sources" -> onObserveSourcesClick()
                    "logs" -> onLogsClick()
                }
            },
            header = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_app_icon),
                        contentDescription = stringResource(R.string.app_name),
                        colorFilter = if (state.appIconTintPrimary) {
                            ColorFilter.tint(MaterialTheme.colorScheme.primary)
                        } else null,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.more),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            },
            footer = {
                val killInteraction = remember { MutableInteractionSource() }
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .bouncyPressScale(killInteraction, reduceMotion = config.reduceMotion),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(28.dp))
                            .combinedClickable(
                                interactionSource = killInteraction,
                                indication = ripple(bounded = true),
                                onClick = {
                                    HapticUtil.performTabSelect(context, view)
                                    onTerminateClick()
                                },
                                onLongClick = {
                                    HapticUtil.performToggle(context, view)
                                    onTerminateLongClick()
                                },
                            )
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_power),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.kill_app),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            },
        )
    }
}
