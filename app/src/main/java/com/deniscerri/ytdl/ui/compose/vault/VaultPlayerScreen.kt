package com.deniscerri.ytdl.ui.compose.vault

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.host.PlayerViewHost
import com.deniscerri.ytdl.ui.compose.play.video.VideoResumeBanner
import com.deniscerri.ytdl.ui.compose.play.video.VideoZoomControlOverlay

data class VaultPlayerUiState(
    val isLoading: Boolean = true,
    val isBlackout: Boolean = false,
    val isLocked: Boolean = false,
    val levelVisible: Boolean = false,
    val levelIconRes: Int? = R.drawable.ic_volume_up,
    val levelProgress: Int? = 50,
    val levelMaxProgress: Int = 100,
    val levelText: String = "100",
    val speedBoostVisible: Boolean = false,
    val showBoostTicks: Boolean = true,
    val currentBoostIndex: Int = 4, // 2.0x
    val speedBoostLabel: String = "2.0x Speed Playing",
    val boostSpeeds: List<Float> = listOf(0.25f, 0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 4.0f),
    val controlsVisible: Boolean = false,
    val zoomScale: Float = 1.0f,
    val isZoomExpanded: Boolean = false,
    val isTapToZoomMode: Boolean = false,
    val resumeBannerText: String? = null,
)

/**
 * Compose screen for Vault Video Player (eleXML §5 D4).
 * Replaces activity_vault_player.xml while preserving 1:1 overlays and blackout veil.
 */
@Composable
fun VaultPlayerScreen(
    state: VaultPlayerUiState,
    player: Player? = null,
    modifier: Modifier = Modifier,
    onPlayerReady: (PlayerView) -> Unit = {},
    onPlayerRelease: (PlayerView) -> Unit = {},
    onUnlockClick: () -> Unit = {},
    onToggleZoomExpanded: () -> Unit = {},
    onZoomOut: () -> Unit = {},
    onZoomIn: () -> Unit = {},
    onCenterZoom: () -> Unit = {},
    onToggleTapToZoom: () -> Unit = {},
    onResetZoom: () -> Unit = {},
    onPlayFromStartClick: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val accent = cs.primary

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Player Surface
        PlayerViewHost(
            player = player,
            modifier = Modifier.fillMaxSize(),
            layoutRes = R.layout.player_view_host_vault,
            onReady = onPlayerReady,
            onRelease = onPlayerRelease,
        )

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

        // Level Indicator Bar (Volume, Brightness, Seek, Feedback)
        if (state.levelVisible) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 20.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xD916161C))
                    .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(24.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.levelIconRes?.let { iconRes ->
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = accent,
                    )
                }
                state.levelProgress?.let { progress ->
                    Spacer(Modifier.width(14.dp))
                    LinearProgressIndicator(
                        progress = {
                            (progress.toFloat() / state.levelMaxProgress.coerceAtLeast(1))
                                .coerceIn(0f, 1f)
                        },
                        modifier = Modifier
                            .width(130.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = accent,
                        trackColor = Color(0x4DFFFFFF),
                    )
                    Spacer(Modifier.width(14.dp))
                } ?: Spacer(Modifier.width(10.dp))
                Text(
                    text = state.levelText,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.defaultMinSize(minWidth = 34.dp),
                )
            }
        }

        // Tap-and-Hold Speed Boost Bar
        if (state.speedBoostVisible) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 20.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xD916161C))
                    .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(24.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.showBoostTicks) {
                    Row(
                        modifier = Modifier.padding(bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        state.boostSpeeds.forEachIndexed { index, spd ->
                            val isSelected = index == state.currentBoostIndex
                            Text(
                                text = "${spd}x",
                                color = if (isSelected) accent else Color(0xB3FFFFFF),
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painter = painterResource(R.drawable.ic_speed_play),
                        contentDescription = stringResource(R.string.speed),
                        modifier = Modifier.size(16.dp),
                        tint = accent,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = state.speedBoostLabel,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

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

        // Interactive zoom control bar (pinch anywhere, tap-spot zoom, center zoom, +/- , reset)
        VideoZoomControlOverlay(
            zoomScale = state.zoomScale,
            isZoomExpanded = state.isZoomExpanded,
            isTapToZoomMode = state.isTapToZoomMode,
            controlsVisible = state.controlsVisible,
            isLocked = state.isLocked,
            accentColor = accent,
            onToggleExpand = onToggleZoomExpanded,
            onZoomOut = onZoomOut,
            onZoomIn = onZoomIn,
            onCenterZoom = onCenterZoom,
            onToggleTapToZoom = onToggleTapToZoom,
            onResetZoom = onResetZoom,
        )

        // 2-second "Resumed from MM:SS · Play from start" banner
        VideoResumeBanner(
            resumedTimeText = state.resumeBannerText,
            isLocked = state.isLocked,
            accentColor = accent,
            onPlayFromStart = onPlayFromStartClick,
        )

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
