package com.deniscerri.ytdl.ui.compose.vault

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.host.PlayerViewHost
import com.deniscerri.ytdl.ui.compose.play.video.VideoHudFeedbackPill
import com.deniscerri.ytdl.ui.compose.play.video.VideoResumeBanner
import com.deniscerri.ytdl.ui.compose.play.video.VideoSpeedBoostPill
import com.deniscerri.ytdl.ui.compose.play.video.VideoZoomControlOverlay

data class VaultPlayerUiState(
    val isLoading: Boolean = true,
    val isBlackout: Boolean = false,
    val isLocked: Boolean = false,
    val levelVisible: Boolean = false,
    val levelIconRes: Int? = R.drawable.ic_volume_high,
    val levelProgress: Int? = 15,
    val levelMaxProgress: Int = 15,
    val levelText: String = "15",
    val speedBoostVisible: Boolean = false,
    val showBoostTicks: Boolean = true,
    val currentBoostIndex: Int = 4, // 2.0x
    val speedBoostLabel: String = "2x",
    val boostSpeeds: List<Float> = listOf(0.25f, 0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 4.0f),
    val controlsVisible: Boolean = false,
    val zoomScale: Float = 1.0f,
    val zoomPillVisible: Boolean = false,
    val resumeBannerText: String? = null,
    val endCountdownHeadline: String? = null,
    val endCountdownSubtitle: String? = null,
    val endCountdownPrimaryLabel: String? = null,
    val endCountdownCancelLabel: String? = null,
)

/**
 * Compose screen for Vault Video Player (eleXML §5 D4).
 * Replaces activity_vault_player.xml while preserving 1:1 overlays and blackout veil.
 */
@Composable
fun VaultPlayerScreen(
    state: VaultPlayerUiState,
    player: Player? = null,
    surfaceEpoch: Int = 0,
    modifier: Modifier = Modifier,
    onPlayerReady: (PlayerView) -> Unit = {},
    onPlayerRelease: (PlayerView) -> Unit = {},
    onUnlockClick: () -> Unit = {},
    onZoomOut: () -> Unit = {},
    onZoomIn: () -> Unit = {},
    onCenterZoom: () -> Unit = {},
    onResetZoom: () -> Unit = {},
    onResumeSavedClick: () -> Unit = {},
    onEndCountdownConfirm: () -> Unit = {},
    onEndCountdownCancel: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val accent = cs.primary

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Player Surface — keyed by surfaceEpoch so AV1 (dav1d CPU) -> MediaCodec switches
        // allocate a clean TextureView / SurfaceTexture without ANativeWindow producer conflicts.
        key(surfaceEpoch) {
            PlayerViewHost(
                player = player,
                modifier = Modifier.fillMaxSize(),
                layoutRes = R.layout.player_view_host_vault,
                managePlayerBinding = false,
                onReady = onPlayerReady,
                onRelease = onPlayerRelease,
            )
        }

        // Preparing encrypted video loading card (never blank!)
        if (state.isLoading) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = cs.surfaceContainerHigh.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.30f)),
                modifier = Modifier
                    .align(Alignment.Center)
                    .wrapContentSize(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(
                        color = accent,
                        trackColor = accent.copy(alpha = 0.22f),
                        strokeWidth = 3.5.dp,
                        modifier = Modifier.size(42.dp),
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = stringResource(R.string.preparing_video),
                        color = cs.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                    )
                }
            }
        }

        // Level Indicator Bar (Volume, Brightness, ±10s Skip, Swipe Seek, Status Feedback)
        VideoHudFeedbackPill(
            visible = state.levelVisible,
            iconRes = state.levelIconRes,
            text = state.levelText,
            progress = state.levelProgress,
            maxProgress = state.levelMaxProgress,
            controlsVisible = state.controlsVisible,
        )

        // Tap-and-Hold Speed Boost Bar (compact tick strip collapsing to small "2x" pill)
        VideoSpeedBoostPill(
            visible = state.speedBoostVisible,
            showTicks = state.showBoostTicks,
            currentIndex = state.currentBoostIndex,
            speedLabel = state.speedBoostLabel,
            speeds = state.boostSpeeds,
            controlsVisible = state.controlsVisible,
        )

        // Floating Unlock Button (frosted glass circle with palette border)
        if (state.isLocked) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 20.dp, top = 20.dp)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color(0xCC16161C))
                    .border(1.dp, accent.copy(alpha = 0.45f), CircleShape)
                    .clickable { onUnlockClick() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_lock),
                    contentDescription = stringResource(R.string.unlock_controls),
                    modifier = Modifier.size(22.dp),
                    tint = Color.White,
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

        // 3-second End Countdown pill (Exit to open Vault / Up next / Replay)
        val isCompactLandscape = LocalConfiguration.current.screenHeightDp < 500
        val endBannerBottomPadding by animateDpAsState(
            targetValue = if (isCompactLandscape) {
                if (state.controlsVisible) 88.dp else 24.dp
            } else {
                if (state.controlsVisible) 118.dp else 36.dp
            },
            animationSpec = tween(durationMillis = 180),
            label = "vault_end_countdown_bottom",
        )
        AnimatedVisibility(
            visible = state.endCountdownHeadline != null && !state.isLocked && !state.isBlackout,
            enter = fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 2 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(150)) { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 0.dp)
                .padding(bottom = endBannerBottomPadding),
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xE616161E),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
                modifier = Modifier.widthIn(max = 380.dp),
            ) {
                Row(
                    modifier = Modifier.padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = state.endCountdownHeadline.orEmpty(),
                            color = Color.White,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        state.endCountdownSubtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                            Text(
                                text = sub,
                                color = Color(0xCCFFFFFF),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = state.endCountdownCancelLabel ?: "Stay",
                            color = Color(0xCCFFFFFF),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { onEndCountdownCancel() }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                        Surface(
                            shape = CircleShape,
                            color = accent,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { onEndCountdownConfirm() },
                        ) {
                            Text(
                                text = state.endCountdownPrimaryLabel ?: "Now",
                                color = cs.onPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }
        }

        // Top-most pure black blackout veil for instant panic blanking
        if (state.isBlackout) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {}
            )
        }
    }
}
