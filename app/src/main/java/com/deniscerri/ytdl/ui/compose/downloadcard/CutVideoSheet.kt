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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.RangeSliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.PlayerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.ChapterItem
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.util.VideoPlayerUtil
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToLong

private fun parseTimestampToSeconds(raw: String): Float? {
    val clean = raw.trim().removePrefix("*")
    if (clean.isBlank()) return null
    val parts = clean.split(":")
    return try {
        when (parts.size) {
            1 -> clean.toFloatOrNull()
            2 -> {
                val m = parts[0].toLong()
                val s = parts[1].toFloat()
                (m * 60f) + s
            }
            3 -> {
                val h = parts[0].toLong()
                val m = parts[1].toLong()
                val s = parts[2].toFloat()
                (h * 3600f) + (m * 60f) + s
            }
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}

private fun formatSecondsTimestamp(seconds: Float): String {
    val clamped = seconds.coerceAtLeast(0f).roundToLong()
    val h = clamped / 3600
    val m = (clamped % 3600) / 60
    val s = clamped % 60
    return if (h > 0) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(java.util.Locale.US, "%02d:%02d", m, s)
    }
}

/**
 * Modern M3 Expressive Cut video sheet with live preview overlay controls, interactive [RangeSlider],
 * multi-cut segment chips, chapters, and segmented Settings-style switches.
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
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
    thumbUrl: String = "",
    durationStr: String = "",
    initialSections: String = "",
    initialForceKeyframes: Boolean = false,
    onForceKeyframesChanged: (Boolean) -> Unit = {},
    onConfirmSections: ((sections: String, mergeCuts: Boolean) -> Unit)? = null,
    streamUrls: List<String> = emptyList(),
    isStreamLoading: Boolean = false,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion

    val parsedInitialCuts = remember(initialSections, initialStart, initialEnd) {
        val rawSections = initialSections
            .split(";")
            .map { it.trim().removePrefix("*") }
            .filter { it.isNotBlank() && it.contains("-") }
        when {
            rawSections.size > 1 -> rawSections
            rawSections.size == 1 -> rawSections
            initialStart.isNotBlank() || initialEnd.isNotBlank() -> {
                listOf("${initialStart.ifBlank { "00:00" }}-${initialEnd.ifBlank { durationStr.ifBlank { "00:00" } }}")
            }
            else -> emptyList()
        }
    }

    var cuts by remember(parsedInitialCuts) { mutableStateOf(parsedInitialCuts) }
    var startTime by remember {
        mutableStateOf(
            initialStart.ifBlank {
                parsedInitialCuts.firstOrNull()?.substringBefore("-").orEmpty()
            }
        )
    }
    var endTime by remember {
        mutableStateOf(
            initialEnd.ifBlank {
                parsedInitialCuts.firstOrNull()?.substringAfter("-", "").orEmpty()
            }
        )
    }
    var mergeCuts by remember { mutableStateOf(initialMergeCuts) }
    var forceKeyframes by remember { mutableStateOf(initialForceKeyframes) }

    val fallbackDurationSec = remember(durationStr) {
        parseTimestampToSeconds(durationStr)?.coerceAtLeast(1f) ?: 0f
    }
    var totalDurationSec by remember(fallbackDurationSec) { mutableFloatStateOf(fallbackDurationSec) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var isPlaying by remember { mutableStateOf(true) }
    var isMuted by remember { mutableStateOf(false) }
    var hasRenderedFrame by remember { mutableStateOf(false) }
    var rangeEdited by remember { mutableStateOf(parsedInitialCuts.isNotEmpty()) }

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
                val durSec = exoPlayer.duration / 1000f
                if (durSec > 1f) {
                    totalDurationSec = durSec
                    if (endTime.isBlank()) {
                        endTime = formatSecondsTimestamp(durSec)
                    }
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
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

    LaunchedEffect(exoPlayer) {
        while (true) {
            currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            val durMs = exoPlayer.duration
            if (durMs > 0L) {
                val durSec = durMs / 1000f
                if (durSec > totalDurationSec || totalDurationSec <= 1f) {
                    totalDurationSec = durSec
                    if (endTime.isBlank()) {
                        endTime = formatSecondsTimestamp(durSec)
                    }
                }
            }
            delay(180L)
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
    }

    val maxRange = totalDurationSec.coerceAtLeast(1f)
    val sliderStartSec = (parseTimestampToSeconds(startTime) ?: 0f).coerceIn(0f, maxRange)
    val sliderEndSec = (parseTimestampToSeconds(endTime) ?: maxRange).coerceIn(sliderStartSec, maxRange)

    fun addCurrentRangeToCuts() {
        val s = startTime.trim().ifBlank { "00:00" }
        val e = endTime.trim().ifBlank { formatSecondsTimestamp(maxRange) }
        val section = "$s-$e"
        if (!cuts.contains(section)) {
            cuts = cuts + section
        }
        rangeEdited = true
    }

    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .verticalScroll(scrollState)
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .size(width = 32.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
        )
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.cut_video),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            if (cuts.isNotEmpty()) {
                TextButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        cuts = emptyList()
                        startTime = ""
                        endTime = if (totalDurationSec > 1f) formatSecondsTimestamp(totalDurationSec) else ""
                        rangeEdited = false
                    }
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_delete_sweep_rounded),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.clear))
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Modern Preview Card with custom clean translucent overlay controls (no clutter)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(22.dp))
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

            if (resolvedUrls.isNotEmpty() && hasRenderedFrame) {
                // Floating translucent center Play/Pause & ±5s pill
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.50f),
                    contentColor = Color.White,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(
                            onClick = {
                                HapticUtil.performStepTick(context, view)
                                exoPlayer.seekTo((exoPlayer.currentPosition - 5_000L).coerceAtLeast(0L))
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_lyrics_rewind),
                                contentDescription = "-5s",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                if (exoPlayer.isPlaying) {
                                    exoPlayer.pause()
                                } else {
                                    exoPlayer.play()
                                }
                            },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = painterResource(if (isPlaying) R.drawable.ic_pause_rounded else R.drawable.ic_play_rounded),
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                HapticUtil.performStepTick(context, view)
                                val maxMs = exoPlayer.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                                exoPlayer.seekTo((exoPlayer.currentPosition + 5_000L).coerceAtMost(maxMs))
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_lyrics_forward),
                                contentDescription = "+5s",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                // Bottom-left time badge
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.56f),
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp),
                ) {
                    Text(
                        text = "${formatSecondsTimestamp(currentPosMs / 1000f)} / ${formatSecondsTimestamp(totalDurationSec)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }

                // Bottom-right mute button
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.56f),
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp),
                ) {
                    IconButton(
                        onClick = {
                            HapticUtil.performToggle(context, view)
                            isMuted = !isMuted
                            exoPlayer.volume = if (isMuted) 0f else 1f
                        },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            painter = painterResource(if (isMuted) R.drawable.ic_volume_mute else R.drawable.ic_volume_up),
                            contentDescription = stringResource(R.string.remove_audio),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        // Interactive M3 RangeSlider synced to duration & video scrub
        if (totalDurationSec > 1f) {
            Spacer(modifier = Modifier.height(8.dp))
            val rangeSliderState = remember(maxRange) {
                RangeSliderState(
                    sliderStartSec,
                    sliderEndSec,
                    0,
                    0f..maxRange,
                )
            }
            LaunchedEffect(sliderStartSec, sliderEndSec) {
                if (abs(rangeSliderState.startValue - sliderStartSec) > 0.25f) {
                    rangeSliderState.startValue = sliderStartSec
                }
                if (abs(rangeSliderState.endValue - sliderEndSec) > 0.25f) {
                    rangeSliderState.endValue = sliderEndSec
                }
            }
            RangeSlider(
                state = rangeSliderState,
                onValueChange = { range ->
                    val startMoved = abs(range.start - sliderStartSec) > abs(range.endInclusive - sliderEndSec)
                    startTime = formatSecondsTimestamp(range.start)
                    endTime = formatSecondsTimestamp(range.endInclusive)
                    rangeEdited = true
                    val seekTargetSec = if (startMoved) range.start else range.endInclusive
                    exoPlayer.seekTo((seekTargetSec * 1000f).roundToLong())
                },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Spacer(modifier = Modifier.height(12.dp))
        }

        // Saved cut segments chips
        if (cuts.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                cuts.forEach { cutSection ->
                    InputChip(
                        selected = true,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            val s = cutSection.substringBefore("-")
                            val e = cutSection.substringAfter("-", "")
                            startTime = s
                            endTime = e
                            parseTimestampToSeconds(s)?.let { sec ->
                                exoPlayer.seekTo((sec * 1000f).roundToLong())
                            }
                        },
                        label = { Text(cutSection.replace("-", " → ")) },
                        trailingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_close_rounded),
                                contentDescription = stringResource(R.string.delete),
                                modifier = Modifier
                                    .size(16.dp)
                                    .clickable {
                                        HapticUtil.performToggle(context, view)
                                        cuts = cuts - cutSection
                                    },
                            )
                        },
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        // Start & End time inputs + Set Start / Set End pills
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                OutlinedTextField(
                    value = startTime,
                    onValueChange = {
                        startTime = it
                        rangeEdited = true
                    },
                    label = { Text(stringResource(R.string.start_time)) },
                    placeholder = { Text("00:00") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(6.dp))
                FilledTonalButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        startTime = formatSecondsTimestamp(exoPlayer.currentPosition / 1000f)
                        rangeEdited = true
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Set start", maxLines = 1, softWrap = false)
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                OutlinedTextField(
                    value = endTime,
                    onValueChange = {
                        endTime = it
                        rangeEdited = true
                    },
                    label = { Text(stringResource(R.string.end_time)) },
                    placeholder = { Text(formatSecondsTimestamp(totalDurationSec)) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(6.dp))
                FilledTonalButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        endTime = formatSecondsTimestamp(exoPlayer.currentPosition / 1000f)
                        rangeEdited = true
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Set end", maxLines = 1, softWrap = false)
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                HapticUtil.performTabSelect(context, view)
                addCurrentRangeToCuts()
            },
            shape = CircleShape,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_cut),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.new_cut), maxLines = 1, softWrap = false)
        }

        // Chapter Quick Picks
        if (chapters.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.chapters),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                chapters.forEach { chapter ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            startTime = formatSecondsTimestamp(chapter.start_time.toFloat())
                            endTime = formatSecondsTimestamp(chapter.end_time.toFloat())
                            rangeEdited = true
                            exoPlayer.seekTo(chapter.start_time * 1000L)
                        },
                        label = { Text(chapter.title) },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Segmented Settings-style Switches Group (Merge cuts + Force keyframes at cuts)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val mergeInteraction = remember { MutableInteractionSource() }
            Surface(
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomStart = 4.dp, bottomEnd = 4.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .bouncyPressScale(mergeInteraction, reduceMotion = reduceMotion)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomStart = 4.dp, bottomEnd = 4.dp))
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
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.merge_cuts),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                    YtdlSwitch(
                        checked = mergeCuts,
                        onCheckedChange = { mergeCuts = it },
                    )
                }
            }

            val keyframeInteraction = remember { MutableInteractionSource() }
            Surface(
                shape = RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 28.dp, bottomEnd = 28.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .bouncyPressScale(keyframeInteraction, reduceMotion = reduceMotion)
                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 28.dp, bottomEnd = 28.dp))
                    .clickable(
                        interactionSource = keyframeInteraction,
                        indication = ripple(bounded = true),
                        onClick = {
                            HapticUtil.performToggle(context, view)
                            forceKeyframes = !forceKeyframes
                            onForceKeyframesChanged(forceKeyframes)
                        },
                    ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.force_keyframes),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                    YtdlSwitch(
                        checked = forceKeyframes,
                        onCheckedChange = {
                            forceKeyframes = it
                            onForceKeyframesChanged(it)
                        },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onDismiss()
                },
                shape = CircleShape,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.cancel), maxLines = 1, softWrap = false)
            }
            Button(
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    val s = startTime.trim()
                    val e = endTime.trim()
                    if (onConfirmSections != null) {
                        val finalSections = when {
                            cuts.isNotEmpty() -> cuts.joinToString(";")
                            rangeEdited && (s.isNotBlank() || e.isNotBlank()) -> {
                                "${s.ifBlank { "00:00" }}-${e.ifBlank { formatSecondsTimestamp(maxRange) }}"
                            }
                            else -> ""
                        }
                        onConfirmSections(finalSections, mergeCuts)
                    } else {
                        onConfirm(s, e, mergeCuts)
                    }
                },
                shape = CircleShape,
                modifier = Modifier.weight(1.5f),
            ) {
                Text(stringResource(R.string.ok), maxLines = 1, softWrap = false)
            }
        }
    }
}
