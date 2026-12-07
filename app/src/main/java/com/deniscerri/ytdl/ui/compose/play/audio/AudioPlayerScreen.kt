package com.deniscerri.ytdl.ui.compose.play.audio

import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.LikedStore
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.playback.model.PlaybackAudioTrack
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.ui.compose.play.PlayTrackRow
import com.deniscerri.ytdl.ui.play.PlaybackArtworkLoader
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.util.PlaybackColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private data class AudioPlayerChromeState(
    val currentItem: PlaybackItem? = null,
    val playing: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val shuffle: Boolean = false,
    val playbackSpeed: Float = 1f,
    val queue: List<PlaybackItem> = emptyList(),
    val currentIndex: Int = -1,
    val audioTracks: List<PlaybackAudioTrack> = emptyList(),
    val activeAudioTrackId: String? = null,
)

private data class AudioScrubberState(
    val mediaId: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playing: Boolean = false,
    val playbackSpeed: Float = 1f,
)

/**
 * Material 3 Expressive Audio Player Screen.
 *
 * Implements:
 * - Header: Collapse down-chevron pill [ v ] + Track Title & Artist + Queue button
 * - Center: Rounded album artwork with ambient glow & swipe-to-skip gesture
 * - Scrubber: Elapsed time pill [ 0:03 ] + thick M3 wavy seek bar + Total time pill [ 4:12 ]
 * - Actions: Expressive pill chips [ ♡ Like ] [ Audio ] [ ≡♫ Lyrics ]
 * - Controls: Expressive squircle containers [ ⤨ ] [ ◀◀ ] [ || (Hero tall pill) ] [ ▶▶ ] [ 🔁 ]
 * - Speed indicator: [ 1x ] clickable to cycle speeds
 * - Interactive Audio Details & Queue modal bottom sheets
 */
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalSharedTransitionApi::class,
)
@Composable
fun AudioPlayerScreen(
    onBackClick: () -> Unit,
    onOpenLyrics: () -> Unit,
    modifier: Modifier = Modifier,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    boundsTransform: BoundsTransform? = null,
    animationsActive: Boolean = true,
) {
    // Collect ONLY non-position chrome fields so normal playback triggers ZERO screen recompositions
    val chromeFlow = remember {
        PlaybackController.state
            .map {
                AudioPlayerChromeState(
                    currentItem = it.currentItem,
                    playing = it.playing,
                    repeatMode = it.repeatMode,
                    shuffle = it.shuffle,
                    playbackSpeed = it.playbackSpeed,
                    queue = it.queue,
                    currentIndex = it.currentIndex,
                    audioTracks = it.audioTracks,
                    activeAudioTrackId = it.activeAudioTrackId,
                )
            }
            .distinctUntilChanged()
    }
    val initialChrome = remember {
        PlaybackController.state.value.let {
            AudioPlayerChromeState(
                currentItem = it.currentItem,
                playing = it.playing,
                repeatMode = it.repeatMode,
                shuffle = it.shuffle,
                playbackSpeed = it.playbackSpeed,
                queue = it.queue,
                currentIndex = it.currentIndex,
                audioTracks = it.audioTracks,
                activeAudioTrackId = it.activeAudioTrackId,
            )
        }
    }
    val state by chromeFlow.collectAsStateWithLifecycle(
        initialValue = initialChrome,
        minActiveState = Lifecycle.State.STARTED,
    )
    val item = state.currentItem

    val context = LocalContext.current
    val view = LocalView.current
    var isLiked by remember(item?.mediaId) {
        mutableStateOf(item?.let { LikedStore.isLiked(it.mediaId) } ?: false)
    }

    var showQueueSheet by remember { mutableStateOf(false) }
    var showAudioInfoSheet by remember { mutableStateOf(false) }
    var artPalette by remember { mutableStateOf<PlaybackColors.LyricsArtPalette?>(null) }
    var dominantColor by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(item?.mediaId) {
        artPalette = PlaybackColors.lyricsArtPalette(context, item)
        dominantColor = artPalette?.primary ?: PlaybackColors.artworkGlowColor(context, item)
    }

    val targetGlowPrimary = remember(artPalette, dominantColor) {
        Color(artPalette?.primary ?: dominantColor ?: 0xFF7B61FF.toInt())
    }
    val targetGlowSecondary = remember(artPalette, dominantColor) {
        Color(artPalette?.secondary ?: dominantColor ?: 0xFFA597C3.toInt())
    }
    val glowPrimary by animateColorAsState(
        targetValue = targetGlowPrimary,
        animationSpec = tween(550),
        label = "glowPrimary"
    )
    val glowSecondary by animateColorAsState(
        targetValue = targetGlowSecondary,
        animationSpec = tween(550),
        label = "glowSecondary"
    )

    // Material 3 Expressive Accent Container Color (vivid HSL-preserved tint for hero & seekbar)
    val targetAccentColor = remember(dominantColor) {
        if (dominantColor != null) {
            val hsl = FloatArray(3)
            androidx.core.graphics.ColorUtils.colorToHSL(dominantColor!!, hsl)
            hsl[1] = hsl[1].coerceIn(0.35f, 0.72f)
            hsl[2] = hsl[2].coerceIn(0.60f, 0.74f)
            Color(androidx.core.graphics.ColorUtils.HSLToColor(hsl))
        } else {
            Color(0xFFA597C3)
        }
    }
    val accentContainerColor by animateColorAsState(
        targetValue = targetAccentColor,
        animationSpec = tween(450),
        label = "accentContainer"
    )

    val controlButtonBg = Color.White.copy(alpha = 0.11f) // Frosted Liquid Glass container
    val controlButtonBorder = Color.White.copy(alpha = 0.18f) // Hairline glass border
    val heroContentColor = Color(0xFF1E1A29) // High-contrast dark charcoal for play/pause icon
    val screenBg = Color(0xFF141218) // Expressive dark background

    // Swipe gesture & directional spring artwork deck state
    val coroutineScope = rememberCoroutineScope()
    val dragAnim = remember { Animatable(0f) }
    var artContainerWidthPx by remember { mutableFloatStateOf(900f) }
    var swipeDirection by remember { mutableIntStateOf(1) } // +1 = forward (next), -1 = backward (previous)
    var optimisticItem by remember { mutableStateOf<PlaybackItem?>(null) }
    var hiddenMediaId by remember { mutableStateOf<String?>(null) }
    var frozenExitMediaId by remember { mutableStateOf<String?>(null) }
    var frozenExitOffsetPx by remember { mutableFloatStateOf(0f) }

    val audioQueueIndices = remember(state.queue) {
        state.queue.indices.filter { state.queue[it].type == PlaybackType.AUDIO }
    }
    val audioPos = remember(audioQueueIndices, state.currentIndex) {
        audioQueueIndices.indexOf(state.currentIndex)
    }
    val nextItem = remember(state.queue, audioQueueIndices, audioPos, state.repeatMode, state.shuffle) {
        if (state.shuffle || audioPos < 0 || audioQueueIndices.isEmpty()) null
        else when {
            audioPos + 1 < audioQueueIndices.size -> state.queue[audioQueueIndices[audioPos + 1]]
            state.repeatMode == Player.REPEAT_MODE_ALL -> state.queue[audioQueueIndices.first()]
            else -> null
        }
    }
    val prevItem = remember(state.queue, audioQueueIndices, audioPos, state.repeatMode, state.shuffle) {
        if (state.shuffle || audioPos < 0 || audioQueueIndices.isEmpty()) null
        else when {
            audioPos - 1 >= 0 -> state.queue[audioQueueIndices[audioPos - 1]]
            state.repeatMode == Player.REPEAT_MODE_ALL -> state.queue[audioQueueIndices.last()]
            else -> null
        }
    }

    // Pre-warm adjacent track bitmaps into RAM LRU cache so incoming swiped artwork renders on frame 0
    LaunchedEffect(nextItem?.mediaId, prevItem?.mediaId) {
        withContext(Dispatchers.IO) {
            listOfNotNull(nextItem, prevItem).forEach { adj ->
                val uri = adj.artworkUri?.takeIf { it.isNotBlank() } ?: adj.localUri
                if (!uri.isNullOrBlank() &&
                    !uri.startsWith("http://", ignoreCase = true) &&
                    !uri.startsWith("https://", ignoreCase = true) &&
                    PlaybackArtworkLoader.peekBitmap(uri, fullQuality = true) == null
                ) {
                    runCatching { PlaybackArtworkLoader.loadUriBitmap(context, uri, fullQuality = true) }
                }
            }
        }
    }

    // Sync real track changes & clear any optimistic/hidden swipe state cleanly
    LaunchedEffect(item?.mediaId) {
        optimisticItem = null
        hiddenMediaId = null
        frozenExitMediaId = null
        frozenExitOffsetPx = 0f
        dragAnim.snapTo(0f)
    }

    // Safety fallback if a swipe triggered no track change (e.g. end of queue or playback error)
    LaunchedEffect(optimisticItem?.mediaId, hiddenMediaId) {
        if (optimisticItem != null || hiddenMediaId != null) {
            delay(850L)
            optimisticItem = null
            hiddenMediaId = null
            frozenExitMediaId = null
            frozenExitOffsetPx = 0f
            dragAnim.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 360f))
        }
    }

    val displayedItem = optimisticItem ?: item
    val latestNextItem by rememberUpdatedState(nextItem)
    val latestPrevItem by rememberUpdatedState(prevItem)
    val latestItem by rememberUpdatedState(item)
    val latestShuffle by rememberUpdatedState(state.shuffle)
    val latestAudioCount by rememberUpdatedState(audioQueueIndices.size)

    var dragDismissY by remember { mutableFloatStateOf(0f) }
    val animatedDismissY by animateFloatAsState(
        targetValue = dragDismissY,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = 420f),
        label = "playerDismissY",
    )

    val artShape = remember { RoundedCornerShape(28.dp) }
    val sharedArtModifier = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            if (boundsTransform != null) {
                Modifier.sharedElement(
                    sharedContentState = rememberSharedContentState(key = "player_artwork"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = boundsTransform,
                    clipInOverlayDuringTransition = OverlayClip(artShape),
                )
            } else {
                Modifier.sharedElement(
                    sharedContentState = rememberSharedContentState(key = "player_artwork"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    clipInOverlayDuringTransition = OverlayClip(artShape),
                )
            }
        }
    } else Modifier

    val isMorphing = sharedTransitionScope?.isTransitionActive == true

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                translationY = animatedDismissY.coerceAtLeast(0f)
                val dismissFrac = (animatedDismissY / 900f).coerceIn(0f, 0.14f)
                scaleX = 1f - dismissFrac * 0.35f
                scaleY = 1f - dismissFrac * 0.35f
            }
            .background(screenBg)
    ) {
        // Atmospheric ambient vignette glow at top of screen
        val ambientColor = glowPrimary.copy(alpha = 0.32f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(420.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(ambientColor, Color.Transparent),
                        startY = 0f,
                        endY = 1000f
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 1. Top Bar: Collapse Button [ v ] + Track Title & Artist (supports swipe-down to collapse)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(onBackClick) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (dragDismissY > 140f) {
                                    dragDismissY = 0f
                                    onBackClick()
                                } else {
                                    dragDismissY = 0f
                                }
                            },
                            onDragCancel = { dragDismissY = 0f },
                            onVerticalDrag = { _, dragAmount ->
                                dragDismissY = (dragDismissY + dragAmount).coerceAtLeast(0f)
                            }
                        )
                    }
                    .padding(top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Collapse button (glass circle pill matching player style)
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(controlButtonBg)
                        .border(1.dp, controlButtonBorder, CircleShape)
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            onBackClick()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.baseline_expand_more_24),
                        contentDescription = stringResource(R.string.back),
                        tint = Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }

                Spacer(Modifier.width(14.dp))

                // Track Title and Artist
                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = item?.title.orEmpty().ifEmpty { stringResource(R.string.now_playing) },
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        ),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = item?.artist?.takeIf { it.isNotBlank() } ?: stringResource(R.string.unknown_artist),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp
                        ),
                        color = Color(0xFFCAC4D0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 2. Center Artwork with GlowView behind it (weight pushes lower controls cleanly down)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f),
                    contentAlignment = Alignment.Center
                ) {
                    // Pure Compose dual-tone radial artwork bloom (zero View interop, pauses when covered/morphing)
                    AudioArtworkGlow(
                        primaryColor = glowPrimary,
                        secondaryColor = glowSecondary,
                        active = state.playing && animationsActive && !isMorphing,
                        modifier = Modifier.fillMaxSize()
                    )

                    // Artwork deck with shared-element spring morph + natural directional swipe-to-skip
                    // Right-to-left drag (< 0) -> Forward (Next); Left-to-right drag (> 0) -> Backward (Previous)
                    Box(
                        modifier = Modifier
                            .fillMaxSize(0.92f)
                            .onSizeChanged { size ->
                                if (size.width > 0) artContainerWidthPx = size.width.toFloat()
                            }
                            .then(sharedArtModifier)
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragEnd = {
                                        val currentOffset = dragAnim.value
                                        val threshold = (artContainerWidthPx * 0.22f).coerceIn(110f, 220f)
                                        when {
                                            // Right-to-left swipe -> Forward (Next track)
                                            currentOffset < -threshold -> {
                                                swipeDirection = 1
                                                HapticUtil.performTabSelect(context, view)
                                                val targetNext = latestNextItem
                                                val cur = latestItem
                                                if (targetNext != null && targetNext.mediaId != cur?.mediaId) {
                                                    frozenExitMediaId = cur?.mediaId
                                                    frozenExitOffsetPx = currentOffset
                                                    optimisticItem = targetNext
                                                    coroutineScope.launch { dragAnim.snapTo(0f) }
                                                    PlaybackController.next()
                                                } else if (latestShuffle && latestAudioCount > 1) {
                                                    hiddenMediaId = cur?.mediaId
                                                    PlaybackController.next()
                                                    coroutineScope.launch {
                                                        dragAnim.animateTo(
                                                            targetValue = -artContainerWidthPx * 1.2f,
                                                            animationSpec = spring(dampingRatio = 0.88f, stiffness = 480f)
                                                        )
                                                    }
                                                } else {
                                                    PlaybackController.next()
                                                    coroutineScope.launch {
                                                        dragAnim.animateTo(
                                                            0f,
                                                            spring(dampingRatio = 0.66f, stiffness = 380f)
                                                        )
                                                    }
                                                }
                                            }
                                            // Left-to-right swipe -> Backward (Previous track)
                                            currentOffset > threshold -> {
                                                swipeDirection = -1
                                                HapticUtil.performTabSelect(context, view)
                                                val willRestartOnly = PlaybackController.state.value.positionMs > 3_000L
                                                val targetPrev = latestPrevItem
                                                val cur = latestItem
                                                if (!willRestartOnly && targetPrev != null && targetPrev.mediaId != cur?.mediaId) {
                                                    frozenExitMediaId = cur?.mediaId
                                                    frozenExitOffsetPx = currentOffset
                                                    optimisticItem = targetPrev
                                                    coroutineScope.launch { dragAnim.snapTo(0f) }
                                                    PlaybackController.previous()
                                                } else if (!willRestartOnly && latestShuffle && latestAudioCount > 1) {
                                                    hiddenMediaId = cur?.mediaId
                                                    PlaybackController.previous()
                                                    coroutineScope.launch {
                                                        dragAnim.animateTo(
                                                            targetValue = artContainerWidthPx * 1.2f,
                                                            animationSpec = spring(dampingRatio = 0.88f, stiffness = 480f)
                                                        )
                                                    }
                                                } else {
                                                    PlaybackController.previous()
                                                    coroutineScope.launch {
                                                        dragAnim.animateTo(
                                                            0f,
                                                            spring(dampingRatio = 0.66f, stiffness = 380f)
                                                        )
                                                    }
                                                }
                                            }
                                            else -> {
                                                coroutineScope.launch {
                                                    dragAnim.animateTo(
                                                        0f,
                                                        spring(dampingRatio = 0.64f, stiffness = 380f)
                                                    )
                                                }
                                            }
                                        }
                                    },
                                    onDragCancel = {
                                        coroutineScope.launch {
                                            dragAnim.animateTo(
                                                0f,
                                                spring(dampingRatio = 0.64f, stiffness = 380f)
                                            )
                                        }
                                    },
                                    onHorizontalDrag = { _, dragAmount ->
                                        coroutineScope.launch {
                                            dragAnim.snapTo(dragAnim.value + dragAmount * 0.92f)
                                        }
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        AnimatedContent(
                            targetState = displayedItem,
                            contentKey = { it?.mediaId ?: "__empty__" },
                            transitionSpec = {
                                val dir = swipeDirection
                                val enterSpec = spring<IntOffset>(dampingRatio = 0.74f, stiffness = 340f)
                                val exitSpec = spring<IntOffset>(dampingRatio = 0.88f, stiffness = 420f)
                                val scaleEnterSpec = spring<Float>(dampingRatio = 0.74f, stiffness = 340f)
                                (slideInHorizontally(animationSpec = enterSpec) { fullWidth ->
                                    if (dir >= 0) fullWidth else -fullWidth
                                } + scaleIn(
                                    initialScale = 0.88f,
                                    animationSpec = scaleEnterSpec
                                ) + fadeIn(tween(180))).togetherWith(
                                    slideOutHorizontally(animationSpec = exitSpec) { fullWidth ->
                                        if (dir >= 0) -fullWidth else fullWidth
                                    } + scaleOut(
                                        targetScale = 0.90f,
                                        animationSpec = tween(220)
                                    ) + fadeOut(tween(180))
                                )
                            },
                            label = "artwork_deck_transition"
                        ) { cardItem ->
                            val isHiddenSwipedOut = cardItem?.mediaId != null && cardItem.mediaId == hiddenMediaId
                            val isFrozenExiting = cardItem?.mediaId != null && cardItem.mediaId == frozenExitMediaId && cardItem.mediaId != displayedItem?.mediaId
                            Card(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        val tx = when {
                                            isFrozenExiting -> frozenExitOffsetPx
                                            else -> dragAnim.value
                                        }
                                        translationX = tx
                                        rotationZ = (tx / 340f).coerceIn(-10f, 10f) * 0.75f
                                        val dragFrac = (abs(tx) / artContainerWidthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                                        val s = 1f - dragFrac * 0.08f
                                        scaleX = s
                                        scaleY = s
                                        alpha = if (isHiddenSwipedOut && dragFrac > 0.95f) 0f else (1f - dragFrac * 0.45f).coerceIn(0.25f, 1f)
                                    },
                                shape = artShape,
                                elevation = CardDefaults.cardElevation(defaultElevation = 10.dp)
                            ) {
                                Box(modifier = Modifier.fillMaxSize()) {
                                    val artUrl = cardItem?.artworkUri?.takeIf { it.isNotBlank() } ?: cardItem?.localUri
                                    if (artUrl != null) {
                                        PicassoImage(
                                            url = artUrl,
                                            contentDescription = cardItem?.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                            placeholderRes = R.drawable.ic_music_downloaded,
                                            fallbackUri = cardItem?.localUri,
                                            fullQuality = true,
                                            deferLoad = isMorphing,
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(Color(0xFF23202C)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_music_downloaded),
                                                contentDescription = null,
                                                tint = Color.White.copy(alpha = 0.4f),
                                                modifier = Modifier.size(72.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // 3. Isolated 60 FPS Native Material 3 Wavy Scrubber (zero parent recompositions)
            AudioPlayerScrubber(
                accentColor = accentContainerColor,
                animationsActive = animationsActive && !isMorphing,
            )

            Spacer(Modifier.height(10.dp))

            // 4. Action Row: [ Like ] [ Audio ] [ Lyrics ]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Like Pill
                Surface(
                    shape = CircleShape,
                    color = controlButtonBg,
                    border = BorderStroke(1.dp, controlButtonBorder),
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable {
                            HapticUtil.performToggle(context, view)
                            item?.let {
                                LikedStore.toggle(it)
                                isLiked = LikedStore.isLiked(it.mediaId)
                            }
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(if (isLiked) R.drawable.ic_favorite else R.drawable.ic_favorite_border),
                            contentDescription = stringResource(R.string.liked),
                            tint = if (isLiked) Color(0xFFFF5252) else Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(if (isLiked) R.string.liked else R.string.like),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            ),
                            color = Color.White
                        )
                    }
                }

                Spacer(Modifier.width(14.dp))

                // Audio Pill
                Surface(
                    shape = CircleShape,
                    color = controlButtonBg,
                    border = BorderStroke(1.dp, controlButtonBorder),
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            showAudioInfoSheet = true
                        }
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.audio),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            ),
                            color = Color.White
                        )
                    }
                }

                Spacer(Modifier.width(14.dp))

                // Lyrics Pill
                Surface(
                    shape = CircleShape,
                    color = controlButtonBg,
                    border = BorderStroke(1.dp, controlButtonBorder),
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            onOpenLyrics()
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_lyrics),
                            contentDescription = stringResource(R.string.lyrics),
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.lyrics),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            ),
                            color = Color.White
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // 5. Main Playback Controls: [ Shuffle ] [ Prev ] [ Play/Pause Hero ] [ Next ] [ Repeat ]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Shuffle
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(controlButtonBg)
                        .border(1.dp, controlButtonBorder, RoundedCornerShape(22.dp))
                        .clickable {
                            HapticUtil.performToggle(context, view)
                            PlaybackController.toggleShuffle()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_shuffle),
                        contentDescription = stringResource(R.string.shuffle),
                        tint = if (state.shuffle) Color(0xFFD0BCFF) else Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }

                // Previous
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(controlButtonBg)
                        .border(1.dp, controlButtonBorder, RoundedCornerShape(22.dp))
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            swipeDirection = -1
                            PlaybackController.previous()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_skip_previous),
                        contentDescription = stringResource(R.string.previous),
                        tint = Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }

                // Hero Play / Pause
                Box(
                    modifier = Modifier
                        .size(width = 78.dp, height = 88.dp)
                        .clip(RoundedCornerShape(30.dp))
                        .background(accentContainerColor)
                        .clickable {
                            HapticUtil.performToggle(context, view)
                            val player = PlaybackController.player()
                            if (player == null || player.mediaItemCount == 0) {
                                PlaybackController.resume()
                            } else {
                                PlaybackController.togglePlayPause()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(
                            if (state.playing) R.drawable.ic_lyrics_pause else R.drawable.ic_lyrics_play
                        ),
                        contentDescription = stringResource(if (state.playing) R.string.pause else R.string.play),
                        tint = heroContentColor,
                        modifier = Modifier.size(38.dp)
                    )
                }

                // Next
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(controlButtonBg)
                        .border(1.dp, controlButtonBorder, RoundedCornerShape(22.dp))
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            swipeDirection = 1
                            PlaybackController.next()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_skip_next),
                        contentDescription = stringResource(R.string.next),
                        tint = Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }

                // Repeat
                val repeatMode = state.repeatMode
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(controlButtonBg)
                        .border(1.dp, controlButtonBorder, RoundedCornerShape(22.dp))
                        .clickable {
                            HapticUtil.performToggle(context, view)
                            PlaybackController.cycleRepeatMode()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(
                            when (repeatMode) {
                                Player.REPEAT_MODE_ONE -> R.drawable.ic_repeat_one
                                Player.REPEAT_MODE_ALL -> R.drawable.ic_repeat
                                else -> R.drawable.ic_repeat
                            }
                        ),
                        contentDescription = stringResource(R.string.repeat),
                        tint = if (repeatMode != Player.REPEAT_MODE_OFF) Color(0xFFD0BCFF) else Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // 6. Speed Selector [ 1x ]
            val currentSpeed = state.playbackSpeed
            val speedDisplay = if (currentSpeed % 1.0f == 0f) "${currentSpeed.toInt()}x" else "${currentSpeed}x"
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(controlButtonBg)
                    .border(1.dp, controlButtonBorder, CircleShape)
                    .clickable {
                        HapticUtil.performTabSelect(context, view)
                        val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
                        val nextIdx = ((speeds.indexOf(state.playbackSpeed) + 1) % speeds.size).coerceAtLeast(0)
                        PlaybackController.setPlaybackSpeed(speeds[nextIdx])
                    }
                    .padding(horizontal = 16.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = speedDisplay,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    ),
                    color = Color.White
                )
            }

            // Bottom queue handle indicator pill (matches old player bottom bar affordance)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        HapticUtil.performTabSelect(context, view)
                        showQueueSheet = true
                    }
                    .padding(top = 6.dp, bottom = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 38.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.28f))
                )
            }
        }

        // 7. Audio Details Bottom Sheet
        if (showAudioInfoSheet) {
            @Suppress("DEPRECATION")
            val infoSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { showAudioInfoSheet = false },
                sheetState = infoSheetState
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.audio),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(16.dp))

                    Text(
                        text = item?.title.orEmpty().ifEmpty { stringResource(R.string.now_playing) },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = item?.artist ?: stringResource(R.string.unknown_artist),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(Modifier.height(16.dp))

                    item?.durationMs?.let {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "Duration",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                it.toStringTimeStamp(),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    item?.album?.takeIf { it.isNotBlank() }?.let {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "Album",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                it,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // Multi-language / container audio track selector row
                    val activeAudioLabel = remember(state.activeAudioTrackId, state.audioTracks, state.currentItem?.mediaId) {
                        com.deniscerri.ytdl.ui.play.VideoPlayerOverlays.getActiveAudioTrackLabel(PlaybackController.player())
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                HapticUtil.performTabSelect(context, view)
                                showAudioInfoSheet = false
                                com.deniscerri.ytdl.ui.play.VideoPlayerOverlays.showAudioTrackSheet(
                                    context = context,
                                    player = PlaybackController.player(),
                                )
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_language),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = stringResource(R.string.audio_track),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(
                                text = activeAudioLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
                                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                                    putExtra(
                                        AudioEffect.EXTRA_AUDIO_SESSION,
                                        PlaybackController.player()?.audioSessionId ?: 0
                                    )
                                }
                                if (intent.resolveActivity(context.packageManager) != null) {
                                    context.startActivity(intent)
                                }
                                showAudioInfoSheet = false
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("Equalizer")
                        }

                        FilledTonalButton(
                            onClick = {
                                showAudioInfoSheet = false
                                showQueueSheet = true
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text(stringResource(R.string.queue))
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        // 8. Queue Modal Bottom Sheet
        if (showQueueSheet) {
            @Suppress("DEPRECATION")
            val queueSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { showQueueSheet = false },
                sheetState = queueSheetState
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${stringResource(R.string.queue)} (${state.queue.size})",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )

                        Text(
                            text = stringResource(R.string.clear_queue),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.clickable {
                                PlaybackController.clearQueue()
                                showQueueSheet = false
                            }
                        )
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        itemsIndexed(state.queue) { index, queueItem ->
                            val isCurrent = index == state.currentIndex
                            PlayTrackRow(
                                title = queueItem.title,
                                subtitle = queueItem.artist,
                                artworkUri = queueItem.artworkUri?.takeIf { it.isNotBlank() } ?: queueItem.localUri,
                                durationText = queueItem.durationMs?.toStringTimeStamp(),
                                isVideo = queueItem.type == PlaybackType.VIDEO,
                                isPlaying = isCurrent && state.playing,
                                shape = segmentedItemShape(index, state.queue.size),
                                onClick = {
                                    PlaybackController.playAt(index)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Pure Compose GPU radial artwork halo with smooth HSL dual-tone bloom.
 * Replaces legacy AndroidView(GlowView) interop and pauses completely when idle or covered.
 */
@Composable
private fun AudioArtworkGlow(
    primaryColor: Color,
    secondaryColor: Color,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    var phase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        var lastNs = 0L
        while (true) {
            withFrameNanos { ns ->
                if (lastNs != 0L) {
                    val dtSec = ((ns - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    phase = (phase + dtSec) % 32f
                }
                lastNs = ns
            }
        }
    }

    val stops = remember(primaryColor, secondaryColor) {
        listOf(
            primaryColor.copy(alpha = 0.72f),
            secondaryColor.copy(alpha = 0.42f),
            primaryColor.copy(alpha = 0.14f),
            primaryColor.copy(alpha = 0f),
        )
    }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val cx = w * 0.5f
        val cy = h * 0.5f
        val radius = (min(w, h) * 0.5f) * 0.96f
        val harmonic = if (active) {
            (0.65f * sin(2.0 * PI * (phase / 3.2f)) + 0.35f * sin(4.0 * PI * (phase / 3.2f) + 0.4)).toFloat()
        } else {
            0f
        }
        val breathScale = (1f + 0.075f * harmonic).coerceIn(0.94f, 1.10f)
        val alphaMod = (0.86f + 0.14f * harmonic).coerceIn(0.68f, 1f)
        val brush = Brush.radialGradient(
            colors = stops,
            center = Offset(cx, cy),
            radius = radius.coerceAtLeast(1f)
        )
        scale(breathScale, breathScale, pivot = Offset(cx, cy)) {
            drawCircle(brush = brush, radius = radius, center = Offset(cx, cy), alpha = alphaMod)
        }
    }
}

/**
 * Isolated 60 FPS native Material 3 Expressive wavy progress scrubber.
 *
 * - Reads smooth frame-interpolated position strictly inside draw/layout lambdas
 *   (`progress = { ... }`, `Modifier.offset { ... }`) for zero recompositions per frame.
 * - Throttles elapsed/remaining timestamps to 1 Hz via `derivedStateOf`.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AudioPlayerScrubber(
    accentColor: Color,
    animationsActive: Boolean,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current

    val scrubberFlow = remember {
        PlaybackController.state
            .map {
                AudioScrubberState(
                    mediaId = it.currentItem?.mediaId,
                    positionMs = it.positionMs,
                    durationMs = it.durationMs,
                    playing = it.playing,
                    playbackSpeed = it.playbackSpeed,
                )
            }
            .distinctUntilChanged()
    }
    val initialScrubber = remember {
        PlaybackController.state.value.let {
            AudioScrubberState(
                mediaId = it.currentItem?.mediaId,
                positionMs = it.positionMs,
                durationMs = it.durationMs,
                playing = it.playing,
                playbackSpeed = it.playbackSpeed,
            )
        }
    }
    val scrubber by scrubberFlow.collectAsStateWithLifecycle(
        initialValue = initialScrubber,
        minActiveState = Lifecycle.State.STARTED,
    )

    var showRemainingTime by remember { mutableStateOf(false) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubProgress by remember { mutableFloatStateOf(0f) }
    var trackWidthPx by remember { mutableFloatStateOf(0f) }

    val duration = scrubber.durationMs.coerceAtLeast(0L)
    val smoothPosState = remember { mutableLongStateOf(scrubber.positionMs) }
    LaunchedEffect(scrubber.mediaId, scrubber.positionMs) {
        smoothPosState.longValue = scrubber.positionMs
    }
    LaunchedEffect(scrubber.mediaId, scrubber.playing, scrubber.playbackSpeed, animationsActive, isScrubbing) {
        if (!scrubber.playing || !animationsActive || isScrubbing) return@LaunchedEffect
        var anchorPos = scrubber.positionMs
        var anchorUptime = android.os.SystemClock.uptimeMillis()
        while (true) {
            delay(250L)
            val now = android.os.SystemClock.uptimeMillis()
            val latestBase = PlaybackController.state.value.positionMs
            val estRaw = anchorPos + ((now - anchorUptime) * scrubber.playbackSpeed).toLong()
            if (abs(latestBase - estRaw) > 600L) {
                anchorPos = latestBase
                anchorUptime = now
                smoothPosState.longValue = latestBase.coerceIn(0L, duration.coerceAtLeast(latestBase))
            } else {
                smoothPosState.longValue = estRaw.coerceIn(0L, duration.coerceAtLeast(estRaw))
            }
        }
    }

    val waveStroke = remember(density) {
        Stroke(width = with(density) { 4.dp.toPx() }, cap = StrokeCap.Round)
    }
    val maxPadPx = remember(density) { with(density) { 9.dp.toPx() } }
    val dotSize by animateDpAsState(
        targetValue = if (isScrubbing) 18.dp else 13.dp,
        label = "dotThumbSize"
    )
    val dotSizePx = with(density) { dotSize.toPx() }

    val elapsedSecond by remember(duration) {
        derivedStateOf {
            val posMs = if (isScrubbing) {
                (scrubProgress * duration).toLong()
            } else {
                smoothPosState.longValue.coerceIn(0L, duration.coerceAtLeast(0L))
            }
            (posMs / 1000L) * 1000L
        }
    }

    fun currentFraction(): Float {
        if (isScrubbing) return scrubProgress.coerceIn(0f, 1f)
        if (duration <= 0L) return 0f
        return (smoothPosState.longValue.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    }

    val waveActive = scrubber.playing && animationsActive

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Elapsed time pill [ 0:03 ] (recomposes at most 1x/sec)
        Surface(
            shape = CircleShape,
            color = accentColor,
            shadowElevation = 2.dp
        ) {
            Text(
                text = elapsedSecond.toStringTimeStamp(),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                ),
                color = Color.White,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .height(36.dp)
                .padding(horizontal = 6.dp)
                .onSizeChanged { trackWidthPx = it.width.toFloat() }
                .pointerInput(duration) {
                    fun fractionAt(x: Float): Float {
                        val span = (size.width - maxPadPx * 2f).coerceAtLeast(1f)
                        return ((x - maxPadPx) / span).coerceIn(0f, 1f)
                    }
                    detectTapGestures { offset ->
                        val fraction = fractionAt(offset.x)
                        scrubProgress = fraction
                        HapticUtil.performStepTick(context, view)
                        PlaybackController.seekTo((fraction * duration).toLong())
                    }
                }
                .pointerInput(duration) {
                    fun fractionAt(x: Float): Float {
                        val span = (size.width - maxPadPx * 2f).coerceAtLeast(1f)
                        return ((x - maxPadPx) / span).coerceIn(0f, 1f)
                    }
                    var lastStep = -1
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isScrubbing = true
                            val fraction = fractionAt(offset.x)
                            scrubProgress = fraction
                            lastStep = (fraction * 25f).roundToInt()
                            HapticUtil.performStepTick(context, view)
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val fraction = fractionAt(change.position.x)
                            scrubProgress = fraction
                            val step = (fraction * 25f).roundToInt()
                            if (step != lastStep) {
                                lastStep = step
                                HapticUtil.performStepTick(context, view)
                            }
                        },
                        onDragEnd = {
                            val targetMs = (scrubProgress * duration).toLong()
                            isScrubbing = false
                            PlaybackController.seekTo(targetMs)
                        },
                        onDragCancel = {
                            isScrubbing = false
                        }
                    )
                },
            contentAlignment = Alignment.CenterStart
        ) {
            LinearWavyProgressIndicator(
                progress = { currentFraction() },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 9.dp),
                color = accentColor,
                trackColor = Color(0xFF383445),
                stroke = waveStroke,
                trackStroke = waveStroke,
                gapSize = 0.dp,
                stopSize = 0.dp,
                wavelength = WavyProgressIndicatorDefaults.LinearDeterminateWavelength,
                waveSpeed = 24.dp,
                amplitude = { _ -> if (waveActive) 1f else 0f },
            )

            Box(
                modifier = Modifier
                    .offset {
                        val span = (trackWidthPx - maxPadPx * 2f).coerceAtLeast(0f)
                        val x = (maxPadPx + span * currentFraction() - dotSizePx * 0.5f).roundToInt()
                        IntOffset(x, 0)
                    }
                    .size(dotSize)
                    .background(accentColor, CircleShape)
            )
        }

        // Total or Remaining time pill [ 4:12 ]
        Surface(
            shape = CircleShape,
            color = accentColor,
            shadowElevation = 2.dp,
            modifier = Modifier
                .clip(CircleShape)
                .clickable {
                    HapticUtil.performTabSelect(context, view)
                    showRemainingTime = !showRemainingTime
                }
        ) {
            Text(
                text = if (showRemainingTime && duration > elapsedSecond) {
                    "-${(duration - elapsedSecond).toStringTimeStamp()}"
                } else {
                    duration.toStringTimeStamp()
                },
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                ),
                color = Color.White,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
            )
        }
    }
}
