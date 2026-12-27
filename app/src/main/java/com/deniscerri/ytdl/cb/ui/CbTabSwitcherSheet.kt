package com.deniscerri.ytdl.cb.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbDomainMatcher
import com.deniscerri.ytdl.cb.CbTabViewStyle
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.settings.bento.bentoColors
import kotlin.math.abs

/**
 * Material 3 Expressive Private Tab Switcher supporting:
 * - Privacy Cards mode (Default): rich 2-column Bento-tinted cards with zero page screenshots,
 *   minimal RAM, and zero shoulder-surfing exposure.
 * - Visual Thumbnails mode (Opt-in): downscaled RAM-only bitmaps erased on Lock/Fire.
 */
@Composable
fun CbTabSwitcherSheet(
    tabs: List<CbTabUiModel>,
    activeTabId: String?,
    tabViewStyle: CbTabViewStyle,
    fireproofDomains: Set<String>,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewTab: () -> Unit,
    onBurnAll: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val gridState = rememberLazyGridState()
    val isScrolled by remember {
        derivedStateOf {
            gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 8
        }
    }
    val topBarSurface by animateColorAsState(
        targetValue = if (isScrolled) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            MaterialTheme.colorScheme.surface
        },
        label = "tab_topbar_elev",
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding(),
    ) {
        // Header with Settings-style top bar, elevate-while-scrolled surface, and icon-only Fire button
        Column {
            SettingsStyleTopBar(
                title = "Tabs (${tabs.size})",
                subtitle = if (tabViewStyle == CbTabViewStyle.PRIVACY_CARDS) {
                    "Privacy cards • Zero thumbnails"
                } else {
                    "RAM-only previews • Erased on lock"
                },
                onBack = onDismiss,
                surfaceColor = topBarSurface,
                actions = {
                    Spacer(Modifier.width(8.dp))
                    FilledTonalIconButton(
                        onClick = onBurnAll,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_cb_fire),
                            contentDescription = "Burn all tabs",
                            modifier = Modifier.size(21.dp),
                        )
                    }
                },
            )
            if (isScrolled) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }

        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(2),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(tabs, key = { it.id }) { tab ->
                val isActive = tab.id == activeTabId
                val isFireproof = CbDomainMatcher.isFireproof(tab.url, fireproofDomains)
                if (tabViewStyle == CbTabViewStyle.PRIVACY_CARDS) {
                    PrivacyTabGridCard(
                        tab = tab,
                        isActive = isActive,
                        isFireproof = isFireproof,
                        onClick = { onSelectTab(tab.id) },
                        onClose = { onCloseTab(tab.id) },
                    )
                } else {
                    VisualThumbnailTabCard(
                        tab = tab,
                        isActive = isActive,
                        isFireproof = isFireproof,
                        onClick = { onSelectTab(tab.id) },
                        onClose = { onCloseTab(tab.id) },
                    )
                }
            }
        }

        // Bottom expressively rounded New Tab action
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            Button(
                onClick = onNewTab,
                shape = RoundedCornerShape(26.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                Text("+ New Private Tab", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun PrivacyTabGridCard(
    tab: CbTabUiModel,
    isActive: Boolean,
    isFireproof: Boolean,
    onClick: () -> Unit,
    onClose: () -> Unit,
) {
    val host = CbDomainMatcher.extractHostFromUrl(tab.url)
    val displayHost = host.ifBlank { "New Private Tab" }
    val displayTitle = tab.title.takeIf { it.isNotBlank() && it != "New Tab" } ?: displayHost
    val hue = remember(host) { deterministicDomainHue(host) }
    val palette = bentoColors(hue)
    val cs = MaterialTheme.colorScheme

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = palette.container,
        contentColor = palette.onContainer,
        border = BorderStroke(
            width = if (isActive) 2.2.dp else 1.dp,
            color = if (isActive) cs.primary else palette.onContainer.copy(alpha = 0.14f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.92f)
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top bar: status badges + close button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (isActive) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = cs.primary,
                        ) {
                            Text(
                                text = "Active",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = cs.onPrimary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (isFireproof) {
                        Surface(
                            shape = CircleShape,
                            color = palette.onContainer.copy(alpha = 0.14f),
                            modifier = Modifier.size(22.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_cb_fire),
                                    contentDescription = "Fireproof",
                                    tint = palette.onContainer,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                    }
                    if (tab.detectedMedia.isNotEmpty()) {
                        Surface(
                            shape = CircleShape,
                            color = palette.onContainer.copy(alpha = 0.14f),
                            modifier = Modifier.size(22.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_download_rounded),
                                    contentDescription = "Media detected",
                                    tint = palette.onContainer,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                    }
                }
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close_rounded),
                        contentDescription = "Close tab",
                        tint = palette.onContainer.copy(alpha = 0.8f),
                        modifier = Modifier.size(17.dp),
                    )
                }
            }

            // Center privacy monogram / shield emblem (zero screenshot leakage)
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(palette.onContainer.copy(alpha = 0.13f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (host.isBlank()) {
                        Icon(
                            painter = painterResource(R.drawable.ic_cb_browser),
                            contentDescription = null,
                            tint = palette.onContainer,
                            modifier = Modifier.size(28.dp),
                        )
                    } else {
                        val monogram = host.removePrefix("www.").firstOrNull()?.uppercaseChar()?.toString() ?: "P"
                        Text(
                            text = monogram,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = palette.onContainer,
                        )
                    }
                }
            }

            // Bottom title + domain footer
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = palette.onContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (tab.isSecure) {
                        Icon(
                            painter = painterResource(R.drawable.ic_lock),
                            contentDescription = null,
                            tint = palette.onContainer.copy(alpha = 0.7f),
                            modifier = Modifier.size(11.dp),
                        )
                    }
                    Text(
                        text = displayHost,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.onContainer.copy(alpha = 0.76f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun VisualThumbnailTabCard(
    tab: CbTabUiModel,
    isActive: Boolean,
    isFireproof: Boolean,
    onClick: () -> Unit,
    onClose: () -> Unit,
) {
    val host = CbDomainMatcher.extractHostFromUrl(tab.url).ifBlank { "New Tab" }
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (isActive) 2.2.dp else 1.dp,
            color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isFireproof) {
                    Icon(
                        painter = painterResource(R.drawable.ic_cb_fire),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = tab.title.ifBlank { host },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close_rounded),
                        contentDescription = "Close tab",
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.85f)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = tab.thumbnail
                if (bmp != null && !bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_cb_browser),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
        }
    }
}

private fun deterministicDomainHue(host: String): Float {
    if (host.isBlank()) return 210f
    val palettes = floatArrayOf(195f, 250f, 155f, 295f, 25f, 125f, 335f, 48f, 220f, 175f)
    return palettes[abs(host.hashCode()) % palettes.size]
}
