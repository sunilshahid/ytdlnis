package com.deniscerri.ytdl.ui.compose.play.video

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.ui.compose.host.PlayerViewHost
import com.deniscerri.ytdl.util.HapticUtil

/**
 * Screen composable for fullscreen video playback.
 *
 * Hosts [PlayerViewHost] (which embeds media3 PlayerView with exo_player_control_view.xml)
 * and renders Material 3 overlays for poster, loading, volume/brightness HUD, speed boost,
 * gesture seek hints, locked mode, and playback errors.
 */
@Composable
fun VideoPlayerScreen(
    state: VideoPlayerUiState,
    player: Player? = null,
    surfaceEpoch: Int = 0,
    modifier: Modifier = Modifier,
    onPlayerReady: (PlayerView) -> Unit = {},
    onPlayerRelease: (PlayerView) -> Unit = {},
    onRetryClick: () -> Unit = {},
    onUnlockClick: () -> Unit = {},
    onSkipSponsorClick: () -> Unit = {},
    onUndoSponsorSkipClick: () -> Unit = {},
    onZoomOut: () -> Unit = {},
    onZoomIn: () -> Unit = {},
    onCenterZoom: () -> Unit = {},
    onResetZoom: () -> Unit = {},
    onResumeSavedClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // Player surface + media3 controller (owns scrubber, chapter ticks, haptics).
        // Keying by surfaceEpoch lets VideoPlayerActivity allocate a fresh TextureView /
        // SurfaceTexture when switching away from CPU-locked Libdav1dVideoRenderer to MediaCodec.
        key(surfaceEpoch) {
            PlayerViewHost(
                player = player,
                modifier = Modifier.fillMaxSize(),
                managePlayerBinding = false,
                onReady = onPlayerReady,
                onRelease = onPlayerRelease,
            )
        }

        // Poster overlay (sits above surface until first decoded frame)
        if (state.showPoster && !state.artworkUri.isNullOrBlank()) {
            PicassoImage(
                url = state.artworkUri,
                contentDescription = stringResource(R.string.now_playing),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0.38f),
            )
        }

        // Loading indicator overlay
        if (state.isLoading) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .wrapContentSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(
                    color = Color.White,
                    trackColor = Color(0x33FFFFFF),
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(44.dp),
                )
                if (state.showLoadingText) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = stringResource(R.string.preparing_video),
                        color = Color.White,
                        fontSize = 15.sp,
                    )
                }
            }
        }

        // Volume, Brightness, ±10s Skip, Swipe Seek & Compact Status HUD at top-center
        VideoHudFeedbackPill(
            visible = state.levelVisible,
            iconRes = state.levelIconRes,
            text = state.levelText,
            progress = state.levelProgress,
            maxProgress = state.levelMaxProgress,
            controlsVisible = state.controlsVisible,
        )

        // Tap-and-hold speed boost pill (compact tick strip collapsing to small "2x" pill)
        VideoSpeedBoostPill(
            visible = state.speedBoostVisible,
            showTicks = state.showBoostTicks,
            currentIndex = state.currentBoostIndex,
            speedLabel = state.speedBoostLabel,
            controlsVisible = state.controlsVisible,
        )

        // Floating unlock button when screen is locked
        if (state.isLocked) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 20.dp, top = 20.dp)
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Color(0x66161422))
                    .border(1.dp, Color(0x40FFFFFF), CircleShape)
                    .clickable {
                        HapticUtil.performTabSelect(context, view)
                        onUnlockClick()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_lock),
                    contentDescription = stringResource(R.string.unlock_controls),
                    modifier = Modifier.size(24.dp),
                    tint = Color.White,
                )
            }
        }

        // Gesture seek preview overlay
        if (state.seekPreviewText != null) {
            val seekPreviewTopPadding by animateDpAsState(
                targetValue = if (state.controlsVisible) 68.dp else 20.dp,
                animationSpec = tween(durationMillis = 160),
                label = "seek_preview_top_padding",
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = seekPreviewTopPadding)
                    .clip(CircleShape)
                    .background(Color(0xA6000000))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text(
                    text = state.seekPreviewText,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // Auto-hiding top zoom pill (pinch-only trigger, +/- , center, reset)
        VideoZoomControlOverlay(
            zoomScale = state.zoomScale,
            zoomPillVisible = state.zoomPillVisible,
            controlsVisible = state.controlsVisible,
            isLocked = state.isLocked,
            accentColor = Color(0xFF64B5F6),
            onZoomOut = onZoomOut,
            onZoomIn = onZoomIn,
            onCenterZoom = onCenterZoom,
            onResetZoom = onResetZoom,
        )

        // "Paused at MM:SS · Resume" banner (sits low near bottom edge, lifts smoothly when controls show)
        VideoResumeBanner(
            savedTimeText = state.resumeBannerText,
            isLocked = state.isLocked,
            accentColor = Color(0xFF64B5F6),
            controlsVisible = state.controlsVisible,
            onResumeClick = onResumeSavedClick,
        )

        // Compact SponsorBlock Skip / Jump-to-Highlight pill on the right edge:
        // - Sits steadily above bottom bar/subtitles and adapts clearance on compact landscape screens.
        // - Highlight auto-fades out completely after 10 s when configured to AUTO_FADE_10S.
        val isCompactLandscape = LocalConfiguration.current.screenHeightDp < 500
        val showSponsorPill = state.skipSponsorLabel != null && !state.isLocked
        val sponsorPillBottomPadding by animateDpAsState(
            targetValue = if (isCompactLandscape) {
                if (state.controlsVisible && state.chapterBarVisible) 132.dp else 92.dp
            } else {
                if (state.controlsVisible && state.chapterBarVisible) 156.dp else 118.dp
            },
            animationSpec = tween(durationMillis = 180),
            label = "sponsor_pill_bottom_padding",
        )
        AnimatedVisibility(
            visible = showSponsorPill,
            enter = fadeIn() + slideInHorizontally { it / 2 },
            exit = fadeOut() + slideOutHorizontally { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .displayCutoutPadding()
                .padding(end = 14.dp, bottom = sponsorPillBottomPadding),
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xCC121218))
                    .border(
                        1.dp,
                        state.skipSponsorColorArgb?.let { Color(it).copy(alpha = 0.62f) } ?: Color(0x40FFFFFF),
                        CircleShape
                    )
                    .clickable {
                        HapticUtil.performTabSelect(context, view)
                        onSkipSponsorClick()
                    }
                    .padding(start = 11.dp, end = 9.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.skipSponsorColorArgb?.let { dotArgb ->
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color(dotArgb))
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = state.skipSponsorLabel.orEmpty(),
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Spacer(Modifier.width(5.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_skip_next),
                    contentDescription = state.skipSponsorLabel,
                    tint = Color.White,
                    modifier = Modifier.size(15.dp),
                )
            }
        }

        // 3-second floating bottom "Skipped <Category>  [Undo]" toast pill after auto-skip.
        // Lifts smoothly above the Play/Pause + seekbar cluster when controls are visible.
        val undoPillBottomPadding by animateDpAsState(
            targetValue = when {
                !state.controlsVisible -> 28.dp
                isCompactLandscape -> if (state.chapterBarVisible) 136.dp else 112.dp
                else -> if (state.chapterBarVisible) 160.dp else 132.dp
            },
            animationSpec = tween(durationMillis = 180),
            label = "sponsor_undo_bottom_padding",
        )
        AnimatedVisibility(
            visible = state.sponsorUndoMessage != null && !state.isLocked,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = undoPillBottomPadding),
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xE016161C))
                    .border(1.dp, Color(0x38FFFFFF), CircleShape)
                    .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.sponsorUndoMessage.orEmpty(),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Undo",
                    color = Color(0xFF64B5F6),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            onUndoSponsorSkipClick()
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        // Playback Error Card
        if (state.errorMessage != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp),
                shape = RoundedCornerShape(20.dp),
                color = Color(0xF0202020),
                shadowElevation = 8.dp,
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.baseline_error_24),
                        contentDescription = stringResource(R.string.playback_error),
                        modifier = Modifier.size(38.dp),
                        tint = Color(0xFFFFB4AB),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.playback_error),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = state.errorMessage,
                        color = Color(0xB3FFFFFF),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = onRetryClick,
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        modifier = Modifier.defaultMinSize(minWidth = 132.dp),
                    ) {
                        Text(stringResource(R.string.retry))
                    }
                }
            }
        }
    }
}
