package com.deniscerri.ytdl.cb.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbDomainMatcher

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
    val hasDetectedMedia = activeTab.detectedMedia.isNotEmpty()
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
                            Surface(
                                shape = CircleShape,
                                color = if (hasDetectedMedia) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f)
                                },
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable(onClick = onDownloadClick),
                            ) {
                                Row(
                                    modifier = Modifier.padding(
                                        horizontal = if (hasDetectedMedia) 9.dp else 7.dp,
                                        vertical = 6.dp,
                                    ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_download_rounded),
                                        contentDescription = "Download media",
                                        tint = if (hasDetectedMedia) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(17.dp),
                                    )
                                    if (activeTab.detectedMedia.size > 1) {
                                        Text(
                                            text = activeTab.detectedMedia.size.toString(),
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                            ),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                    }
                                }
                            }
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
