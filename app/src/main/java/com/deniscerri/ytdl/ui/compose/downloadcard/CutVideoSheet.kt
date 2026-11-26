package com.deniscerri.ytdl.ui.compose.downloadcard

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.PlayerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.ChapterItem
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.util.VideoPlayerUtil

/**
 * Cut video sheet replacing `cut_video_sheet.xml` (A19).
 * Uses [VideoPlayerUtil.buildPlayer] with [MergingMediaSource] when audio + video streams are split.
 */
@OptIn(ExperimentalLayoutApi::class, UnstableApi::class)
@Composable
fun CutVideoSheet(
    videoUrl: String,
    initialStart: String,
    initialEnd: String,
    chapters: List<ChapterItem> = emptyList(),
    initialMergeCuts: Boolean = false,
    onConfirm: (start: String, end: String, mergeCuts: Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    streamUrls: List<String> = emptyList(),
    isStreamLoading: Boolean = false,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion

    var startTime by remember { mutableStateOf(initialStart) }
    var endTime by remember { mutableStateOf(initialEnd) }
    var mergeCuts by remember { mutableStateOf(initialMergeCuts) }

    val resolvedUrls = remember(streamUrls, videoUrl) {
        if (streamUrls.isNotEmpty()) streamUrls
        else if (videoUrl.isNotBlank()) listOf(videoUrl)
        else emptyList()
    }

    val exoPlayer = remember(context) {
        VideoPlayerUtil.buildPlayer(context)
    }

    LaunchedEffect(resolvedUrls) {
        if (resolvedUrls.isEmpty()) return@LaunchedEffect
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
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.release()
        }
    }

    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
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
        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.cut_video),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(12.dp))

        // PlayerView / Loading Frame
        if (isStreamLoading || resolvedUrls.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                if (resolvedUrls.isNotEmpty()) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                player = exoPlayer
                                useController = true
                            }
                        },
                        modifier = Modifier.matchParentSize()
                    )
                }
                if (isStreamLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Chapters chips
        if (chapters.isNotEmpty()) {
            Text(
                text = stringResource(R.string.chapters),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                chapters.forEach { chapter ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            val startSec = chapter.start_time
                            val endSec = chapter.end_time
                            startTime = startSec.toStringTimeStamp()
                            endTime = endSec.toStringTimeStamp()
                            exoPlayer.seekTo(startSec * 1000L)
                        },
                        label = { Text(chapter.title) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Timestamp input fields and "Set Current Position" buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                OutlinedTextField(
                    value = startTime,
                    onValueChange = { startTime = it },
                    label = { Text(stringResource(R.string.start_time)) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        val currentMs = exoPlayer.currentPosition
                        startTime = (currentMs / 1000).toStringTimeStamp()
                    },
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("[ Current Pos")
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                OutlinedTextField(
                    value = endTime,
                    onValueChange = { endTime = it },
                    label = { Text(stringResource(R.string.end_time)) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        val currentMs = exoPlayer.currentPosition
                        endTime = (currentMs / 1000).toStringTimeStamp()
                    },
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Current Pos ]")
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Merge cuts toggle
        val mergeInteraction = remember { MutableInteractionSource() }
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .bouncyPressScale(mergeInteraction, reduceMotion = reduceMotion)
                .clip(RoundedCornerShape(24.dp))
                .clickable(
                    interactionSource = mergeInteraction,
                    indication = ripple(bounded = true),
                    onClick = {
                        HapticUtil.performToggle(context, view)
                        mergeCuts = !mergeCuts
                    },
                ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.merge_cuts),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                YtdlSwitch(
                    checked = mergeCuts,
                    onCheckedChange = { mergeCuts = it }
                )
            }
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
                Text(stringResource(R.string.cancel))
            }
            Button(
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onConfirm(startTime, endTime, mergeCuts)
                },
                shape = CircleShape,
                modifier = Modifier.weight(1.5f)
            ) {
                Text(stringResource(R.string.ok))
            }
        }
    }
}
