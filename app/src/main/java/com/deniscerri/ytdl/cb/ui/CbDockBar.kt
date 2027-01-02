package com.deniscerri.ytdl.cb.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbDomainMatcher
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil

/**
 * DuckDuckGo-inspired Material 3 Expressive single-row Confidential Browser dock.
 *
 * Layout:
 * `( 🔒  example.com/watch…   ⬇ )  🔥  [ 2 ]  ☰`
 * - Download sits inside the right slot of the URL pill (hidden on blank tab; glowing accent + count
 *   badge when video/media is detected; swaps to `✕` clear while editing URL).
 * - External icons smoothly collapse while typing so URL input gets 100% width.
 * - Supports both Bottom and Top placement seamlessly.
 */
@Composable
fun CbDockBar(
    activeTab: CbTabUiModel,
    tabCount: Int,
    vpnActive: Boolean,
    isCurrentSiteFireproof: Boolean,
    isCurrentSiteBookmarked: Boolean,
    isTopDock: Boolean,
    onSubmitUrl: (String) -> Unit,
    onDownloadClick: () -> Unit,
    onFireClick: () -> Unit,
    onTabsClick: () -> Unit,
    onBackClick: () -> Unit,
    onForwardClick: () -> Unit,
    onReloadOrStopClick: () -> Unit,
    onToggleDesktopSite: () -> Unit,
    onToggleFireproof: () -> Unit,
    onToggleBookmark: () -> Unit,
    onCopyUrl: () -> Unit,
    onOpenVpnGate: () -> Unit,
    onOpenSettings: () -> Unit,
    onLockClick: () -> Unit,
    modifier: Modifier = Modifier,
    downloadableCount: Int = activeTab.detectedMedia.size,
    topQualityBadge: String? = null,
    hasDrmOnly: Boolean = false,
    isRefreshMode: Boolean = false,
) {
    var isEditing by remember { mutableStateOf(false) }
    var draftField by remember { mutableStateOf(TextFieldValue("")) }
    var menuExpanded by remember { mutableStateOf(false) }

    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(isEditing) {
        if (isEditing) {
            val initialText = if (activeTab.isBlank || activeTab.url.startsWith("moz-extension://", ignoreCase = true)) {
                ""
            } else {
                activeTab.url
            }
            draftField = TextFieldValue(
                text = initialText,
                selection = TextRange(initialText.length),
            )
            runCatching { focusRequester.requestFocus() }
        }
    }

    val hostLabel = remember(activeTab.url, activeTab.title) {
        if (activeTab.url.startsWith("moz-extension://", ignoreCase = true)) {
            activeTab.title.takeIf { it.isNotBlank() && it != "New Tab" } ?: "Extension Options"
        } else {
            CbDomainMatcher.extractHostFromUrl(activeTab.url).ifBlank { activeTab.url }
        }
    }
    val canDownload = !activeTab.isBlank && activeTab.url.startsWith("http")

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 2.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (!isTopDock && activeTab.isLoading) {
                LinearProgressIndicator(
                    progress = { (activeTab.progress.coerceIn(5, 100)) / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Rounded DDG-style URL / Search Pill
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(
                        width = if (isEditing) 1.5.dp else 1.dp,
                        color = if (isEditing) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                        },
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 6.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Left slot inside pill: Back while editing, VPN shield / lock on page, Search on blank tab
                        IconButton(
                            onClick = {
                                if (isEditing) {
                                    isEditing = false
                                    focusManager.clearFocus()
                                } else {
                                    isEditing = true
                                }
                            },
                            modifier = Modifier.size(34.dp),
                        ) {
                            val leftIconRes = when {
                                isEditing -> R.drawable.ic_back
                                activeTab.isBlank -> R.drawable.ic_search_rounded
                                vpnActive -> R.drawable.ic_cb_shield_vpn
                                activeTab.isSecure -> R.drawable.ic_lock
                                else -> R.drawable.ic_info
                            }
                            val leftTint = when {
                                isEditing -> MaterialTheme.colorScheme.onSurface
                                vpnActive && !activeTab.isBlank -> MaterialTheme.colorScheme.primary
                                isCurrentSiteFireproof && !activeTab.isBlank -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Icon(
                                painter = painterResource(leftIconRes),
                                contentDescription = if (isEditing) "Cancel editing" else "Address bar",
                                tint = leftTint,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        // Center URL / Search text
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp)
                                .clickable(enabled = !isEditing) { isEditing = true },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (isEditing) {
                                BasicTextField(
                                    value = draftField,
                                    onValueChange = { draftField = it },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        imeAction = ImeAction.Go,
                                        autoCorrectEnabled = false,
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onGo = {
                                            val q = draftField.text.trim()
                                            isEditing = false
                                            focusManager.clearFocus()
                                            if (q.isNotEmpty()) onSubmitUrl(q)
                                        },
                                    ),
                                    decorationBox = { inner ->
                                        if (draftField.text.isEmpty()) {
                                            Text(
                                                text = "Search or enter URL",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                            )
                                        }
                                        inner()
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(focusRequester),
                                )
                            } else {
                                Text(
                                    text = if (activeTab.isBlank) "Search or enter URL" else hostLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (activeTab.isBlank) FontWeight.Normal else FontWeight.Medium,
                                    color = if (activeTab.isBlank) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        // Right slot inside pill (DDG AI button spot):
                        // - While typing: Clear `✕`
                        // - On webpage: Download `⬇` (glowing accent pill + count badge when media detected)
                        if (isEditing) {
                            if (draftField.text.isNotEmpty()) {
                                IconButton(
                                    onClick = { draftField = TextFieldValue("") },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_close_rounded),
                                        contentDescription = "Clear URL",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        } else if (canDownload) {
                            CbGlowingDownloadPill(
                                downloadableCount = downloadableCount,
                                topQualityBadge = topQualityBadge,
                                hasDrmOnly = hasDrmOnly,
                                isRefreshMode = isRefreshMode,
                                onClick = onDownloadClick,
                            )
                        }
                    }
                }

                // External 3 compact icons (collapse smoothly while editing URL)
                AnimatedVisibility(visible = !isEditing) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        // 🔥 Fire Button
                        IconButton(
                            onClick = onFireClick,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_cb_fire),
                                contentDescription = "Burn session",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(21.dp),
                            )
                        }

                        // [ N ] Tab Switcher Button
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onTabsClick),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                border = BorderStroke(1.8.dp, MaterialTheme.colorScheme.onSurfaceVariant),
                                modifier = Modifier.size(22.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = if (tabCount > 99) "∞" else tabCount.toString(),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }

                        // ☰ Overflow Menu
                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_menu),
                                    contentDescription = "Browser menu",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(21.dp),
                                )
                            }

                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                // Top navigation strip inside menu (Back / Forward / Reload)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    IconButton(
                                        onClick = { menuExpanded = false; onBackClick() },
                                        enabled = activeTab.canGoBack,
                                    ) {
                                        Icon(painterResource(R.drawable.ic_back), contentDescription = "Back", modifier = Modifier.size(20.dp))
                                    }
                                    IconButton(
                                        onClick = { menuExpanded = false; onForwardClick() },
                                        enabled = activeTab.canGoForward,
                                    ) {
                                        Icon(painterResource(R.drawable.outline_arrow_forward_24), contentDescription = "Forward", modifier = Modifier.size(20.dp))
                                    }
                                    IconButton(
                                        onClick = { menuExpanded = false; onReloadOrStopClick() },
                                        enabled = !activeTab.isBlank,
                                    ) {
                                        Icon(
                                            painterResource(if (activeTab.isLoading) R.drawable.ic_close_rounded else R.drawable.ic_refresh_rounded),
                                            contentDescription = if (activeTab.isLoading) "Stop" else "Reload",
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                HorizontalDivider()

                                if (canDownload) {
                                    DropdownMenuItem(
                                        text = { Text("Download Page / Video") },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_download_rounded), null, Modifier.size(18.dp)) },
                                        onClick = { menuExpanded = false; onDownloadClick() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (isCurrentSiteFireproof) "Remove Fireproof" else "Fireproof This Site") },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_cb_fire), null, Modifier.size(18.dp)) },
                                        onClick = { menuExpanded = false; onToggleFireproof() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (isCurrentSiteBookmarked) "Remove Bookmark" else "Add Encrypted Bookmark") },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_cb_bookmark), null, Modifier.size(18.dp)) },
                                        onClick = { menuExpanded = false; onToggleBookmark() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (activeTab.desktopMode) "Mobile Site" else "Desktop Site") },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_cb_browser), null, Modifier.size(18.dp)) },
                                        onClick = { menuExpanded = false; onToggleDesktopSite() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Copy URL (Auto-Clears)") },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_link), null, Modifier.size(18.dp)) },
                                        onClick = { menuExpanded = false; onCopyUrl() },
                                    )
                                    HorizontalDivider()
                                }

                                DropdownMenuItem(
                                    text = { Text(if (vpnActive) "VPN Active" else "Connect VPN…") },
                                    leadingIcon = {
                                        Icon(
                                            painterResource(R.drawable.ic_cb_shield_vpn),
                                            null,
                                            Modifier.size(18.dp),
                                            tint = if (vpnActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    onClick = { menuExpanded = false; onOpenVpnGate() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Settings") },
                                    leadingIcon = { Icon(painterResource(R.drawable.ic_settings), null, Modifier.size(18.dp)) },
                                    onClick = { menuExpanded = false; onOpenSettings() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Lock Browser") },
                                    leadingIcon = { Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(18.dp)) },
                                    onClick = { menuExpanded = false; onLockClick() },
                                )
                            }
                        }
                    }
                }
            }

            if (isTopDock && activeTab.isLoading) {
                LinearProgressIndicator(
                    progress = { (activeTab.progress.coerceIn(5, 100)) / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp),
                )
            }
        }
    }
}

/**
 * Expressive Vortex/IDM searchbar Download button:
 * - Idle: subtle translucent circle.
 * - Ready (downloadable streams detected): breathing radial halo + glowing border + badge +
 *   one-shot spring pop & haptic tick on first stream detection (respects `reduceMotion`).
 * - DRM-only: muted amber lock indicator.
 * - Refresh Expired Link mode: pulsing tertiary/teal halo with refresh icon.
 */
@Composable
private fun CbGlowingDownloadPill(
    downloadableCount: Int,
    topQualityBadge: String?,
    hasDrmOnly: Boolean,
    isRefreshMode: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val isDark = cs.surface.luminance() < 0.5f
    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = themeConfig.reduceMotion

    val isReady = downloadableCount > 0
    val isGlowing = isReady || isRefreshMode
    val isDrmLocked = !isReady && !isRefreshMode && hasDrmOnly

    val pulseScale = remember { Animatable(1f) }
    var previousReadyCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(downloadableCount) {
        if (previousReadyCount == 0 && downloadableCount > 0) {
            HapticUtil.performTabSelect(context, view)
            if (!reduceMotion) {
                pulseScale.snapTo(1f)
                pulseScale.animateTo(
                    targetValue = 1.12f,
                    animationSpec = spring(dampingRatio = 0.45f, stiffness = 420f),
                )
                pulseScale.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(dampingRatio = 0.60f, stiffness = 420f),
                )
            }
        }
        previousReadyCount = downloadableCount
    }

    val glowPhase = if (isGlowing && !reduceMotion) {
        val infiniteTransition = rememberInfiniteTransition(label = "cb_download_glow")
        val animated by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "cb_download_glow_phase",
        )
        animated
    } else if (isGlowing) {
        0.75f
    } else {
        0f
    }

    val glowTint = if (isRefreshMode) cs.tertiary else cs.primary
    val haloAlpha = if (isGlowing) 0.18f + (0.37f * glowPhase) else 0f
    val borderAlpha = if (isGlowing) 0.45f + (0.50f * glowPhase) else 0f

    val drmBg = if (isDark) Color(0xFF452D00) else Color(0xFFFFECB3)
    val drmFg = if (isDark) Color(0xFFFFD54F) else Color(0xFF6B4200)
    val drmBorder = if (isDark) Color(0xFFFFB74D).copy(alpha = 0.55f) else Color(0xFFD98200).copy(alpha = 0.50f)

    val containerColor = when {
        isRefreshMode -> cs.tertiaryContainer
        isReady -> cs.primaryContainer
        isDrmLocked -> drmBg
        else -> cs.surfaceContainerHighest.copy(alpha = 0.72f)
    }
    val contentColor = when {
        isRefreshMode -> cs.onTertiaryContainer
        isReady -> cs.onPrimaryContainer
        isDrmLocked -> drmFg
        else -> cs.onSurfaceVariant
    }
    val pillBorder = when {
        isGlowing -> BorderStroke(1.25.dp, glowTint.copy(alpha = borderAlpha))
        isDrmLocked -> BorderStroke(1.dp, drmBorder)
        else -> null
    }

    val badgeText = when {
        isRefreshMode -> null
        !topQualityBadge.isNullOrBlank() && isReady -> topQualityBadge
        downloadableCount > 1 -> downloadableCount.toString()
        else -> null
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .graphicsLayer {
                scaleX = pulseScale.value
                scaleY = pulseScale.value
            }
            .drawBehind {
                if (haloAlpha > 0.01f) {
                    val radius = (size.maxDimension * 0.78f).coerceAtLeast(18.dp.toPx())
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.0f to glowTint.copy(alpha = haloAlpha),
                            0.65f to glowTint.copy(alpha = haloAlpha * 0.35f),
                            1.0f to Color.Transparent,
                            center = center,
                            radius = radius,
                        ),
                        radius = radius,
                        center = center,
                    )
                }
            },
    ) {
        Surface(
            shape = CircleShape,
            color = containerColor,
            border = pillBorder,
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onClick),
        ) {
            Row(
                modifier = Modifier.padding(
                    horizontal = if (badgeText != null) 9.dp else 7.dp,
                    vertical = 6.dp,
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                val iconRes = when {
                    isRefreshMode -> R.drawable.ic_refresh_rounded
                    isDrmLocked -> R.drawable.ic_lock
                    else -> R.drawable.ic_download_rounded
                }
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = when {
                        isRefreshMode -> "Refresh download link"
                        isDrmLocked -> "DRM protected stream"
                        else -> "Download media"
                    },
                    tint = contentColor,
                    modifier = Modifier.size(17.dp),
                )
                if (badgeText != null) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = contentColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
