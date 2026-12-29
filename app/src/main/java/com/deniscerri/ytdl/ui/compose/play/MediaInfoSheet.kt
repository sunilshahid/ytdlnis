package com.deniscerri.ytdl.ui.compose.play

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.vault.VaultRuntimeGuard
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Material 3 Expressive modal bottom sheet showing complete technical stream, metadata, and
 * storage details for any Audio or Video item (both outside and inside the Private Vault).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaInfoModalBottomSheet(
    titleHint: String,
    isVideoHint: Boolean,
    isVault: Boolean,
    vaultThumbnail: Bitmap? = null,
    loadDetails: suspend () -> MediaInfoDetails,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    var details by remember(titleHint) { mutableStateOf<MediaInfoDetails?>(null) }
    var isLoading by remember(titleHint) { mutableStateOf(true) }

    LaunchedEffect(titleHint, isVault) {
        isLoading = true
        details = runCatching { loadDetails() }.getOrNull()
        isLoading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        MediaInfoSheetBody(
            titleHint = titleHint,
            isVideoHint = isVideoHint,
            isVault = isVault,
            vaultThumbnail = vaultThumbnail,
            details = details,
            isLoading = isLoading,
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
        )
    }
}

/**
 * Host helper for [BottomSheetDialog] callers (External Video Player & Vault Video Player),
 * preserving `FLAG_SECURE`, `skipCollapsed = true`, nested-scroll swipe-to-dismiss, and Vault's
 * internal overlay lifecycle callbacks.
 */
fun showMediaInfoBottomSheetDialog(
    context: Context,
    titleHint: String,
    isVideoHint: Boolean,
    isVault: Boolean,
    secureWindow: Boolean = isVault,
    vaultThumbnail: Bitmap? = null,
    loadDetails: suspend () -> MediaInfoDetails,
    onDialogVisibilityChange: ((Boolean) -> Unit)? = null,
    onDialogCreated: ((BottomSheetDialog) -> Unit)? = null,
) {
    val dialog = BottomSheetDialog(context)
    if (isVault || secureWindow) {
        VaultRuntimeGuard.hardenWindow(dialog.window, protectScreenshots = secureWindow)
    }
    dialog.behavior.skipCollapsed = true
    dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED

    val composeView = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent {
            YtdlnisTheme {
                var details by remember { mutableStateOf<MediaInfoDetails?>(null) }
                var isLoading by remember { mutableStateOf(true) }
                LaunchedEffect(Unit) {
                    isLoading = true
                    details = runCatching { loadDetails() }.getOrNull()
                    isLoading = false
                }

                val scrollState = rememberScrollState()
                val nestedScrollInterop = rememberNestedScrollInteropConnection()
                LaunchedEffect(scrollState.canScrollBackward) {
                    dialog.behavior.isDraggable = !scrollState.canScrollBackward
                }

                PlayerM3BottomSheetContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .nestedScroll(nestedScrollInterop)
                            .verticalScroll(scrollState)
                            .navigationBarsPadding(),
                    ) {
                        MediaInfoSheetBody(
                            titleHint = titleHint,
                            isVideoHint = isVideoHint,
                            isVault = isVault,
                            vaultThumbnail = vaultThumbnail,
                            details = details,
                            isLoading = isLoading,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }

    dialog.setContentView(composeView)
    dialog.setOnShowListener {
        dialog.findViewById<android.view.View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.let { sheet ->
                sheet.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                BottomSheetBehavior.from(sheet).apply {
                    skipCollapsed = true
                    state = BottomSheetBehavior.STATE_EXPANDED
                }
            }
    }
    onDialogCreated?.invoke(dialog)
    onDialogVisibilityChange?.invoke(true)
    dialog.setOnDismissListener { onDialogVisibilityChange?.invoke(false) }
    dialog.show()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaInfoSheetBody(
    titleHint: String,
    isVideoHint: Boolean,
    isVault: Boolean,
    vaultThumbnail: Bitmap?,
    details: MediaInfoDetails?,
    isLoading: Boolean,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val view = LocalView.current

    Column(
        modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Header: Artwork / Thumbnail + Title + Subtitle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val isVid = details?.isVideo ?: isVideoHint
            val safeVaultBmp = vaultThumbnail?.takeIf { !it.isRecycled }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = cs.surfaceContainerHighest,
                modifier = Modifier.size(width = if (isVid) 76.dp else 60.dp, height = 60.dp),
            ) {
                when {
                    isVault && safeVaultBmp != null -> {
                        Image(
                            bitmap = safeVaultBmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    isVault -> {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Icon(
                                painter = painterResource(R.drawable.ic_lock),
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                    !details?.artworkUri.isNullOrBlank() -> {
                        val artUrl = details.artworkUri
                        PicassoImage(
                            url = artUrl,
                            fallbackUri = details.fallbackArtworkUri,
                            placeholderRes = if (isVid) R.drawable.ic_video else R.drawable.ic_music,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    else -> {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Icon(
                                painter = painterResource(if (isVid) R.drawable.ic_video else R.drawable.ic_music),
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = details?.title?.ifBlank { titleHint } ?: titleHint,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = details?.subtitle
                if (!sub.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 28.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.5.dp,
                    )
                    Text(
                        text = if (isVault) "Inspecting encrypted stream in RAM…" else "Inspecting media streams…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            return
        }

        if (details == null) {
            Text(
                text = "Media details unavailable.",
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
            )
            return
        }

        // Spec Highlight Pill Chips
        if (details.highlightBadges.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                details.highlightBadges.forEachIndexed { idx, label ->
                    Surface(
                        shape = CircleShape,
                        color = if (idx == 0) cs.primaryContainer else cs.secondaryContainer.copy(alpha = 0.72f),
                        contentColor = if (idx == 0) cs.onPrimaryContainer else cs.onSecondaryContainer,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (idx == 0) FontWeight.Bold else FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        // Section 1: Video Stream Specs
        details.videoStream?.let { vs ->
            val videoRows = remember(vs, details.durationMs) {
                buildList {
                    vs.containerLabel?.let { add("Container" to it) }
                    vs.codecLabel?.let { add("Codec" to it) }
                    val resText = when {
                        vs.resolutionLabel != null && vs.aspectRatioLabel != null ->
                            "${vs.resolutionLabel} (${vs.aspectRatioLabel})"
                        else -> vs.resolutionLabel
                    }
                    resText?.let { add("Resolution" to it) }
                    vs.frameRateLabel?.let { add("Frame rate" to it) }
                    vs.bitrateLabel?.let { add("Bitrate" to it) }
                    vs.colorInfoLabel?.let { add("Color" to it) }
                    vs.rotationLabel?.let { add("Rotation" to it) }
                    val dur = vs.durationMs.takeIf { it > 0L } ?: details.durationMs
                    if (dur > 0L) add("Duration" to dur.toStringTimeStamp())
                }
            }
            if (videoRows.isNotEmpty()) {
                MediaInfoSectionCard(
                    title = "Video Stream",
                    iconRes = R.drawable.ic_video,
                    rows = videoRows,
                )
            }
        }

        // Section 2: Audio Stream Specs (supports multiple audio tracks)
        details.audioStreams.forEach { audio ->
            val audioRows = remember(audio, details.isVideo, details.durationMs, details.containerLabel) {
                buildList {
                    if (!details.isVideo) {
                        details.containerLabel?.let { add("Format" to it) }
                    }
                    audio.codecLabel?.let { add("Codec" to it) }
                    audio.bitrateLabel?.let { add("Bitrate" to it) }
                    audio.sampleRateLabel?.let { add("Sample rate" to it) }
                    audio.channelsLabel?.let { add("Channels" to it) }
                    audio.bitDepthLabel?.let { add("Bit depth" to it) }
                    if (!details.isVideo && details.durationMs > 0L) {
                        add("Duration" to details.durationMs.toStringTimeStamp())
                    }
                    audio.languageLabel?.let { add("Language" to it) }
                }
            }
            if (audioRows.isNotEmpty()) {
                MediaInfoSectionCard(
                    title = audio.trackTitle,
                    iconRes = R.drawable.baseline_audio_file_24,
                    rows = audioRows,
                )
            }
        }

        // Section 3: Embedded Subtitles (if present)
        if (details.subtitleTracks.isNotEmpty()) {
            val subRows = remember(details.subtitleTracks) {
                details.subtitleTracks.mapIndexed { idx, label ->
                    "Track ${idx + 1}" to label
                }
            }
            MediaInfoSectionCard(
                title = "Embedded Subtitles (${details.subtitleTracks.size})",
                iconRes = R.drawable.ic_subtitles,
                rows = subRows,
            )
        }

        // Section 4: Track / Video Metadata
        if (details.metadataRows.isNotEmpty()) {
            MediaInfoSectionCard(
                title = if (details.isVideo) "Video Metadata" else "Track Metadata",
                iconRes = R.drawable.ic_info,
                rows = details.metadataRows,
            )
        }

        // Section 5: File & Storage (Vault-safe redaction)
        if (details.storageRows.isNotEmpty() || !details.fullPath.isNullOrBlank()) {
            MediaInfoSectionCard(
                title = if (details.isVault) "Private Vault Storage" else "File & Storage",
                iconRes = if (details.isVault) R.drawable.ic_lock else R.drawable.baseline_folder_24,
                rows = details.storageRows,
                footerContent = if (!details.isVault && !details.fullPath.isNullOrBlank()) {
                    {
                        val path = details.fullPath
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = path,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                shape = CircleShape,
                                color = cs.secondaryContainer,
                                contentColor = cs.onSecondaryContainer,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        HapticUtil.performTabSelect(context, view)
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("Media file path", path))
                                        Toast.makeText(context, "Path copied", Toast.LENGTH_SHORT).show()
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_copy_rounded),
                                        contentDescription = "Copy path",
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = "Copy",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                } else null,
            )
        }
    }
}

@Composable
private fun MediaInfoSectionCard(
    title: String,
    iconRes: Int,
    rows: List<Pair<String, String>>,
    footerContent: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(17.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = cs.primary,
                )
            }
            Spacer(Modifier.height(10.dp))
            rows.forEachIndexed { idx, (label, value) ->
                if (idx > 0) {
                    HorizontalDivider(
                        color = cs.outlineVariant.copy(alpha = 0.28f),
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            footerContent?.invoke()
        }
    }
}
