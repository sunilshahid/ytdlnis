package com.deniscerri.ytdl.cb.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbBookmarkEntry
import com.deniscerri.ytdl.cb.CbDomainMatcher
import com.deniscerri.ytdl.cb.CbSearchEngine
import com.deniscerri.ytdl.cb.CbStorageMode
import com.deniscerri.ytdl.ui.compose.settings.bento.bentoColors
import kotlin.math.abs

/**
 * Polished Material 3 Expressive Private New Tab Home screen:
 * - Zero external network fetches, zero ad tiles, zero browsing history.
 * - Live Privacy Shield Status Hero Card (VPN state, RAM mode, active extensions).
 * - 4-column Encrypted Speed-Dial / Pinned Sites grid with instant + Pin dialog.
 * - Quick tappable settings pill at the bottom.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun CbNewTabHome(
    vpnActive: Boolean,
    storageMode: CbStorageMode,
    searchEngine: CbSearchEngine,
    bookmarks: List<CbBookmarkEntry>,
    fireproofDomains: Set<String>,
    enabledExtensionCount: Int,
    onNavigateUrl: (String) -> Unit,
    onOpenVpnGate: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenExtensions: () -> Unit,
    onAddPinnedSite: (title: String, url: String) -> Unit,
    onRemoveBookmark: (id: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showPinDialog by remember { mutableStateOf(false) }
    var bookmarkToRemove by remember { mutableStateOf<CbBookmarkEntry?>(null) }
    val cs = MaterialTheme.colorScheme

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(cs.surface)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(8.dp))

        // 1. Privacy Shield Hero Card
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = cs.surfaceContainerLow,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .background(cs.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_cb_browser),
                            contentDescription = null,
                            tint = cs.onPrimaryContainer,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Confidential Browser",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Private RAM session • ${searchEngine.displayName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Live VPN Status Banner inside Hero Card (clean single-line hierarchy, zero truncation)
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (vpnActive) {
                        cs.primaryContainer.copy(alpha = 0.65f)
                    } else {
                        cs.errorContainer.copy(alpha = 0.45f)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(onClick = onOpenVpnGate),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_cb_shield_vpn),
                            contentDescription = null,
                            tint = if (vpnActive) cs.primary else cs.error,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (vpnActive) "VPN Active" else "VPN Off",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (vpnActive) cs.onPrimaryContainer else cs.onErrorContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (vpnActive) "Encrypted tunnel active" else "Proton / Windscribe",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (vpnActive) cs.onPrimaryContainer.copy(alpha = 0.78f)
                                else cs.onErrorContainer.copy(alpha = 0.8f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!vpnActive) {
                            Spacer(Modifier.width(10.dp))
                            FilledTonalButton(
                                onClick = onOpenVpnGate,
                                shape = RoundedCornerShape(50),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                modifier = Modifier.height(36.dp),
                            ) {
                                Text(
                                    text = "Connect",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Compact inline privacy status pills
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HomeStatusPill(
                        label = if (storageMode == CbStorageMode.EPHEMERAL) "Pure RAM" else "Encrypted Vault",
                        onClick = onOpenSettings,
                    )
                    HomeStatusPill(label = "WebRTC Off")
                    HomeStatusPill(label = "ETP Strict")
                    HomeStatusPill(
                        label = if (enabledExtensionCount > 0) {
                            "$enabledExtensionCount Extension${if (enabledExtensionCount > 1) "s" else ""}"
                        } else {
                            "Add Extensions"
                        },
                        highlighted = enabledExtensionCount > 0,
                        onClick = onOpenExtensions,
                    )
                }
            }
        }

        Spacer(Modifier.height(22.dp))

        // 2. 4-Column Encrypted Speed Dial / Pinned Sites Grid
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Pinned & Bookmarks",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = cs.onSurface,
            )
            Text(
                text = if (bookmarks.isEmpty()) "Encrypted locally" else "Long-press to remove",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(12.dp))

        val gridSlots: List<CbBookmarkEntry?> = bookmarks + listOf(null)
        val rows = gridSlots.chunked(4)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            rows.forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rowItems.forEach { entry ->
                        if (entry != null) {
                            val host = CbDomainMatcher.extractHostFromUrl(entry.url)
                            val isFp = CbDomainMatcher.isFireproof(entry.url, fireproofDomains)
                            val tileColors = bentoColors(speedDialHue(host))
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(18.dp))
                                    .combinedClickable(
                                        onClick = { onNavigateUrl(entry.url) },
                                        onLongClick = { bookmarkToRemove = entry },
                                    )
                                    .padding(vertical = 6.dp, horizontal = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(contentAlignment = Alignment.TopEnd) {
                                    Box(
                                        modifier = Modifier
                                            .size(54.dp)
                                            .clip(CircleShape)
                                            .background(tileColors.container),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        val letter = (entry.title.ifBlank { host.removePrefix("www.") })
                                            .firstOrNull()?.uppercaseChar()?.toString() ?: "S"
                                        Text(
                                            text = letter,
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = tileColors.onContainer,
                                        )
                                    }
                                    if (isFp) {
                                        Surface(
                                            shape = CircleShape,
                                            color = cs.tertiaryContainer,
                                            border = BorderStroke(1.5.dp, cs.surface),
                                            modifier = Modifier.size(20.dp),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_cb_fire),
                                                    contentDescription = "Fireproof",
                                                    tint = cs.onTertiaryContainer,
                                                    modifier = Modifier.size(11.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = entry.title.ifBlank { host.removePrefix("www.") },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        } else {
                            // + Pin Site button
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable { showPinDialog = true }
                                    .padding(vertical = 6.dp, horizontal = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = cs.surfaceContainerHigh,
                                    border = BorderStroke(1.dp, cs.outlineVariant),
                                    modifier = Modifier.size(54.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = "+",
                                            style = MaterialTheme.typography.headlineSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = cs.primary,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "Pin site",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                    repeat(4 - rowItems.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        Spacer(Modifier.height(26.dp))

        // 3. Subtle Quick Settings pill
        Surface(
            shape = RoundedCornerShape(50),
            color = cs.surfaceContainerHigh.copy(alpha = 0.75f),
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onOpenSettings),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_settings),
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "${searchEngine.displayName} • Settings",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }

    if (showPinDialog) {
        var titleInput by remember { mutableStateOf("") }
        var urlInput by remember { mutableStateOf("") }
        var errMsg by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            title = { Text("Pin Encrypted Site", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        label = { Text("Label (optional)") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it; errMsg = null },
                        label = { Text("Website URL") },
                        placeholder = { Text("https://example.com") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!errMsg.isNullOrBlank()) {
                        Text(
                            text = errMsg!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val raw = urlInput.trim()
                        val normalized = when {
                            raw.startsWith("https://", ignoreCase = true) ||
                                raw.startsWith("http://", ignoreCase = true) -> raw
                            raw.contains('.') && !raw.contains(' ') -> "https://$raw"
                            else -> ""
                        }
                        if (normalized.isEmpty()) {
                            errMsg = "Enter a valid website domain or URL."
                        } else {
                            val label = titleInput.trim().ifBlank {
                                CbDomainMatcher.extractHostFromUrl(normalized).removePrefix("www.")
                            }
                            onAddPinnedSite(label, normalized)
                            showPinDialog = false
                        }
                    },
                    shape = RoundedCornerShape(50),
                ) {
                    Text("Pin")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPinDialog = false }) { Text("Cancel") }
            },
        )
    }

    val removing = bookmarkToRemove
    if (removing != null) {
        AlertDialog(
            onDismissRequest = { bookmarkToRemove = null },
            title = { Text("Remove pinned site?") },
            text = { Text("Remove \"${removing.title.ifBlank { removing.url }}\" from encrypted bookmarks?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRemoveBookmark(removing.id)
                        bookmarkToRemove = null
                    },
                ) {
                    Text("Remove", color = cs.error, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { bookmarkToRemove = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun HomeStatusPill(
    label: String,
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(50),
        color = if (highlighted) cs.secondaryContainer else cs.surfaceContainerHigh,
        border = BorderStroke(
            width = 1.dp,
            color = if (highlighted) cs.primary.copy(alpha = 0.35f) else cs.outlineVariant.copy(alpha = 0.45f),
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (highlighted) cs.onSecondaryContainer else cs.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
        )
    }
}

private fun speedDialHue(host: String): Float {
    if (host.isBlank()) return 220f
    val hues = floatArrayOf(195f, 250f, 155f, 295f, 25f, 125f, 335f, 48f)
    return hues[abs(host.hashCode()) % hues.size]
}
