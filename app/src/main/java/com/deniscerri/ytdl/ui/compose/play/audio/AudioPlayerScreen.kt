package com.deniscerri.ytdl.ui.compose.play.audio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore
import com.deniscerri.ytdl.ui.compose.play.seekbar.ExpressiveSeekbarCanvas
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.lyrics.LyricsFormat
import com.deniscerri.ytdl.lyrics.LyricsProviderRegistry
import com.deniscerri.ytdl.lyrics.LyricsTagReader
import com.deniscerri.ytdl.lyrics.parse.LyricsParserRegistry
import com.deniscerri.ytdl.playback.LikedStore
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.playback.audio.EqualizerStore
import com.deniscerri.ytdl.playback.model.PlaybackAudioTrack
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackSource
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.search.MediaSearchIndexer
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.ui.compose.play.PlayingEqualizerBars
import com.deniscerri.ytdl.ui.compose.theme.AudioArtworkShape
import com.deniscerri.ytdl.ui.compose.theme.AudioBackdropStyle
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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

    var showAudioInfoSheet by remember { mutableStateOf(false) }
    var showEqualizerSheet by remember { mutableStateOf(false) }
    val queueProgress = remember { Animatable(0f) }
    val isQueueOpen by remember { derivedStateOf { queueProgress.value > 0.01f } }
    EqualizerStore.init(context)
    val eqState by EqualizerStore.state.collectAsStateWithLifecycle()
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

    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    val uiStyle = themeConfig.uiStyle
    val vinylRotationDeg = remember { mutableFloatStateOf(0f) }
    val spinVinyl = uiStyle.audioArtworkShape == AudioArtworkShape.VINYL_DISC &&
        state.playing &&
        animationsActive &&
        !isQueueOpen
    LaunchedEffect(spinVinyl) {
        if (!spinVinyl) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastNanos != 0L) {
                    val dt = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    vinylRotationDeg.floatValue = (vinylRotationDeg.floatValue + dt * 15f) % 360f
                }
                lastNanos = frameNanos
            }
        }
    }

    val artShape: androidx.compose.ui.graphics.Shape = when (uiStyle.audioArtworkShape) {
        AudioArtworkShape.VINYL_DISC -> CircleShape
        AudioArtworkShape.M3E_SCALLOP -> MaterialShapes.Cookie12Sided.toShape()
        AudioArtworkShape.ROUNDED_SQUARE -> RoundedCornerShape(uiStyle.cornerRoundness.outerDp.dp)
    }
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
    val density = LocalDensity.current

    fun openMorphQueue() {
        coroutineScope.launch {
            queueProgress.animateTo(1f, spring(dampingRatio = 0.86f, stiffness = 360f))
        }
    }

    fun closeMorphQueue() {
        coroutineScope.launch {
            queueProgress.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 380f))
        }
    }

    BackHandler(enabled = isQueueOpen) {
        closeMorphQueue()
    }

    // Captured root-space bounds of the player's artwork & transport trio for seamless 0->1 morph
    var rootTopLeftPx by remember { mutableStateOf(Offset.Zero) }
    var artOriginPosPx by remember { mutableStateOf(Offset.Zero) }
    var artOriginSizePx by remember { mutableFloatStateOf(0f) }
    var trioOriginCenterPx by remember { mutableStateOf(Offset.Zero) }
    var trioOriginWidthPx by remember { mutableFloatStateOf(0f) }

    val effectiveScreenBg = if (uiStyle.audioBackdropStyle == AudioBackdropStyle.PURE_OLED) {
        Color.Black
    } else {
        screenBg
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords -> rootTopLeftPx = coords.positionInRoot() }
            .graphicsLayer {
                translationY = animatedDismissY.coerceAtLeast(0f)
                val dismissFrac = (animatedDismissY / 900f).coerceIn(0f, 0.14f)
                scaleX = 1f - dismissFrac * 0.35f
                scaleY = 1f - dismissFrac * 0.35f
            }
            .background(effectiveScreenBg)
    ) {
        val screenMaxWidth = maxWidth
        val screenMaxHeight = maxHeight
        val isLandscape = screenMaxWidth > screenMaxHeight && screenMaxHeight < 540.dp
        val qProg = queueProgress.value.coerceIn(0f, 1f)
        val mainContentAlpha = (1f - qProg * 1.65f).coerceIn(0f, 1f)
        val hideMorphSources = qProg > 0.002f

        // Sibling touch-blocker BEHIND all buttons/content inside AudioPlayerScreen so empty-space
        // touches never bleed through to the underlying shell tabs/MiniPlayer, while interactive
        // children above it receive completely untouched pointer events (no Final-pass click cancel).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
        )

        // Atmospheric ambient backdrop obeying AudioBackdropStyle & glassIntensity
        val glowScale = uiStyle.clampedGlassIntensity
        when (uiStyle.audioBackdropStyle) {
            AudioBackdropStyle.PURE_OLED -> Unit
            AudioBackdropStyle.MESH_GRADIENT -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    glowPrimary.copy(alpha = 0.34f * glowScale.coerceAtLeast(0.4f)),
                                    glowSecondary.copy(alpha = 0.22f * glowScale.coerceAtLeast(0.4f)),
                                    Color.Transparent,
                                ),
                            )
                        )
                )
            }
            AudioBackdropStyle.VIBRANT_GLOW -> {
                val ambientColor = glowPrimary.copy(alpha = 0.32f * glowScale)
                if (ambientColor.alpha > 0.01f) {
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
                }
            }
        }

        // Reusable Artwork + Glow Deck (bounded cleanly in both portrait and landscape)
        @Composable
        fun ArtworkDeckSection(modifier: Modifier = Modifier) {
            Box(
                modifier = modifier,
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .aspectRatio(1f, matchHeightConstraintsFirst = isLandscape),
                    contentAlignment = Alignment.Center
                ) {
                    if (uiStyle.audioBackdropStyle != AudioBackdropStyle.PURE_OLED && glowScale > 0.05f) {
                        AudioArtworkGlow(
                            primaryColor = glowPrimary,
                            secondaryColor = glowSecondary,
                            active = state.playing && animationsActive && !isMorphing && !hideMorphSources,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = mainContentAlpha * glowScale }
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize(if (isLandscape) 0.90f else 0.92f)
                            .onGloballyPositioned { coords ->
                                if (!hideMorphSources && coords.size.width > 0) {
                                    artOriginPosPx = coords.positionInRoot() - rootTopLeftPx
                                    artOriginSizePx = coords.size.width.toFloat()
                                }
                            }
                            .onSizeChanged { size ->
                                if (size.width > 0) artContainerWidthPx = size.width.toFloat()
                            }
                            .graphicsLayer { alpha = if (hideMorphSources) 0f else 1f }
                            .then(sharedArtModifier)
                            .pointerInput(hideMorphSources) {
                                if (hideMorphSources) return@pointerInput
                                detectHorizontalDragGestures(
                                    onDragEnd = {
                                        val currentOffset = dragAnim.value
                                        val threshold = (artContainerWidthPx * 0.22f).coerceIn(110f, 220f)
                                        when {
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
                                        val vinylSpin = if (uiStyle.audioArtworkShape == AudioArtworkShape.VINYL_DISC) {
                                            vinylRotationDeg.floatValue
                                        } else 0f
                                        rotationZ = ((tx / 340f).coerceIn(-10f, 10f) * 0.75f) + vinylSpin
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
                                        if (uiStyle.audioArtworkShape == AudioArtworkShape.VINYL_DISC) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.Center)
                                                    .size(56.dp)
                                                    .clip(CircleShape)
                                                    .background(Color.Black.copy(alpha = 0.58f))
                                                    .border(2.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(16.dp)
                                                        .clip(CircleShape)
                                                        .background(effectiveScreenBg)
                                                        .border(1.5.dp, Color.White.copy(alpha = 0.55f), CircleShape),
                                                )
                                            }
                                        }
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
        }

        @Composable
        fun TitleArtistBlock(modifier: Modifier = Modifier) {
            Column(
                modifier = modifier
                    .clip(RoundedCornerShape(12.dp))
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
                    .clickable {
                        HapticUtil.performTabSelect(context, view)
                        showAudioInfoSheet = true
                    }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                Text(
                    text = item?.title.orEmpty().ifEmpty { stringResource(R.string.now_playing) },
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = if (isLandscape) 17.sp else 18.sp
                    ),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = item?.artist?.takeIf { it.isNotBlank() } ?: stringResource(R.string.unknown_artist),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = if (isLandscape) 13.sp else 14.sp
                    ),
                    color = Color(0xFFCAC4D0),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        @Composable
        fun ActionPillsRow(compact: Boolean) {
            val hPad = if (compact) 14.dp else 18.dp
            val vPad = if (compact) 8.dp else 10.dp
            val gap = if (compact) 10.dp else 14.dp
            val fontSize = if (compact) 13.sp else 14.sp
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = if (compact) 2.dp else 4.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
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
                        modifier = Modifier.padding(horizontal = hPad, vertical = vPad),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(if (isLiked) R.drawable.ic_favorite else R.drawable.ic_favorite_border),
                            contentDescription = stringResource(R.string.liked),
                            tint = if (isLiked) Color(0xFFFF5252) else Color.White,
                            modifier = Modifier.size(if (compact) 16.dp else 18.dp)
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = stringResource(if (isLiked) R.string.liked else R.string.like),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = fontSize
                            ),
                            color = Color.White
                        )
                    }
                }

                Spacer(Modifier.width(gap))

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
                        modifier = Modifier.padding(horizontal = if (compact) 18.dp else 22.dp, vertical = vPad),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.audio),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = fontSize
                            ),
                            color = Color.White
                        )
                    }
                }

                Spacer(Modifier.width(gap))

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
                        modifier = Modifier.padding(horizontal = hPad, vertical = vPad),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_lyrics),
                            contentDescription = stringResource(R.string.lyrics),
                            tint = Color.White,
                            modifier = Modifier.size(if (compact) 16.dp else 18.dp)
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = stringResource(R.string.lyrics),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = fontSize
                            ),
                            color = Color.White
                        )
                    }
                }
            }
        }

        @Composable
        fun TransportRow(compact: Boolean) {
            val outerSize = if (compact) 38.dp else 46.dp
            val outerCorner = if (compact) 14.dp else 16.dp
            val skipSize = if (compact) 44.dp else 52.dp
            val skipCorner = if (compact) 16.dp else 20.dp
            val heroW = if (compact) 60.dp else 72.dp
            val heroH = if (compact) 64.dp else 78.dp
            val heroCorner = if (compact) 22.dp else 26.dp
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Shuffle
                Box(
                    modifier = Modifier
                        .size(outerSize)
                        .clip(RoundedCornerShape(outerCorner))
                        .background(controlButtonBg)
                        .border(1.dp, controlButtonBorder, RoundedCornerShape(outerCorner))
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
                        modifier = Modifier.size(if (compact) 19.dp else 21.dp)
                    )
                }

                // Morphable Trio: [ Prev ] [ Play/Pause Hero ] [ Next ]
                Row(
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            if (!hideMorphSources && coords.size.width > 0) {
                                val pos = coords.positionInRoot() - rootTopLeftPx
                                trioOriginCenterPx = Offset(
                                    pos.x + coords.size.width * 0.5f,
                                    pos.y + coords.size.height * 0.5f,
                                )
                                trioOriginWidthPx = coords.size.width.toFloat()
                            }
                        }
                        .graphicsLayer { alpha = if (hideMorphSources) 0f else 1f },
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(skipSize)
                            .clip(RoundedCornerShape(skipCorner))
                            .background(controlButtonBg)
                            .border(1.dp, controlButtonBorder, RoundedCornerShape(skipCorner))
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
                            modifier = Modifier.size(if (compact) 21.dp else 24.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(width = heroW, height = heroH)
                            .clip(RoundedCornerShape(heroCorner))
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
                            modifier = Modifier.size(if (compact) 30.dp else 36.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(skipSize)
                            .clip(RoundedCornerShape(skipCorner))
                            .background(controlButtonBg)
                            .border(1.dp, controlButtonBorder, RoundedCornerShape(skipCorner))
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
                            modifier = Modifier.size(if (compact) 21.dp else 24.dp)
                        )
                    }
                }

                // Repeat
                val repeatMode = state.repeatMode
                Box(
                    modifier = Modifier
                        .size(outerSize)
                        .clip(RoundedCornerShape(outerCorner))
                        .background(controlButtonBg)
                        .border(1.dp, controlButtonBorder, RoundedCornerShape(outerCorner))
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
                        modifier = Modifier.size(if (compact) 19.dp else 21.dp)
                    )
                }
            }
        }

        // Option A: Balanced 3-Slot Compact-Icon Bottom Utility Row: [ EQ ]  [ 1x ]  [ Queue ]
        // plus a sleek pull-up handle right underneath [ 1x ] for smooth swipe-up Queue morphing.
        @Composable
        fun BottomUtilityRow(compact: Boolean) {
            val iconBtnSize = if (compact) 38.dp else 42.dp
            val currentSpeed = state.playbackSpeed
            val speedDisplay = if (currentSpeed % 1.0f == 0f) "${currentSpeed.toInt()}x" else "${currentSpeed}x"
            val dragSpanPx = with(density) { (screenMaxHeight * 0.65f).toPx() }.coerceAtLeast(1f)
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Left: Compact Equalizer icon (glows with track accent tint when active)
                    Box(
                        modifier = Modifier
                            .size(iconBtnSize)
                            .clip(CircleShape)
                            .background(if (eqState.enabled) accentContainerColor.copy(alpha = 0.24f) else controlButtonBg)
                            .border(
                                1.dp,
                                if (eqState.enabled) accentContainerColor.copy(alpha = 0.72f) else controlButtonBorder,
                                CircleShape,
                            )
                            .clickable {
                                HapticUtil.performTabSelect(context, view)
                                showEqualizerSheet = true
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_equalizer),
                            contentDescription = "Equalizer",
                            tint = if (eqState.enabled) accentContainerColor else Color.White,
                            modifier = Modifier.size(if (compact) 19.dp else 21.dp),
                        )
                    }

                    // Center: Speed selector pill [ 1x ]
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
                            .padding(horizontal = 16.dp, vertical = if (compact) 6.dp else 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = speedDisplay,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = if (compact) 13.sp else 14.sp
                            ),
                            color = Color.White
                        )
                    }

                    // Right: Compact Queue icon (tap or drag up smoothly)
                    Box(
                        modifier = Modifier
                            .size(iconBtnSize)
                            .clip(CircleShape)
                            .background(controlButtonBg)
                            .border(1.dp, controlButtonBorder, CircleShape)
                            .pointerInput(dragSpanPx) {
                                detectVerticalDragGestures(
                                    onDragEnd = {
                                        if (queueProgress.value > 0.14f) openMorphQueue()
                                        else closeMorphQueue()
                                    },
                                    onDragCancel = { closeMorphQueue() },
                                    onVerticalDrag = { _, dragAmount ->
                                        val delta = -dragAmount / dragSpanPx
                                        coroutineScope.launch {
                                            queueProgress.snapTo((queueProgress.value + delta).coerceIn(0f, 1f))
                                        }
                                    },
                                )
                            }
                            .clickable {
                                HapticUtil.performTabSelect(context, view)
                                openMorphQueue()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_chapter_list),
                            contentDescription = stringResource(R.string.queue),
                            tint = Color.White,
                            modifier = Modifier.size(if (compact) 19.dp else 21.dp),
                        )
                    }
                }

                // Sleek pull-up handle under [ 1x ] (zero peeking sheet; drag up or tap to morph Queue)
                Box(
                    modifier = Modifier
                        .padding(top = if (compact) 4.dp else 8.dp)
                        .size(width = 120.dp, height = if (compact) 18.dp else 24.dp)
                        .pointerInput(dragSpanPx) {
                            detectVerticalDragGestures(
                                onDragEnd = {
                                    if (queueProgress.value > 0.14f) openMorphQueue()
                                    else closeMorphQueue()
                                },
                                onDragCancel = { closeMorphQueue() },
                                onVerticalDrag = { _, dragAmount ->
                                    val delta = -dragAmount / dragSpanPx
                                    coroutineScope.launch {
                                        queueProgress.snapTo((queueProgress.value + delta).coerceIn(0f, 1f))
                                    }
                                },
                            )
                        }
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            openMorphQueue()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 38.dp, height = 4.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.36f)),
                    )
                }
            }
        }

        // Main Adaptive Content (Portrait single-column vs Landscape two-pane)
        if (isLandscape) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    .padding(horizontal = 18.dp, vertical = 8.dp)
                    .graphicsLayer {
                        alpha = mainContentAlpha
                        val s = 1f - 0.03f * qProg
                        scaleX = s
                        scaleY = s
                    },
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left Pane: Collapse button + Artwork card cleanly bounded by available height
                Box(
                    modifier = Modifier
                        .weight(0.42f)
                        .fillMaxHeight(),
                ) {
                    ArtworkDeckSection(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxHeight(0.84f)
                            .padding(top = 12.dp),
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .size(40.dp)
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
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                // Right Pane: Title/Artist + Scrubber + Actions + Transport + Option A Utility Bar
                Column(
                    modifier = Modifier
                        .weight(0.58f)
                        .fillMaxHeight()
                        .padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.SpaceEvenly,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    TitleArtistBlock(modifier = Modifier.fillMaxWidth())
                    AudioPlayerScrubber(
                        accentColor = accentContainerColor,
                        animationsActive = animationsActive && !isMorphing && !isQueueOpen,
                    )
                    ActionPillsRow(compact = true)
                    TransportRow(compact = true)
                    BottomUtilityRow(compact = true)
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 6.dp)
                    .graphicsLayer {
                        alpha = mainContentAlpha
                        val s = 1f - 0.03f * qProg
                        scaleX = s
                        scaleY = s
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 1. Top Bar: Collapse Button [ v ] + Track Title & Artist
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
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

                    TitleArtistBlock(modifier = Modifier.weight(1f))
                }

                // 2. Center Artwork + Glow (weight pushes lower controls cleanly down)
                ArtworkDeckSection(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(vertical = 8.dp),
                )

                Spacer(Modifier.height(6.dp))

                // 3. Isolated 60 FPS Wavy Scrubber
                AudioPlayerScrubber(
                    accentColor = accentContainerColor,
                    animationsActive = animationsActive && !isMorphing && !isQueueOpen,
                )

                Spacer(Modifier.height(10.dp))

                // 4. Action Row: [ Like ] [ Audio ] [ Lyrics ]
                ActionPillsRow(compact = false)

                Spacer(Modifier.height(16.dp))

                // 5. Main Playback Controls: [ Shuffle ] [ Prev ] [ Play/Pause ] [ Next ] [ Repeat ]
                TransportRow(compact = false)

                Spacer(Modifier.height(12.dp))

                // 6. Option A Compact Icons Row: [ EQ ]  [ 1x ]  [ Queue ] (zero peeking lip!)
                BottomUtilityRow(compact = false)

                Spacer(Modifier.height(6.dp))
            }
        }

        // ── YouTube Music-Style Morphing Queue Layer (Zero peek when qProg == 0f) ─
        if (qProg > 0.002f) {
            val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
            val fullWpx = with(density) { screenMaxWidth.toPx() }
            val fullHpx = with(density) { screenMaxHeight.toPx() }
            val miniHeaderHpx = with(density) { 68.dp.toPx() }
            val panelTopPx = statusTopPx + miniHeaderHpx
            val panelHeightPx = (fullHpx - panelTopPx).coerceAtLeast(1f)

            // Artwork morph endpoints: big artwork -> top-left 48dp thumbnail
            val endArtSizePx = with(density) { 48.dp.toPx() }
            val endArtXpx = with(density) { 16.dp.toPx() }
            val endArtYpx = statusTopPx + with(density) { 10.dp.toPx() }
            val startArtSizePx = if (artOriginSizePx > 0f) artOriginSizePx else with(density) { 260.dp.toPx() }
            val startArtXpx = if (artOriginSizePx > 0f) artOriginPosPx.x else (fullWpx - startArtSizePx) * 0.5f
            val startArtYpx = if (artOriginSizePx > 0f) artOriginPosPx.y else fullHpx * 0.22f

            val curArtSizePx = startArtSizePx + (endArtSizePx - startArtSizePx) * qProg
            val curArtXpx = startArtXpx + (endArtXpx - startArtXpx) * qProg
            val curArtYpx = startArtYpx + (endArtYpx - startArtYpx) * qProg
            val curArtCorner = lerp(28.dp, 10.dp, qProg)

            // Transport trio morph endpoints: center transport trio -> top-right squarish mini controls
            val endTrioWpx = with(density) { 134.dp.toPx() }
            val endTrioCenterXpx = fullWpx - with(density) { 14.dp.toPx() } - endTrioWpx * 0.5f
            val endTrioCenterYpx = statusTopPx + with(density) { 34.dp.toPx() }
            val startTrioCenterXpx = if (trioOriginWidthPx > 0f) trioOriginCenterPx.x else fullWpx * 0.5f
            val startTrioCenterYpx = if (trioOriginWidthPx > 0f) trioOriginCenterPx.y else fullHpx * 0.78f
            val curTrioCenterXpx = startTrioCenterXpx + (endTrioCenterXpx - startTrioCenterXpx) * qProg
            val curTrioCenterYpx = startTrioCenterYpx + (endTrioCenterYpx - startTrioCenterYpx) * qProg
            val curTrioScale = 1.24f - 0.24f * qProg
            val miniSkipCorner = lerp(20.dp, 12.dp, qProg)
            val miniHeroCorner = lerp(26.dp, 14.dp, qProg)

            // Harmonious dark artwork-tinted sheet backdrop (zero harsh white flash)
            val queueSheetTint = remember(glowPrimary) {
                Color(
                    red = (0.09f + glowPrimary.red * 0.14f).coerceIn(0f, 1f),
                    green = (0.08f + glowPrimary.green * 0.14f).coerceIn(0f, 1f),
                    blue = (0.11f + glowPrimary.blue * 0.14f).coerceIn(0f, 1f),
                    alpha = 1f,
                )
            }

            // Dimmed background scrim behind docked mini header + rising sheet
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF100E14).copy(alpha = (0.86f * qProg).coerceIn(0f, 0.86f)))
            )

            // Docked Top Mini-Player Title & Artist (tapping collapses Queue smoothly back to player)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(0, statusTopPx.roundToInt()) }
                    .height(68.dp)
                    .graphicsLayer { alpha = ((qProg - 0.22f) / 0.78f).coerceIn(0f, 1f) }
                    .clickable(enabled = qProg > 0.5f) {
                        HapticUtil.performTabSelect(context, view)
                        closeMorphQueue()
                    }
                    .padding(start = 76.dp, end = 156.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = item?.title.orEmpty().ifEmpty { stringResource(R.string.now_playing) },
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = item?.artist?.takeIf { it.isNotBlank() } ?: stringResource(R.string.unknown_artist),
                        color = Color(0xCCFFFFFF),
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Morphing Hero Artwork gliding from center -> top-left 48dp corner
            val activeArtUrl = displayedItem?.artworkUri?.takeIf { it.isNotBlank() } ?: displayedItem?.localUri
            Card(
                shape = RoundedCornerShape(curArtCorner),
                elevation = CardDefaults.cardElevation(defaultElevation = (8.dp * (1f - qProg) + 2.dp)),
                modifier = Modifier
                    .offset { IntOffset(curArtXpx.roundToInt(), curArtYpx.roundToInt()) }
                    .size(with(density) { curArtSizePx.toDp() })
                    .clickable(enabled = qProg > 0.5f) {
                        HapticUtil.performTabSelect(context, view)
                        closeMorphQueue()
                    }
                    .zIndex(3f),
            ) {
                if (activeArtUrl != null) {
                    PicassoImage(
                        url = activeArtUrl,
                        contentDescription = displayedItem?.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                        placeholderRes = R.drawable.ic_music_downloaded,
                        fallbackUri = displayedItem?.localUri,
                        fullQuality = true,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF23202C)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_music_downloaded),
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.5f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            // Morphing Transport Trio gliding smoothly from center controls -> top-right squarish controls
            Row(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (curTrioCenterXpx - endTrioWpx * 0.5f).roundToInt(),
                            (curTrioCenterYpx - with(density) { 22.dp.toPx() }).roundToInt(),
                        )
                    }
                    .width(134.dp)
                    .height(44.dp)
                    .graphicsLayer {
                        scaleX = curTrioScale
                        scaleY = curTrioScale
                    }
                    .zIndex(3f),
                horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(miniSkipCorner))
                        .background(controlButtonBg)
                        .border(1.dp, controlButtonBorder, RoundedCornerShape(miniSkipCorner))
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            swipeDirection = -1
                            PlaybackController.previous()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_skip_previous),
                        contentDescription = stringResource(R.string.previous),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(miniHeroCorner))
                        .background(accentContainerColor)
                        .clickable {
                            HapticUtil.performToggle(context, view)
                            val player = PlaybackController.player()
                            if (player == null || player.mediaItemCount == 0) PlaybackController.resume()
                            else PlaybackController.togglePlayPause()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(
                            if (state.playing) R.drawable.ic_lyrics_pause else R.drawable.ic_lyrics_play
                        ),
                        contentDescription = stringResource(if (state.playing) R.string.pause else R.string.play),
                        tint = heroContentColor,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(miniSkipCorner))
                        .background(controlButtonBg)
                        .border(1.dp, controlButtonBorder, RoundedCornerShape(miniSkipCorner))
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            swipeDirection = 1
                            PlaybackController.next()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_skip_next),
                        contentDescription = stringResource(R.string.next),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Rising M3E Segmented Queue Sheet Panel (drag handle down to reverse morph smoothly!)
            val queueListState = rememberLazyListState()
            LaunchedEffect(isQueueOpen) {
                if (isQueueOpen && state.currentIndex in state.queue.indices) {
                    runCatching {
                        queueListState.scrollToItem((state.currentIndex - 1).coerceAtLeast(0))
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                color = queueSheetTint,
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(with(density) { panelHeightPx.toDp() })
                    .offset {
                        val slideY = panelTopPx + (1f - qProg) * panelHeightPx
                        IntOffset(0, slideY.roundToInt())
                    }
                    .zIndex(2f),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .displayCutoutPadding(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Draggable handle + clean Queue header (NO YT Music mix/save/chips clutter!)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 620.dp)
                            .pointerInput(panelHeightPx) {
                                detectVerticalDragGestures(
                                    onDragEnd = {
                                        if (queueProgress.value < 0.78f) closeMorphQueue()
                                        else openMorphQueue()
                                    },
                                    onDragCancel = { openMorphQueue() },
                                    onVerticalDrag = { _, dragAmount ->
                                        val delta = -dragAmount / panelHeightPx
                                        coroutineScope.launch {
                                            queueProgress.snapTo((queueProgress.value + delta).coerceIn(0f, 1f))
                                        }
                                    },
                                )
                            }
                            .padding(top = 10.dp, bottom = 10.dp, start = 18.dp, end = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 38.dp, height = 4.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.32f)),
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${stringResource(R.string.queue)} (${state.queue.size})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                            Text(
                                text = stringResource(R.string.clear_queue),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFFF8A80),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        HapticUtil.performTabSelect(context, view)
                                        PlaybackController.clearQueue()
                                        closeMorphQueue()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }

                    // M3E Segmented Queue Cards with smooth local in-memory Drag-to-Reorder (= handles),
                    // shrinking focus neighbors, feather-light micro-haptics, and true-viewport vsync
                    // edge auto-scrolling (commits once to PlaybackController on finger release).
                    val syncedQueueEntries = remember(state.queue) {
                        val seenCounts = HashMap<String, Int>()
                        state.queue.map { qItem ->
                            val occ = (seenCounts[qItem.mediaId] ?: 0) + 1
                            seenCounts[qItem.mediaId] = occ
                            "${qItem.mediaId}#$occ" to qItem
                        }
                    }
                    var localDragEntries by remember {
                        mutableStateOf<List<Pair<String, com.deniscerri.ytdl.playback.model.PlaybackItem>>?>(null)
                    }
                    var dragStartIndex by remember { mutableIntStateOf(-1) }
                    var draggedIndex by remember { mutableIntStateOf(-1) }
                    var dragOffsetY by remember { mutableFloatStateOf(0f) }
                    var activeDragPointerY by remember { mutableFloatStateOf(-1f) }
                    var listViewportHeightPx by remember { mutableFloatStateOf(0f) }
                    val displayedEntries = localDragEntries ?: syncedQueueEntries
                    val latestDisplayedEntries by rememberUpdatedState(displayedEntries)
                    val latestSyncedEntries by rememberUpdatedState(syncedQueueEntries)
                    val defaultStridePx = with(density) { 68.dp.toPx() }
                    val rowGapPx = with(density) { 2.dp.toPx() }
                    val handleZoneWidthPx = with(density) { 64.dp.toPx() }

                    val effectiveCurrentIndex = remember(state.currentIndex, dragStartIndex, draggedIndex) {
                        val baseCur = state.currentIndex
                        val from = dragStartIndex
                        val to = draggedIndex
                        when {
                            from < 0 || to < 0 || from == to -> baseCur
                            baseCur == from -> to
                            from < baseCur && to >= baseCur -> baseCur - 1
                            from > baseCur && to <= baseCur -> baseCur + 1
                            else -> baseCur
                        }
                    }

                    fun swapLocalEntries(from: Int, to: Int) {
                        val curList = (localDragEntries ?: latestSyncedEntries).toMutableList()
                        if (from !in curList.indices || to !in curList.indices || from == to) return
                        val moved = curList.removeAt(from)
                        curList.add(to, moved)
                        localDragEntries = curList
                    }

                    fun performCrossedSwaps() {
                        val queueSize = latestDisplayedEntries.size
                        if (draggedIndex !in 0 until queueSize) return
                        val visible = queueListState.layoutInfo.visibleItemsInfo
                        val curInfo = visible.firstOrNull { it.index == draggedIndex }
                        val stride = ((curInfo?.size?.toFloat() ?: defaultStridePx) + rowGapPx).coerceAtLeast(1f)
                        while (dragOffsetY > stride * 0.50f && draggedIndex < queueSize - 1) {
                            val nextIdx = draggedIndex + 1
                            swapLocalEntries(draggedIndex, nextIdx)
                            draggedIndex = nextIdx
                            dragOffsetY -= stride
                            HapticUtil.performSubtleDragTick(context, view)
                        }
                        while (dragOffsetY < -stride * 0.50f && draggedIndex > 0) {
                            val prevIdx = draggedIndex - 1
                            swapLocalEntries(draggedIndex, prevIdx)
                            draggedIndex = prevIdx
                            dragOffsetY += stride
                            HapticUtil.performSubtleDragTick(context, view)
                        }
                        if (draggedIndex == 0 && dragOffsetY < 0f) dragOffsetY = 0f
                        if (draggedIndex == queueSize - 1 && dragOffsetY > 0f) dragOffsetY = 0f
                    }

                    // Vsync-paced smooth edge auto-scrolling when dragging near top or bottom of visible viewport
                    val isDraggingQueue = draggedIndex >= 0
                    LaunchedEffect(isDraggingQueue) {
                        if (!isDraggingQueue) return@LaunchedEffect
                        val edgeZonePx = with(density) { 108.dp.toPx() }
                        val minSpeedPxPerSec = with(density) { 150.dp.toPx() }
                        val maxSpeedPxPerSec = with(density) { 980.dp.toPx() }
                        var lastNs = 0L
                        while (draggedIndex >= 0) {
                            withFrameNanos { nowNs ->
                                val dt = if (lastNs == 0L) {
                                    1f / 60f
                                } else {
                                    ((nowNs - lastNs) / 1_000_000_000f).coerceIn(1f / 240f, 0.05f)
                                }
                                lastNs = nowNs
                                val y = activeDragPointerY
                                val h = listViewportHeightPx
                                var scrollBy = 0f
                                if (y >= 0f && h > 40f) {
                                    val effectiveEdge = edgeZonePx.coerceAtMost(h * 0.34f)
                                    if (y < effectiveEdge) {
                                        val t = ((effectiveEdge - y) / effectiveEdge).coerceIn(0f, 1f)
                                        val speed = minSpeedPxPerSec + (maxSpeedPxPerSec - minSpeedPxPerSec) * t * t
                                        scrollBy = -speed * dt
                                    } else if (y > h - effectiveEdge) {
                                        val t = ((y - (h - effectiveEdge)) / effectiveEdge).coerceIn(0f, 1f)
                                        val speed = minSpeedPxPerSec + (maxSpeedPxPerSec - minSpeedPxPerSec) * t * t
                                        scrollBy = speed * dt
                                    }
                                }
                                if (scrollBy != 0f) {
                                    val consumed = queueListState.dispatchRawDelta(scrollBy)
                                    if (consumed != 0f) {
                                        dragOffsetY += consumed
                                        performCrossedSwaps()
                                    }
                                }
                            }
                        }
                    }

                    LazyColumn(
                        state = queueListState,
                        modifier = Modifier
                            .widthIn(max = 620.dp)
                            .fillMaxWidth()
                            .weight(1f)
                            .onSizeChanged { sz -> listViewportHeightPx = sz.height.toFloat() }
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(
                                        requireUnconsumed = false,
                                        pass = PointerEventPass.Initial,
                                    )
                                    // Only capture drags starting inside the right-side (=) handle column
                                    if (down.position.x < size.width - handleZoneWidthPx) {
                                        return@awaitEachGesture
                                    }
                                    val hitItem = queueListState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                        down.position.y >= info.offset &&
                                            down.position.y <= info.offset + info.size
                                    } ?: return@awaitEachGesture
                                    val initialEntries = latestSyncedEntries
                                    if (hitItem.index !in initialEntries.indices) return@awaitEachGesture

                                    down.consume()
                                    localDragEntries = initialEntries
                                    dragStartIndex = hitItem.index
                                    draggedIndex = hitItem.index
                                    dragOffsetY = 0f
                                    activeDragPointerY = down.position.y
                                    HapticUtil.performSubtleDragPickup(context, view)

                                    try {
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            val change = event.changes.firstOrNull { it.id == down.id }
                                                ?: event.changes.firstOrNull()
                                                ?: break
                                            if (!change.pressed) {
                                                change.consume()
                                                break
                                            }
                                            val dy = change.position.y - change.previousPosition.y
                                            change.consume()
                                            activeDragPointerY = change.position.y
                                            if (dy != 0f) {
                                                dragOffsetY += dy
                                                performCrossedSwaps()
                                            }
                                        }
                                    } finally {
                                        val commitFrom = dragStartIndex
                                        val commitTo = draggedIndex
                                        localDragEntries = null
                                        dragStartIndex = -1
                                        draggedIndex = -1
                                        dragOffsetY = 0f
                                        activeDragPointerY = -1f
                                        if (commitFrom >= 0 && commitTo >= 0 && commitFrom != commitTo) {
                                            PlaybackController.moveInQueue(commitFrom, commitTo)
                                        }
                                    }
                                }
                            },
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        itemsIndexed(
                            items = displayedEntries,
                            key = { _, entry -> entry.first },
                        ) { index, (_, queueItem) ->
                            val isCurrent = index == effectiveCurrentIndex
                            val isDraggingThis = draggedIndex == index
                            val cardShape = segmentedItemShape(index, displayedEntries.size)
                            val cardBg = when {
                                isDraggingThis -> accentContainerColor.copy(alpha = 0.30f)
                                isCurrent -> accentContainerColor.copy(alpha = 0.18f)
                                else -> Color.White.copy(alpha = 0.065f)
                            }
                            val rowScale by animateFloatAsState(
                                targetValue = when {
                                    isDraggingThis -> 1.03f
                                    isDraggingQueue -> 0.955f
                                    else -> 1f
                                },
                                animationSpec = spring(dampingRatio = 0.78f, stiffness = 460f),
                                label = "queue_row_scale",
                            )
                            val rowAlpha by animateFloatAsState(
                                targetValue = if (isDraggingQueue && !isDraggingThis) 0.74f else 1f,
                                animationSpec = tween(140),
                                label = "queue_row_alpha",
                            )
                            Surface(
                                shape = cardShape,
                                color = cardBg,
                                shadowElevation = if (isDraggingThis) 10.dp else 0.dp,
                                border = if (isCurrent || isDraggingThis) {
                                    BorderStroke(
                                        width = if (isDraggingThis) 1.5.dp else 1.dp,
                                        color = accentContainerColor.copy(alpha = if (isDraggingThis) 0.85f else 0.50f),
                                    )
                                } else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (!isDraggingThis) {
                                            Modifier.animateItem(
                                                placementSpec = spring(dampingRatio = 0.82f, stiffness = 440f),
                                            )
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .zIndex(if (isDraggingThis) 10f else 0f)
                                    .graphicsLayer {
                                        translationY = if (isDraggingThis) dragOffsetY else 0f
                                        scaleX = rowScale
                                        scaleY = rowScale
                                        alpha = rowAlpha
                                    }
                                    .clip(cardShape)
                                    .clickable {
                                        HapticUtil.performTabSelect(context, view)
                                        PlaybackController.playAt(index)
                                    },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 10.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    // Thumbnail + animated playing bars overlay
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color(0xFF24202D)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        val rowArt = queueItem.artworkUri?.takeIf { it.isNotBlank() } ?: queueItem.localUri
                                        if (rowArt != null) {
                                            PicassoImage(
                                                url = rowArt,
                                                contentDescription = queueItem.title,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                                placeholderRes = R.drawable.ic_music_downloaded,
                                                fallbackUri = queueItem.localUri,
                                            )
                                        } else {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_music_downloaded),
                                                contentDescription = null,
                                                tint = Color.White.copy(alpha = 0.45f),
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                        if (isCurrent) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(Color.Black.copy(alpha = 0.45f)),
                                                contentAlignment = Alignment.BottomEnd,
                                            ) {
                                                Box(modifier = Modifier.padding(5.dp)) {
                                                    PlayingEqualizerBars(
                                                        color = accentContainerColor,
                                                        isAnimating = state.playing,
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    // Track title + artist · duration
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = queueItem.title,
                                            color = if (isCurrent) accentContainerColor else Color.White,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                                            fontSize = 14.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        val subLine = buildList {
                                            queueItem.artist?.takeIf { it.isNotBlank() }?.let { add(it) }
                                            queueItem.durationMs?.takeIf { it > 0L }?.let { add(it.toStringTimeStamp()) }
                                        }.joinToString(" · ").ifBlank { stringResource(R.string.unknown_artist) }
                                        Text(
                                            text = subLine,
                                            color = Color(0xB8FFFFFF),
                                            fontSize = 12.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    // Two-line drag-to-reorder (=) visual handle (captured by parent LazyColumn)
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_drag_handle),
                                            contentDescription = "Reorder track",
                                            tint = Color.White.copy(alpha = if (isDraggingThis) 1f else 0.62f),
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 7. Rich Audio Details Bottom Sheet (clean track/file metadata without duplicate EQ/Queue buttons)
        if (showAudioInfoSheet) {
            @Suppress("DEPRECATION")
            val infoSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val activeAudioLabel = remember(state.activeAudioTrackId, state.audioTracks, state.currentItem?.mediaId) {
                com.deniscerri.ytdl.ui.play.VideoPlayerOverlays.getActiveAudioTrackLabel(PlaybackController.player())
            }
            var trackDetails by remember(item?.mediaId) { mutableStateOf<AudioTrackDetails?>(null) }
            LaunchedEffect(item?.mediaId, state.activeAudioTrackId) {
                val curItem = item ?: return@LaunchedEffect
                val exoSnapshot = extractExoAudioFormatSnapshot(PlaybackController.player())
                trackDetails = withContext(Dispatchers.IO) {
                    loadAudioTrackDetails(context, curItem, exoSnapshot)
                }
            }
            ModalBottomSheet(
                onDismissRequest = { showAudioInfoSheet = false },
                sheetState = infoSheetState,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                AudioTrackInfoSheetContent(
                    item = item,
                    details = trackDetails,
                    activeAudioLabel = activeAudioLabel,
                    onSelectAudioTrack = {
                        HapticUtil.performTabSelect(context, view)
                        showAudioInfoSheet = false
                        com.deniscerri.ytdl.ui.play.VideoPlayerOverlays.showAudioTrackSheet(
                            context = context,
                            player = PlaybackController.player(),
                        )
                    },
                )
            }
        }

        // 7b. Built-in 10-band M3E Equalizer & DSP Sheet
        if (showEqualizerSheet) {
            @Suppress("DEPRECATION")
            val eqSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { showEqualizerSheet = false },
                sheetState = eqSheetState,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                com.deniscerri.ytdl.ui.compose.play.EqualizerSheetContent(
                    isVaultSession = false,
                    sheetBackgroundColor = MaterialTheme.colorScheme.surfaceContainerLow,
                )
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

    remember(context) {
        SeekbarStyleStore.init(context)
        true
    }
    val seekbarStyle by SeekbarStyleStore.audioStyle.collectAsStateWithLifecycle()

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
    val scrubVelocityState = remember { mutableFloatStateOf(0f) }
    val animTimeSec = remember { mutableFloatStateOf(0f) }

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

    val waveActive = scrubber.playing && animationsActive
    val playBlend by animateFloatAsState(
        targetValue = if (waveActive) 1f else 0f,
        animationSpec = tween(220),
        label = "audio_seekbar_play_blend",
    )
    val scrubBlend by animateFloatAsState(
        targetValue = if (isScrubbing) 1f else 0f,
        animationSpec = tween(140),
        label = "audio_seekbar_scrub_blend",
    )

    // 60 fps animation clock runs strictly while playing/scrubbing & screen active (0% idle CPU)
    LaunchedEffect(waveActive, isScrubbing) {
        if (!waveActive && !isScrubbing) {
            scrubVelocityState.floatValue = 0f
            return@LaunchedEffect
        }
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastNanos != 0L) {
                    val dt = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    animTimeSec.floatValue += dt
                    if (!isScrubbing) {
                        scrubVelocityState.floatValue *= 0.84f
                    }
                }
                lastNanos = frameNanos
            }
        }
    }

    val maxPadPx = remember(density) { with(density) { 10.dp.toPx() } }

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
                .height(38.dp)
                .padding(horizontal = 6.dp)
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
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val fraction = fractionAt(change.position.x)
                            scrubProgress = fraction
                            scrubVelocityState.floatValue = (dragAmount / 18f).coerceIn(-1f, 1f)
                            val step = (fraction * 25f).roundToInt()
                            if (step != lastStep) {
                                lastStep = step
                                HapticUtil.performStepTick(context, view)
                            }
                        },
                        onDragEnd = {
                            val targetMs = (scrubProgress * duration).toLong()
                            isScrubbing = false
                            scrubVelocityState.floatValue = 0f
                            PlaybackController.seekTo(targetMs)
                        },
                        onDragCancel = {
                            isScrubbing = false
                            scrubVelocityState.floatValue = 0f
                        }
                    )
                },
            contentAlignment = Alignment.CenterStart
        ) {
            ExpressiveSeekbarCanvas(
                config = seekbarStyle,
                progressProvider = { currentFraction() },
                timeSecProvider = { animTimeSec.floatValue },
                playBlendProvider = { playBlend },
                scrubBlendProvider = { scrubBlend },
                scrubVelocityProvider = { scrubVelocityState.floatValue },
                playedColor = accentColor,
                unplayedColor = Color(0xFF383445),
                bufferedColor = Color(0xFF4C465C),
                headColor = accentColor,
                barHeight = 4.dp,
                baseHeadRadius = 6.5.dp,
                horizontalInset = 10.dp,
                modifier = Modifier.fillMaxSize(),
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

private data class ExoAudioFormatSnapshot(
    val containerMimeType: String? = null,
    val sampleMimeType: String? = null,
    val codecs: String? = null,
    val bitrateBps: Int = -1,
    val sampleRateHz: Int = -1,
    val channelCount: Int = -1,
    val pcmEncoding: Int = C.ENCODING_INVALID,
    val language: String? = null,
    val durationMs: Long = 0L,
)

private data class AudioTrackDetails(
    val formatBadge: String? = null,
    val containerLabel: String? = null,
    val codecLabel: String? = null,
    val bitrateLabel: String? = null,
    val sampleRateLabel: String? = null,
    val channelsLabel: String? = null,
    val bitDepthLabel: String? = null,
    val durationMs: Long = 0L,
    val languageLabel: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val year: String? = null,
    val genre: String? = null,
    val trackNumber: String? = null,
    val artworkDimensions: String? = null,
    val lyricsStatus: String? = null,
    val sourceLabel: String = "",
    val fileName: String? = null,
    val fileSizeLabel: String? = null,
    val folderName: String? = null,
    val fullPath: String? = null,
    val modifiedDateLabel: String? = null,
    val isVault: Boolean = false,
)

@androidx.annotation.OptIn(UnstableApi::class)
private fun extractExoAudioFormatSnapshot(player: Player?): ExoAudioFormatSnapshot {
    if (player == null) return ExoAudioFormatSnapshot()
    val durationMs = runCatching { player.duration }.getOrDefault(0L).coerceAtLeast(0L)
    val groups = runCatching { player.currentTracks.groups }.getOrNull().orEmpty()
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_AUDIO || !group.isSelected) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSelected(i)) continue
            val fmt = group.getTrackFormat(i)
            val bitrate = when {
                fmt.bitrate > 0 -> fmt.bitrate
                fmt.averageBitrate > 0 -> fmt.averageBitrate
                fmt.peakBitrate > 0 -> fmt.peakBitrate
                else -> -1
            }
            return ExoAudioFormatSnapshot(
                containerMimeType = fmt.containerMimeType,
                sampleMimeType = fmt.sampleMimeType,
                codecs = fmt.codecs,
                bitrateBps = bitrate,
                sampleRateHz = fmt.sampleRate,
                channelCount = fmt.channelCount,
                pcmEncoding = fmt.pcmEncoding,
                language = fmt.language,
                durationMs = durationMs,
            )
        }
    }
    return ExoAudioFormatSnapshot(durationMs = durationMs)
}

private suspend fun loadAudioTrackDetails(
    context: Context,
    item: PlaybackItem,
    exo: ExoAudioFormatSnapshot,
): AudioTrackDetails {
    val appCtx = context.applicationContext
    val baseDurationMs = when {
        exo.durationMs > 0L -> exo.durationMs
        (item.durationMs ?: 0L) > 0L -> item.durationMs!!
        else -> 0L
    }

    // Vault safety: never inspect filesystem paths, file names, or DB caches for Private Vault items
    if (item.isVault) {
        val codecInfo = formatAudioCodecLabel(exo.sampleMimeType, exo.codecs)
        val badge = resolveAudioBadge(null, exo.containerMimeType, exo.sampleMimeType, exo.codecs)
        return AudioTrackDetails(
            formatBadge = badge,
            containerLabel = formatContainerLabel(null, exo.containerMimeType, exo.sampleMimeType),
            codecLabel = codecInfo,
            bitrateLabel = if (exo.bitrateBps > 0) "${(exo.bitrateBps / 1000.0).roundToInt()} kbps" else null,
            sampleRateLabel = formatSampleRate(exo.sampleRateHz),
            channelsLabel = formatChannelLayout(exo.channelCount),
            bitDepthLabel = formatPcmBitDepth(exo.pcmEncoding),
            durationMs = baseDurationMs,
            languageLabel = formatLanguageCode(exo.language),
            album = item.album?.takeIf { it.isNotBlank() },
            sourceLabel = "Private Vault (Encrypted)",
            isVault = true,
        )
    }

    val resolvedPath = MediaSearchIndexer.resolveFilePath(appCtx, item.localUri, item.extras)
    val localFile = resolvedPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.isFile }

    var fileName: String? = localFile?.name
    var fileSizeBytes: Long = localFile?.length() ?: -1L
    var folderName: String? = localFile?.parentFile?.name?.takeIf { it.isNotBlank() } ?: item.folderName
    var fullPath: String? = localFile?.absolutePath ?: resolvedPath.takeIf { it.isNotBlank() }
    var modifiedMs: Long = localFile?.lastModified()?.takeIf { it > 0L } ?: 0L
    var ext: String? = localFile?.extension?.takeIf { it.isNotBlank() }

    if ((fileSizeBytes <= 0L || fileName.isNullOrBlank()) && item.localUri?.startsWith("content://") == true) {
        runCatching {
            val uri = Uri.parse(item.localUri)
            appCtx.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && fileName.isNullOrBlank()) {
                        fileName = c.getString(nameIdx)?.takeIf { it.isNotBlank() }
                    }
                    if (sizeIdx >= 0 && fileSizeBytes <= 0L && !c.isNull(sizeIdx)) {
                        fileSizeBytes = c.getLong(sizeIdx)
                    }
                }
            }
        }
        if (ext.isNullOrBlank() && !fileName.isNullOrBlank() && fileName.contains('.')) {
            ext = fileName.substringAfterLast('.').takeIf { it.isNotBlank() }
        }
    }

    // Enrich tags, bitrate, sample rate, bit depth & artwork dimensions via MediaMetadataRetriever
    var mmrMime: String? = null
    var mmrBitrateBps = -1
    var mmrSampleRateHz = -1
    var mmrBitsPerSample = -1
    var mmrAlbum: String? = null
    var mmrAlbumArtist: String? = null
    var mmrYear: String? = null
    var mmrGenre: String? = null
    var mmrTrackNum: String? = null
    var mmrDurationMs = 0L
    var embeddedArtBytes: ByteArray? = null

    if (localFile != null || item.localUri?.startsWith("content://") == true || item.localUri?.startsWith("file://") == true) {
        val mmr = MediaMetadataRetriever()
        try {
            if (localFile != null) {
                mmr.setDataSource(localFile.absolutePath)
            } else {
                mmr.setDataSource(appCtx, Uri.parse(item.localUri))
            }
            mmrMime = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            mmrBitrateBps = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: -1
            mmrDurationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            mmrAlbum = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() }
            mmrAlbumArtist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.takeIf { it.isNotBlank() }
            mmrYear = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)?.takeIf { it.isNotBlank() }
                ?: mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.take(4)?.takeIf { it.all(Char::isDigit) }
            mmrGenre = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)?.takeIf { it.isNotBlank() }
            mmrTrackNum = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.takeIf { it.isNotBlank() }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                mmrSampleRateHz = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() ?: -1
                mmrBitsPerSample = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull() ?: -1
            } else if (exo.sampleRateHz <= 0) {
                // Hidden key 38 (METADATA_KEY_SAMPLERATE) exists on API 23-30; safe inside runCatching
                mmrSampleRateHz = runCatching { mmr.extractMetadata(38)?.toIntOrNull() ?: -1 }.getOrDefault(-1)
            }
            embeddedArtBytes = runCatching { mmr.embeddedPicture }.getOrNull()
        } catch (_: Throwable) {
        } finally {
            runCatching { mmr.release() }
        }
    }

    // Fallback to pure-Kotlin FLAC/Ogg/Opus artwork header probe when MediaMetadataRetriever misses artwork
    if (embeddedArtBytes == null && !item.localUri.isNullOrBlank()) {
        embeddedArtBytes = runCatching { LyricsTagReader.readEmbeddedArtwork(appCtx, item.localUri) }.getOrNull()
    }

    val artworkDimensions = embeddedArtBytes?.let { bytes ->
        runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) {
                "${opts.outWidth} × ${opts.outHeight} px"
            } else null
        }.getOrNull()
    }

    val finalDurationMs = if (baseDurationMs > 0L) baseDurationMs else mmrDurationMs
    val exactBitrateBps = when {
        exo.bitrateBps > 0 -> exo.bitrateBps
        mmrBitrateBps > 0 -> mmrBitrateBps
        else -> -1
    }
    val bitrateLabel = when {
        exactBitrateBps > 0 -> "${(exactBitrateBps / 1000.0).roundToInt()} kbps"
        fileSizeBytes > 0L && finalDurationMs > 1_000L -> {
            val approxKbps = ((fileSizeBytes * 8_000L) / finalDurationMs / 1000.0).roundToInt()
            if (approxKbps > 0) "~$approxKbps kbps" else null
        }
        else -> null
    }
    val sampleRateHz = if (exo.sampleRateHz > 0) exo.sampleRateHz else mmrSampleRateHz
    val bitDepthLabel = when {
        mmrBitsPerSample > 0 -> "$mmrBitsPerSample-bit"
        else -> formatPcmBitDepth(exo.pcmEncoding)
    }

    // Lyrics status from Room cache or embedded tags
    val lyricsStatus = runCatching {
        val cached = DBManager.getInstance(appCtx).lyricsCacheDao.getByMediaId(item.mediaId)
        if (cached != null && cached.rawLyrics.isNotBlank()) {
            val parsed = LyricsParserRegistry.parse(
                raw = cached.rawLyrics,
                formatHint = runCatching { LyricsFormat.valueOf(cached.format) }.getOrNull(),
            )
            val syncText = when {
                parsed.hasWordTimings -> "Word-synced"
                parsed.isSynced || cached.isSynced -> "Line-synced"
                else -> "Plain text"
            }
            val prov = cached.providerId?.let { pid ->
                LyricsProviderRegistry.getProvider(pid)?.displayName ?: pid
            } ?: when (cached.source.uppercase(Locale.ROOT)) {
                "EMBEDDED" -> "Embedded"
                "SIDECAR" -> "Sidecar (.lrc)"
                "LRCLIB" -> "LRCLIB"
                "USER" -> "Imported"
                "ONLINE" -> "Online"
                else -> cached.source
            }
            "$syncText · $prov"
        } else if (!item.localUri.isNullOrBlank()) {
            val emb = LyricsTagReader.read(appCtx, item.localUri)
            if (emb != null) {
                val parsed = LyricsParserRegistry.parse(raw = emb.raw, formatHint = emb.format)
                val syncText = when {
                    parsed.hasWordTimings -> "Word-synced"
                    parsed.isSynced -> "Line-synced"
                    else -> "Plain text"
                }
                "$syncText · Embedded"
            } else {
                "Not cached"
            }
        } else {
            "Not cached"
        }
    }.getOrNull()

    val sourceLabel = when (item.source) {
        PlaybackSource.DOWNLOAD -> "YTDLnis Download"
        PlaybackSource.LOCAL -> "Device Storage"
        PlaybackSource.YOUTUBE -> "Online Stream"
    }

    val modifiedLabel = if (modifiedMs > 0L) {
        runCatching {
            SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(modifiedMs))
        }.getOrNull()
    } else null

    val badge = resolveAudioBadge(ext, exo.containerMimeType ?: mmrMime, exo.sampleMimeType, exo.codecs)

    return AudioTrackDetails(
        formatBadge = badge,
        containerLabel = formatContainerLabel(ext, exo.containerMimeType ?: mmrMime, exo.sampleMimeType),
        codecLabel = formatAudioCodecLabel(exo.sampleMimeType ?: mmrMime, exo.codecs),
        bitrateLabel = bitrateLabel,
        sampleRateLabel = formatSampleRate(sampleRateHz),
        channelsLabel = formatChannelLayout(exo.channelCount),
        bitDepthLabel = bitDepthLabel,
        durationMs = finalDurationMs,
        languageLabel = formatLanguageCode(exo.language),
        album = item.album?.takeIf { it.isNotBlank() } ?: mmrAlbum,
        albumArtist = mmrAlbumArtist?.takeIf { !it.equals(item.artist, ignoreCase = true) },
        year = mmrYear,
        genre = mmrGenre,
        trackNumber = mmrTrackNum,
        artworkDimensions = artworkDimensions,
        lyricsStatus = lyricsStatus,
        sourceLabel = sourceLabel,
        fileName = fileName,
        fileSizeLabel = formatPreciseFileSize(fileSizeBytes),
        folderName = folderName,
        fullPath = fullPath,
        modifiedDateLabel = modifiedLabel,
        isVault = false,
    )
}

private fun resolveAudioBadge(
    ext: String?,
    containerMime: String?,
    sampleMime: String?,
    codecs: String?,
): String? {
    ext?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length in 2..5 }?.let { return it }
    val s = (sampleMime ?: containerMime ?: codecs).orEmpty().lowercase(Locale.ROOT)
    return when {
        s.contains("flac") -> "FLAC"
        s.contains("opus") -> "OPUS"
        s.contains("alac") -> "ALAC"
        s.contains("mpeg") || s.contains("mp3") -> "MP3"
        s.contains("mp4a") || s.contains("aac") -> "AAC"
        s.contains("vorbis") -> "OGG"
        s.contains("wav") || s.contains("raw") -> "WAV"
        s.contains("webm") -> "WEBM"
        s.contains("ac3") || s.contains("eac3") -> "AC3"
        else -> null
    }
}

private fun formatContainerLabel(ext: String?, containerMime: String?, sampleMime: String?): String? {
    val e = ext?.trim()?.lowercase(Locale.ROOT)
    val c = (containerMime ?: sampleMime).orEmpty().lowercase(Locale.ROOT)
    return when {
        e == "m4a" || c.contains("mp4") -> "MP4 / M4A"
        e == "opus" || (e == "ogg" && sampleMime?.contains("opus", true) == true) -> "Ogg / Opus"
        e == "ogg" || c.contains("ogg") -> "Ogg"
        e == "flac" || c.contains("flac") -> "FLAC"
        e == "mp3" || c == "audio/mpeg" -> "MP3"
        e == "webm" || c.contains("webm") -> "WebM"
        e == "mkv" || e == "mka" || c.contains("matroska") -> "Matroska (MKA)"
        e == "wav" || c.contains("wav") -> "WAV (RIFF)"
        e == "aac" -> "ADTS (AAC)"
        !e.isNullOrBlank() -> e.uppercase(Locale.ROOT)
        !containerMime.isNullOrBlank() -> containerMime
        else -> null
    }
}

private fun formatAudioCodecLabel(sampleMime: String?, codecs: String?): String? {
    val mime = sampleMime.orEmpty().lowercase(Locale.ROOT)
    val c = codecs.orEmpty().lowercase(Locale.ROOT)
    return when {
        mime.contains("opus") || c.contains("opus") -> "Opus"
        mime.contains("flac") || c.contains("flac") -> "FLAC (Lossless)"
        mime.contains("alac") || c.contains("alac") -> "ALAC (Lossless)"
        mime == "audio/mpeg" || mime.contains("mp3") -> "MP3 (MPEG Layer III)"
        mime.contains("mp4a") || mime.contains("aac") || c.startsWith("mp4a") -> when {
            c.contains("mp4a.40.29") -> "HE-AAC v2"
            c.contains("mp4a.40.5") -> "HE-AAC"
            c.contains("mp4a.40.2") -> "AAC-LC"
            else -> "AAC"
        }
        mime.contains("vorbis") || c.contains("vorbis") -> "Vorbis"
        mime.contains("eac3") -> "Dolby Digital Plus (E-AC-3)"
        mime.contains("ac3") -> "Dolby Digital (AC-3)"
        mime.contains("raw") || mime.contains("pcm") -> "PCM (Uncompressed)"
        !codecs.isNullOrBlank() -> codecs
        !sampleMime.isNullOrBlank() -> sampleMime
        else -> null
    }
}

private fun formatSampleRate(hz: Int): String? {
    if (hz <= 0) return null
    val khz = hz / 1000.0
    return if (hz % 1000 == 0) {
        "${hz / 1000} kHz"
    } else {
        String.format(Locale.US, "%.1f kHz", khz)
    }
}

private fun formatChannelLayout(channels: Int): String? = when (channels) {
    1 -> "Mono (1.0)"
    2 -> "Stereo (2.0)"
    6 -> "5.1 Surround"
    8 -> "7.1 Surround"
    else -> if (channels > 0) "$channels channels" else null
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun formatPcmBitDepth(encoding: Int): String? = when (encoding) {
    C.ENCODING_PCM_8BIT -> "8-bit"
    C.ENCODING_PCM_16BIT -> "16-bit"
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> "24-bit"
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> "32-bit"
    C.ENCODING_PCM_FLOAT -> "32-bit float"
    else -> null
}

private fun formatLanguageCode(lang: String?): String? {
    val clean = lang?.trim()?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) } ?: return null
    return runCatching {
        Locale.forLanguageTag(clean).getDisplayName(Locale.getDefault()).replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
        }
    }.getOrDefault(clean)
}

private fun formatPreciseFileSize(bytes: Long): String? {
    if (bytes <= 0L) return null
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.2f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
        else -> "$bytes B"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioTrackInfoSheetContent(
    item: PlaybackItem?,
    details: AudioTrackDetails?,
    activeAudioLabel: String,
    onSelectAudioTrack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp)
            .padding(top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Header: Artwork Thumbnail + Track Title + Artist + Source Badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(cs.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                val artUrl = item?.artworkUri?.takeIf { it.isNotBlank() } ?: item?.localUri
                if (artUrl != null && item?.isVault != true) {
                    PicassoImage(
                        url = artUrl,
                        contentDescription = item?.title,
                        contentScale = ContentScale.Crop,
                        placeholderRes = R.drawable.ic_music_downloaded,
                        fallbackUri = item?.localUri,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        painter = painterResource(
                            if (item?.isVault == true) R.drawable.ic_lock else R.drawable.ic_music_downloaded
                        ),
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item?.title.orEmpty().ifEmpty { stringResource(R.string.now_playing) },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = item?.artist?.takeIf { it.isNotBlank() } ?: stringResource(R.string.unknown_artist),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Spec Highlight Pill Chips (Format, Bitrate, Sample Rate, Channels, Bit Depth, Size)
        val badges = remember(details) {
            if (details == null) emptyList()
            else listOfNotNull(
                details.formatBadge,
                details.bitrateLabel,
                details.sampleRateLabel,
                details.bitDepthLabel,
                details.channelsLabel?.substringBefore(" ("),
                details.fileSizeLabel,
            )
        }
        if (badges.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                badges.forEachIndexed { idx, label ->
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

        // Section 1: Audio Stream Specs
        val streamRows = remember(details, item) {
            buildList {
                details?.containerLabel?.let { add("Format" to it) }
                details?.codecLabel?.let { add("Codec" to it) }
                details?.bitrateLabel?.let { add("Bitrate" to it) }
                details?.sampleRateLabel?.let { add("Sample rate" to it) }
                details?.channelsLabel?.let { add("Channels" to it) }
                details?.bitDepthLabel?.let { add("Bit depth" to it) }
                val dur = details?.durationMs?.takeIf { it > 0L } ?: (item?.durationMs ?: 0L)
                if (dur > 0L) add("Duration" to dur.toStringTimeStamp())
                details?.languageLabel?.let { add("Language" to it) }
            }
        }
        if (streamRows.isNotEmpty()) {
            AudioInfoSectionCard(
                title = "Audio Stream",
                iconRes = R.drawable.baseline_audio_file_24,
                rows = streamRows,
            )
        }

        // Section 2: Track & Lyrics Metadata
        val metaRows = remember(details, item) {
            buildList {
                (details?.album ?: item?.album?.takeIf { it.isNotBlank() })?.let { add("Album" to it) }
                details?.albumArtist?.let { add("Album artist" to it) }
                details?.year?.let { add("Year" to it) }
                details?.genre?.let { add("Genre" to it) }
                details?.trackNumber?.let { add("Track" to it) }
                details?.artworkDimensions?.let { add("Artwork" to it) }
                details?.lyricsStatus?.let { add("Lyrics" to it) }
            }
        }
        if (metaRows.isNotEmpty()) {
            AudioInfoSectionCard(
                title = "Track Metadata",
                iconRes = R.drawable.ic_info,
                rows = metaRows,
            )
        }

        // Section 3: File & Storage (Vault-safe redaction)
        if (details != null) {
            if (details.isVault) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_lock),
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Column {
                            Text(
                                text = "Storage",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = details.sourceLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            } else {
                val fileRows = remember(details) {
                    buildList {
                        if (details.sourceLabel.isNotBlank()) add("Source" to details.sourceLabel)
                        details.fileSizeLabel?.let { add("File size" to it) }
                        details.fileName?.let { add("File name" to it) }
                        details.folderName?.let { add("Folder" to it) }
                        details.modifiedDateLabel?.let { add("Modified" to it) }
                    }
                }
                AudioInfoSectionCard(
                    title = "File & Storage",
                    iconRes = R.drawable.baseline_folder_24,
                    rows = fileRows,
                    footerContent = details.fullPath?.let { path ->
                        {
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
                                            cm?.setPrimaryClip(ClipData.newPlainText("Audio file path", path))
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
                    }
                )
            }
        }

        // Multi-language / container audio track selector row
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = cs.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .clickable(onClick = onSelectAudioTrack)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 13.dp),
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
                        tint = cs.primary,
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
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AudioInfoSectionCard(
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

            if (rows.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                rows.forEachIndexed { idx, (label, value) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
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
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                            textAlign = TextAlign.End,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (idx < rows.lastIndex) {
                        HorizontalDivider(
                            color = cs.outlineVariant.copy(alpha = 0.22f),
                            modifier = Modifier.padding(vertical = 1.dp),
                        )
                    }
                }
            }

            footerContent?.invoke()
        }
    }
}
