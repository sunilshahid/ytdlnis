package com.deniscerri.ytdl.ui.compose.play.video

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.util.HapticUtil
import java.util.Locale

/**
 * Compact frosted zoom control bar shared by both the regular Video Player and Private Vault
 * Video Player. Supports stepping zoom (- / +), Center Zoom, Tap-any-Spot Zoom, and Reset.
 */
@Composable
fun BoxScope.VideoZoomControlOverlay(
    zoomScale: Float,
    isZoomExpanded: Boolean,
    isTapToZoomMode: Boolean,
    controlsVisible: Boolean,
    isLocked: Boolean,
    accentColor: Color,
    onToggleExpand: () -> Unit,
    onZoomOut: () -> Unit,
    onZoomIn: () -> Unit,
    onCenterZoom: () -> Unit,
    onToggleTapToZoom: () -> Unit,
    onResetZoom: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val isZoomed = zoomScale > 1.01f
    val showExpandedBar = !isLocked && (isZoomExpanded || isZoomed || isTapToZoomMode)
    val showCollapsedChip = !isLocked && !showExpandedBar && controlsVisible

    AnimatedVisibility(
        visible = showCollapsedChip,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = 66.dp, end = 16.dp),
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color(0xB816161C))
                .border(1.dp, Color(0x38FFFFFF), CircleShape)
                .clickable {
                    HapticUtil.performTabSelect(context, view)
                    onToggleExpand()
                }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = stringResource(R.string.zoom_controls),
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }

    AnimatedVisibility(
        visible = showExpandedBar,
        enter = fadeIn() + slideInVertically { -it / 3 },
        exit = fadeOut() + slideOutVertically { -it / 3 },
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 64.dp, start = 12.dp, end = 12.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xD916161C))
                    .border(
                        1.dp,
                        if (isZoomed || isTapToZoomMode) accentColor.copy(alpha = 0.55f) else Color(0x38FFFFFF),
                        CircleShape,
                    )
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ZoomPillActionButton(
                    label = "−",
                    enabled = zoomScale > 1.01f,
                    onClick = {
                        HapticUtil.performStepTick(context, view)
                        onZoomOut()
                    },
                )

                Text(
                    text = String.format(Locale.US, "%.1fx", zoomScale),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )

                ZoomPillActionButton(
                    label = "+",
                    enabled = zoomScale < 4.95f,
                    onClick = {
                        HapticUtil.performStepTick(context, view)
                        onZoomIn()
                    },
                )

                Box(
                    modifier = Modifier
                        .padding(horizontal = 2.dp)
                        .size(width = 1.dp, height = 16.dp)
                        .background(Color(0x33FFFFFF)),
                )

                ZoomPillChip(
                    label = stringResource(R.string.zoom_center),
                    active = false,
                    accentColor = accentColor,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onCenterZoom()
                    },
                )

                ZoomPillChip(
                    label = stringResource(R.string.zoom_spot),
                    active = isTapToZoomMode,
                    accentColor = accentColor,
                    onClick = {
                        HapticUtil.performToggle(context, view)
                        onToggleTapToZoom()
                    },
                )

                if (isZoomed) {
                    ZoomPillChip(
                        label = stringResource(R.string.zoom_reset),
                        active = false,
                        accentColor = accentColor,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onResetZoom()
                        },
                    )
                } else {
                    ZoomPillActionButton(
                        label = "✕",
                        enabled = true,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onToggleExpand()
                        },
                    )
                }
            }

            if (isTapToZoomMode) {
                Spacer(Modifier.size(6.dp))
                Text(
                    text = stringResource(R.string.zoom_tap_spot_hint),
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xCC16161C))
                        .border(1.dp, accentColor.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun ZoomPillActionButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(if (enabled) Color(0x26FFFFFF) else Color(0x0DFFFFFF))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (enabled) Color.White else Color(0x55FFFFFF),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun ZoomPillChip(
    label: String,
    active: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) accentColor.copy(alpha = 0.30f) else Color(0x1FFFFFFF))
            .border(
                1.dp,
                if (active) accentColor else Color.Transparent,
                CircleShape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (active) accentColor else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * 1.5–2 second frosted banner shown when resuming a video from its saved timestamp, offering
 * a one-tap "Play from start" action.
 */
@Composable
fun BoxScope.VideoResumeBanner(
    resumedTimeText: String?,
    isLocked: Boolean,
    accentColor: Color,
    onPlayFromStart: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    AnimatedVisibility(
        visible = !resumedTimeText.isNullOrBlank() && !isLocked,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 116.dp),
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color(0xE616161C))
                .border(1.dp, accentColor.copy(alpha = 0.45f), CircleShape)
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.resumed_from, resumedTimeText.orEmpty()),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.play_from_start),
                color = accentColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.16f))
                    .clickable {
                        HapticUtil.performTabSelect(context, view)
                        onPlayFromStart()
                    }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}
