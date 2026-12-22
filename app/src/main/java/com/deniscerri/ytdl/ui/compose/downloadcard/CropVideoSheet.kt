package com.deniscerri.ytdl.ui.compose.downloadcard

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.PlayerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.ui.downloadcard.crop.CropOverlayView
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.util.VideoPlayerUtil
import kotlin.math.roundToInt

/**
 * Crop video sheet replacing `crop_video_sheet.xml` (A20).
 * Wraps [VideoPlayerUtil.buildPlayer] + [CropOverlayView] with stream extraction, thumbnail fallback,
 * and pause/play preview.
 */
@OptIn(ExperimentalLayoutApi::class, UnstableApi::class)
@Composable
fun CropVideoSheet(
    videoUrl: String,
    initialCropValues: String,
    videoWidth: Int = 1920,
    videoHeight: Int = 1080,
    onConfirm: (cropValues: String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    thumbUrl: String = "",
    streamUrls: List<String> = emptyList(),
    isStreamLoading: Boolean = false,
) {
    val context = LocalContext.current
    val view = LocalView.current
    var cropValues by remember { mutableStateOf(initialCropValues) }
    var selectedAspect by remember { mutableStateOf("Free") }
    var overlayRef by remember { mutableStateOf<CropOverlayView?>(null) }
    var isPlaying by remember { mutableStateOf(true) }
    var hasRenderedFrame by remember { mutableStateOf(false) }

    val resolvedUrls = remember(streamUrls, videoUrl) {
        if (streamUrls.isNotEmpty()) streamUrls
        else if (videoUrl.isNotBlank()) listOf(videoUrl)
        else emptyList()
    }

    val exoPlayer = remember(context) {
        VideoPlayerUtil.buildPlayer(context)
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                hasRenderedFrame = true
            }

            override fun onPlayerError(error: PlaybackException) {
                hasRenderedFrame = true
                isPlaying = false
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(resolvedUrls) {
        if (resolvedUrls.isEmpty()) return@LaunchedEffect
        hasRenderedFrame = false
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        if (resolvedUrls.size >= 2) {
            val factory = DefaultMediaSourceFactory(context)
            val audioSource = factory.createMediaSource(MediaItem.fromUri(Uri.parse(resolvedUrls[0])))
            val videoSource = factory.createMediaSource(MediaItem.fromUri(Uri.parse(resolvedUrls[1])))
            exoPlayer.setMediaSource(MergingMediaSource(videoSource, audioSource))
        } else {
            exoPlayer.setMediaItem(MediaItem.fromUri(Uri.parse(resolvedUrls[0])))
        }
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        isPlaying = true
    }

    fun computeCrop(): String {
        val overlay = overlayRef ?: return cropValues
        val vw = if (videoWidth > 0) videoWidth else 1920
        val vh = if (videoHeight > 0) videoHeight else 1080
        val viewW = overlay.width.toFloat()
        val viewH = overlay.height.toFloat()
        if (viewW <= 0f || viewH <= 0f) return cropValues

        val scaleX = vw.toFloat() / viewW
        val scaleY = vh.toFloat() / viewH

        val x = (overlay.cropLeftValue * scaleX).roundToInt().coerceAtLeast(0)
        val y = (overlay.cropTopValue * scaleY).roundToInt().coerceAtLeast(0)
        val w = ((overlay.cropRightValue - overlay.cropLeftValue) * scaleX).roundToInt().coerceAtMost(vw - x)
        val h = ((overlay.cropBottomValue - overlay.cropTopValue) * scaleY).roundToInt().coerceAtMost(vh - y)

        return "$x:$y:$w:$h:$vw:$vh"
    }

    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .verticalScroll(scrollState)
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
        )
        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.crop),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        selectedAspect = "Free"
                        overlayRef?.let { overlay ->
                            overlay.aspectRatio = null
                            overlay.setCrop(0f, 0f, overlay.width.toFloat(), overlay.height.toFloat())
                        }
                        cropValues = ""
                    }
                ) {
                    Text(stringResource(R.string.reset), maxLines = 1, softWrap = false)
                }

                if (resolvedUrls.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            if (exoPlayer.isPlaying) {
                                exoPlayer.pause()
                                isPlaying = false
                            } else {
                                exoPlayer.play()
                                isPlaying = true
                            }
                        },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(if (isPlaying) "Pause" else "Play", maxLines = 1, softWrap = false)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Video Player + Thumbnail Fallback + CropOverlayView stack
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            if (thumbUrl.isNotBlank()) {
                PicassoImage(
                    downloadPreview = true,
                    url = thumbUrl,
                    contentDescription = null,
                    modifier = Modifier.matchParentSize(),
                )
            }

            if (resolvedUrls.isNotEmpty()) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = exoPlayer
                            useController = false
                        }
                    },
                    modifier = Modifier.matchParentSize()
                )
            }

            if (isStreamLoading || (resolvedUrls.isNotEmpty() && !hasRenderedFrame)) {
                CircularProgressIndicator(modifier = Modifier.size(32.dp))
            }

            AndroidView(
                factory = { ctx ->
                    CropOverlayView(ctx, null).apply {
                        onCropChanged = {
                            cropValues = computeCrop()
                        }
                        overlayRef = this
                    }
                },
                modifier = Modifier.matchParentSize()
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Aspect ratio options
        Text(
            text = "Aspect Ratio",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        val aspects = listOf("Free", "16:9", "4:3", "1:1", "9:16")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            aspects.forEach { aspect ->
                FilterChip(
                    selected = selectedAspect == aspect,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        selectedAspect = aspect
                        overlayRef?.let { overlay ->
                            when (aspect) {
                                "16:9" -> overlay.aspectRatio = 16f / 9f
                                "4:3" -> overlay.aspectRatio = 4f / 3f
                                "1:1" -> overlay.aspectRatio = 1f
                                "9:16" -> overlay.aspectRatio = 9f / 16f
                                else -> overlay.aspectRatio = null
                            }
                            overlay.setCrop(0f, 0f, overlay.width.toFloat(), overlay.height.toFloat())
                        }
                    },
                    label = { Text(aspect) }
                )
            }
        }

        if (cropValues.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Crop: $cropValues",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onDismiss()
                },
                shape = CircleShape,
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.cancel), maxLines = 1, softWrap = false)
            }
            Button(
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    val finalCrop = if (cropValues.isBlank()) computeCrop() else cropValues
                    onConfirm(finalCrop)
                },
                shape = CircleShape,
                modifier = Modifier.weight(1.5f)
            ) {
                Text(stringResource(R.string.ok), maxLines = 1, softWrap = false)
            }
        }
    }
}
