package com.deniscerri.ytdl.cb.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Color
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
 * Minimalist Calm Canvas Private New Tab Home screen (Option A):
 * - Open, borderless Material 3 Expressive surface with generous breathing room — zero heavy
 *   boxes, zero alarming VPN warning banners, zero external fetches, zero browsing history.
 * - Centered brand mark & title.
 * - Single compact interactive pill row (`VPN On/Off`, `RAM Only/Encrypted`, `Add-ons`).
 * - Centered encrypted Pinned Sites (clean `+ Pin a site` pill when empty, balanced 4-column
 *   monogram speed-dial grid when populated).
 */
@OptIn(ExperimentalFoundationApi::class)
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
    onOpenStorageSettings: () -> Unit,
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
            .padding(horizontal = 22.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(if (bookmarks.isEmpty()) 56.dp else 28.dp))

        // 1. Calm Centered Brand Emblem & Title
        Surface(
            shape = CircleShape,
            color = cs.primaryContainer,
            modifier = Modifier.size(60.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_cb_browser),
                    contentDescription = null,
                    tint = cs.onPrimaryContainer,
                    modifier = Modifier.size(30.dp),
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        Text(
            text = "Confidential Browser",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = cs.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(Modifier.height(4.dp))

        Text(
            text = "Private RAM · ${searchEngine.displayName}",
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(Modifier.height(22.dp))

        // 2. Compact Single-Row Interactive Status Pill Strip (never wraps awkwardly)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            CalmStatusPill(
                label = if (vpnActive) "VPN On" else "VPN Off",
                dotColor = if (vpnActive) Color(0xFF2E9E5B) else cs.error.copy(alpha = 0.85f),
                highlighted = vpnActive,
                onClick = onOpenVpnGate,
            )
            CalmStatusPill(
                label = if (storageMode == CbStorageMode.EPHEMERAL) "RAM Only" else "Encrypted",
                highlighted = false,
                onClick = onOpenStorageSettings,
            )
            CalmStatusPill(
                label = when (enabledExtensionCount) {
                    0 -> "Add-ons"
                    1 -> "1 Add-on"
                    else -> "$enabledExtensionCount Add-ons"
                },
                highlighted = enabledExtensionCount > 0,
                onClick = onOpenExtensions,
            )
        }

        Spacer(Modifier.height(36.dp))

        // 3. Pinned Sites: neat centered pill when empty, balanced 4-column speed dial when populated
        if (bookmarks.isEmpty()) {
            Surface(
                shape = CircleShape,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.65f)),
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable { showPinDialog = true },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "+",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.primary,
                    )
                    Text(
                        text = "Pin a site",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurface,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Pinned sites are AES-256 encrypted locally",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant.copy(alpha = 0.72f),
                textAlign = TextAlign.Center,
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Pinned sites",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = cs.onSurface,
                )
                Text(
                    text = "Long-press to remove",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(14.dp))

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
                                                .size(52.dp)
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
                                                modifier = Modifier.size(19.dp),
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(
                                                        painter = painterResource(R.drawable.ic_cb_fire),
                                                        contentDescription = "Fireproof",
                                                        tint = cs.onTertiaryContainer,
                                                        modifier = Modifier.size(10.dp),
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
                                        color = cs.surfaceContainerLow,
                                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
                                        modifier = Modifier.size(52.dp),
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
        }

        Spacer(Modifier.height(24.dp))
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
                    shape = CircleShape,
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
private fun CalmStatusPill(
    label: String,
    dotColor: Color? = null,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = if (highlighted) cs.secondaryContainer.copy(alpha = 0.8f) else cs.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (highlighted) cs.primary.copy(alpha = 0.25f) else cs.outlineVariant.copy(alpha = 0.55f),
        ),
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 12.sp,
                    fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (highlighted) cs.onSecondaryContainer else cs.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

private fun speedDialHue(host: String): Float {
    if (host.isBlank()) return 220f
    val hues = floatArrayOf(195f, 250f, 155f, 295f, 25f, 125f, 335f, 48f)
    return hues[abs(host.hashCode()) % hues.size]
}
