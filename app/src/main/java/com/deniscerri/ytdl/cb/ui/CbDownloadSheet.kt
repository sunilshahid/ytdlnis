package com.deniscerri.ytdl.cb.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbDomainMatcher
import com.deniscerri.ytdl.cb.CbDownloadDestination
import com.deniscerri.ytdl.cb.CbEncryptedSettings

data class CbDownloadSubmission(
    val targetUrl: String,
    val pageUrl: String,
    val title: String,
    val destination: CbDownloadDestination,
    val quality: Int,
    val audioOnly: Boolean,
    val container: String,
    val useTabCookies: Boolean,
    val isDirectStream: Boolean,
    val openFullDownloader: Boolean = false,
)

/**
 * Material 3 Expressive Confidential Download Sheet:
 * - Zero Room DB / zero Picasso disk cache leaks when saving to Private Vault.
 * - Starts compact (Destination, Quality, Source picker for detected HLS/DASH/MP4 streams, RAM cookies)
 *   with an expandable "Advanced options" drawer (Container, Custom Title).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CbDownloadSheet(
    pageUrl: String,
    pageTitle: String,
    detectedMedia: List<CbDetectedMedia>,
    preselectedDirectUrl: String?,
    settings: CbEncryptedSettings,
    privateVaultInitialized: Boolean,
    onSubmit: (CbDownloadSubmission) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    var destination by remember(privateVaultInitialized, settings.downloadDestination) {
        mutableStateOf(
            if (settings.downloadDestination == CbDownloadDestination.PRIVATE_VAULT && privateVaultInitialized) {
                CbDownloadDestination.PRIVATE_VAULT
            } else {
                CbDownloadDestination.REGULAR_DOWNLOADS
            }
        )
    }
    var audioOnly by remember {
        mutableStateOf(
            settings.directPresetAudioOnly && destination == CbDownloadDestination.REGULAR_DOWNLOADS
        )
    }
    var quality by remember { mutableIntStateOf(settings.directPresetQuality) }
    var useTabCookies by remember { mutableStateOf(true) }
    var selectedStreamUrl by remember(preselectedDirectUrl) { mutableStateOf(preselectedDirectUrl) }
    var showAdvanced by remember { mutableStateOf(false) }
    var customTitle by remember(pageTitle) { mutableStateOf(pageTitle) }
    var container by remember { mutableStateOf("Default") }

    val host = remember(pageUrl) { CbDomainMatcher.extractHostFromUrl(pageUrl).ifBlank { "Web Media" } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(
                    painter = painterResource(R.drawable.ic_download_rounded),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pageTitle.ifBlank { host },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = host,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Destination
            Text("Destination", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = destination == CbDownloadDestination.PRIVATE_VAULT,
                    enabled = privateVaultInitialized,
                    onClick = {
                        destination = CbDownloadDestination.PRIVATE_VAULT
                        audioOnly = false // Private Vault streams video-only encrypted containers
                    },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(16.dp)) },
                    label = { Text("Private Vault") },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = destination == CbDownloadDestination.REGULAR_DOWNLOADS,
                    onClick = { destination = CbDownloadDestination.REGULAR_DOWNLOADS },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_downloads), null, Modifier.size(16.dp)) },
                    label = { Text("Regular Downloads") },
                    modifier = Modifier.weight(1f),
                )
            }

            // Format / Resolution chips
            Text("Quality", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(0 to "Best", 2160 to "4K", 1080 to "1080p", 720 to "720p", 480 to "480p", 360 to "360p")
                    .forEach { (q, label) ->
                        FilterChip(
                            selected = !audioOnly && quality == q,
                            onClick = {
                                audioOnly = false
                                quality = q
                            },
                            label = { Text(label) },
                        )
                    }
                if (destination == CbDownloadDestination.REGULAR_DOWNLOADS) {
                    FilterChip(
                        selected = audioOnly,
                        onClick = { audioOnly = true },
                        label = { Text("Audio Only") },
                    )
                }
            }

            // Two-Tier Source Selector (appears when passive WebExtension detected direct HLS/DASH/MP4 streams)
            if (detectedMedia.isNotEmpty() || !preselectedDirectUrl.isNullOrBlank()) {
                Text(
                    text = "Detected media sources",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SourceChoiceRow(
                            selected = selectedStreamUrl == null,
                            title = "Page URL via yt-dlp (Recommended)",
                            subtitle = host,
                            onClick = { selectedStreamUrl = null },
                        )
                        val streams = buildList {
                            if (!preselectedDirectUrl.isNullOrBlank() &&
                                detectedMedia.none { it.url == preselectedDirectUrl }
                            ) {
                                add(CbDetectedMedia(url = preselectedDirectUrl, kind = "DIRECT", isManifest = false))
                            }
                            addAll(detectedMedia.take(5))
                        }
                        streams.forEach { stream ->
                            val sizeLabel = if (stream.contentLength > 0L) {
                                val mb = stream.contentLength / (1024.0 * 1024.0)
                                " • %.1f MB".format(mb)
                            } else ""
                            SourceChoiceRow(
                                selected = selectedStreamUrl == stream.url,
                                title = "Direct ${stream.kind} stream$sizeLabel",
                                subtitle = stream.url.substringAfter("://").take(54),
                                onClick = { selectedStreamUrl = stream.url },
                            )
                        }
                    }
                }
            }

            // Zero-disk RAM cookie handoff toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { useTabCookies = !useTabCookies }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "Use tab RAM cookies (zero-disk)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Authenticates login-walled videos in memory without writing cookies.txt",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = useTabCookies, onCheckedChange = { useTabCookies = it })
            }

            // Expandable Advanced Options
            TextButton(
                onClick = { showAdvanced = !showAdvanced },
                modifier = Modifier.align(Alignment.Start),
            ) {
                Text(if (showAdvanced) "Hide advanced options" else "Advanced options (title, container)")
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = customTitle,
                        onValueChange = { customTitle = it },
                        label = { Text("Custom title") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Container", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    val containers = if (audioOnly) listOf("Default", "opus", "m4a", "mp3") else listOf("Default", "mp4", "mkv")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        containers.forEach { c ->
                            FilterChip(
                                selected = container.equals(c, ignoreCase = true),
                                onClick = { container = c },
                                label = { Text(c.uppercase()) },
                            )
                        }
                    }
                }
            }

            // Action Buttons
            Button(
                onClick = {
                    val chosenUrl = selectedStreamUrl ?: pageUrl
                    onSubmit(
                        CbDownloadSubmission(
                            targetUrl = chosenUrl,
                            pageUrl = pageUrl,
                            title = customTitle.trim().ifBlank { host },
                            destination = destination,
                            quality = quality,
                            audioOnly = audioOnly,
                            container = container,
                            useTabCookies = useTabCookies,
                            isDirectStream = selectedStreamUrl != null,
                            openFullDownloader = false,
                        )
                    )
                },
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                Icon(
                    painter = painterResource(
                        if (destination == CbDownloadDestination.PRIVATE_VAULT) R.drawable.ic_lock
                        else R.drawable.ic_download_rounded
                    ),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (destination == CbDownloadDestination.PRIVATE_VAULT) {
                        "Stream Encrypted to Private Vault"
                    } else {
                        "Start Download"
                    },
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (destination == CbDownloadDestination.REGULAR_DOWNLOADS) {
                OutlinedButton(
                    onClick = {
                        val chosenUrl = selectedStreamUrl ?: pageUrl
                        onSubmit(
                            CbDownloadSubmission(
                                targetUrl = chosenUrl,
                                pageUrl = pageUrl,
                                title = customTitle.trim().ifBlank { host },
                                destination = CbDownloadDestination.REGULAR_DOWNLOADS,
                                quality = quality,
                                audioOnly = audioOnly,
                                container = container,
                                useTabCookies = useTabCookies,
                                isDirectStream = selectedStreamUrl != null,
                                openFullDownloader = true,
                            )
                        )
                    },
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("Open in Full YTDLnis Downloader")
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SourceChoiceRow(
    selected: Boolean,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        else MaterialTheme.colorScheme.surface,
        border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
