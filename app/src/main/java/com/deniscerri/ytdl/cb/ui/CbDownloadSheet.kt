package com.deniscerri.ytdl.cb.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbDomainMatcher
import com.deniscerri.ytdl.cb.CbDownloadDestination
import com.deniscerri.ytdl.cb.CbEncryptedSettings
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import java.util.Locale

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
    val selectedFormatId: String? = null,
    val selectedAudioFormatId: String? = null,
)

/**
 * Material 3 Expressive Confidential Download Sheet:
 * - Zero Room DB / zero Picasso disk cache leaks when saving to Private Vault.
 * - Supports zero-disk RAM-only yt-dlp metadata/format fetching (when "Don't fetch data" is OFF)
 *   showing real title, uploader, duration, RAM thumbnail, and actual available formats with codecs
 *   and file sizes — plus an instant "Skip" or "Fetch formats" toggle anytime.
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
    isFetchingMetadata: Boolean,
    fetchedInfo: CbFetchedMediaInfo?,
    fetchError: String?,
    onRequestFetch: () -> Unit,
    onSkipFetch: () -> Unit,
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
    var selectedFetchedFormatId by remember(fetchedInfo?.url) { mutableStateOf<String?>(null) }
    var useTabCookies by remember { mutableStateOf(true) }
    var selectedStreamUrl by remember(preselectedDirectUrl) { mutableStateOf(preselectedDirectUrl) }
    var showAdvanced by remember { mutableStateOf(false) }
    var customTitle by remember(pageTitle) { mutableStateOf(pageTitle) }
    var container by remember { mutableStateOf("Default") }

    // Update custom title automatically when fetched metadata arrives (unless user already edited it).
    LaunchedEffect(fetchedInfo?.title) {
        val fetchedTitle = fetchedInfo?.title?.trim().orEmpty()
        if (fetchedTitle.isNotEmpty() && (customTitle.isBlank() || customTitle == pageTitle)) {
            customTitle = fetchedTitle
        }
    }

    val host = remember(pageUrl) { CbDomainMatcher.extractHostFromUrl(pageUrl).ifBlank { "Web Media" } }
    val fetchedVideoFormats = remember(fetchedInfo) {
        fetchedInfo?.formats?.filter { !it.isAudioOnly }.orEmpty()
    }
    val fetchedAudioFormats = remember(fetchedInfo) {
        fetchedInfo?.formats?.filter { it.isAudioOnly }.orEmpty()
    }
    val usingFetchedFormats = selectedStreamUrl == null &&
        fetchedInfo != null &&
        (fetchedVideoFormats.isNotEmpty() || (destination == CbDownloadDestination.REGULAR_DOWNLOADS && fetchedAudioFormats.isNotEmpty()))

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
            // Header with optional RAM-only thumbnail preview
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val thumbBmp = fetchedInfo?.thumbnail?.takeIf { !it.isRecycled }
                if (thumbBmp != null) {
                    Image(
                        bitmap = thumbBmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(width = 88.dp, height = 54.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_download_rounded),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    val displayTitle = fetchedInfo?.title?.takeIf { it.isNotBlank() }
                        ?: pageTitle.ifBlank { host }
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val metaLine = remember(fetchedInfo, host) {
                        if (fetchedInfo != null) {
                            buildList {
                                fetchedInfo.uploader.takeIf { it.isNotBlank() }?.let { add(it) }
                                if (fetchedInfo.durationSec > 0L) add(formatDuration(fetchedInfo.durationSec))
                                if (isEmpty()) add(host)
                            }.joinToString(" • ")
                        } else {
                            host
                        }
                    }
                    Text(
                        text = metaLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Live fetching banner (with Skip option) OR quick-mode Fetch trigger
            if (isFetchingMetadata) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Fetching video info & formats…",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onSkipFetch) {
                            Text("Skip", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else if (!fetchError.isNullOrBlank() && fetchedInfo == null && selectedStreamUrl == null) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = fetchError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRequestFetch) {
                            Text("Retry")
                        }
                    }
                }
            } else if (fetchedInfo == null && selectedStreamUrl == null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Quick mode (Don't fetch data)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onRequestFetch) {
                        Text("Fetch formats")
                    }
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
                        audioOnly = false
                        if (selectedFetchedFormatId != null &&
                            fetchedAudioFormats.any { it.formatId == selectedFetchedFormatId }
                        ) {
                            selectedFetchedFormatId = null
                        }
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

            // Real fetched formats OR quick-quality chips
            if (usingFetchedFormats) {
                Text(
                    text = "Available formats",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FormatOptionPill(
                        selected = !audioOnly && selectedFetchedFormatId == null,
                        primaryLabel = "Best",
                        secondaryLabel = "Auto",
                        onClick = {
                            audioOnly = false
                            selectedFetchedFormatId = null
                            quality = 0
                        },
                    )
                    fetchedVideoFormats.forEach { fmt ->
                        val sizeTxt = formatCompactSize(fmt.filesizeBytes)
                        val detail = listOfNotNull(
                            fmt.codecLabel.takeIf { it.isNotBlank() },
                            sizeTxt.takeIf { it.isNotBlank() },
                        ).joinToString(" • ")
                        FormatOptionPill(
                            selected = !audioOnly && selectedFetchedFormatId == fmt.formatId,
                            primaryLabel = fmt.label,
                            secondaryLabel = detail,
                            onClick = {
                                audioOnly = false
                                selectedFetchedFormatId = fmt.formatId
                                quality = fmt.height
                            },
                        )
                    }
                    if (destination == CbDownloadDestination.REGULAR_DOWNLOADS) {
                        fetchedAudioFormats.forEach { fmt ->
                            val sizeTxt = formatCompactSize(fmt.filesizeBytes)
                            FormatOptionPill(
                                selected = audioOnly && selectedFetchedFormatId == fmt.formatId,
                                primaryLabel = fmt.label,
                                secondaryLabel = sizeTxt.ifBlank { "Audio" },
                                onClick = {
                                    audioOnly = true
                                    selectedFetchedFormatId = fmt.formatId
                                    quality = 0
                                },
                            )
                        }
                    }
                }
            } else {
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
                                    selectedFetchedFormatId = null
                                    quality = q
                                },
                                label = { Text(label) },
                            )
                        }
                    if (destination == CbDownloadDestination.REGULAR_DOWNLOADS) {
                        FilterChip(
                            selected = audioOnly,
                            onClick = {
                                audioOnly = true
                                selectedFetchedFormatId = null
                            },
                            label = { Text("Audio Only") },
                        )
                    }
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
                                onClick = {
                                    selectedStreamUrl = stream.url
                                    selectedFetchedFormatId = null
                                },
                            )
                        }
                    }
                }
            }

            // Zero-disk RAM cookie handoff toggle (M3 Expressive YtdlSwitch)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { useTabCookies = !useTabCookies }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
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
                YtdlSwitch(checked = useTabCookies, onCheckedChange = { useTabCookies = it })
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
                    val chosenFmt = if (selectedStreamUrl == null) selectedFetchedFormatId else null
                    onSubmit(
                        CbDownloadSubmission(
                            targetUrl = chosenUrl,
                            pageUrl = pageUrl,
                            title = customTitle.trim().ifBlank { fetchedInfo?.title?.ifBlank { host } ?: host },
                            destination = destination,
                            quality = quality,
                            audioOnly = audioOnly,
                            container = container,
                            useTabCookies = useTabCookies,
                            isDirectStream = selectedStreamUrl != null,
                            openFullDownloader = false,
                            selectedFormatId = chosenFmt,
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
                                title = customTitle.trim().ifBlank { fetchedInfo?.title?.ifBlank { host } ?: host },
                                destination = destination,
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
private fun FormatOptionPill(
    selected: Boolean,
    primaryLabel: String,
    secondaryLabel: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
        border = BorderStroke(
            width = if (selected) 1.8.dp else 1.dp,
            color = if (selected) cs.primary else cs.outlineVariant.copy(alpha = 0.65f),
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                text = primaryLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                maxLines = 1,
                softWrap = false,
            )
            if (secondaryLabel.isNotBlank()) {
                Text(
                    text = secondaryLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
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

private fun formatDuration(totalSec: Long): String {
    if (totalSec <= 0L) return ""
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%d:%02d", m, s)
    }
}

private fun formatCompactSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    val mb = bytes / (1024.0 * 1024.0)
    return when {
        mb >= 1024.0 -> String.format(Locale.US, "%.2f GB", mb / 1024.0)
        mb >= 10.0 -> String.format(Locale.US, "%.0f MB", mb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        else -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }
}
