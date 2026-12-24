package com.deniscerri.ytdl.ui.compose.play.video

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.util.HapticUtil
import java.util.Locale
import kotlin.math.round

private val HudPillBackground = Color(0xA6000000)
private val HudTrackBackground = Color(0x47FFFFFF)
private val DefaultBoostSpeeds = listOf(0.25f, 0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 4.0f)

fun formatCompactBoostSpeed(speed: Float): String {
    val rounded = round(speed * 100f) / 100f
    return when {
        rounded % 1f == 0f -> "${rounded.toInt()}x"
        (rounded * 10f) % 1f == 0f -> String.format(Locale.US, "%.1fx", rounded)
        else -> String.format(Locale.US, "%.2fx", rounded)
    }
}

/**
 * Sleek borderless translucent dark capsule HUD shared by External and Vault video players
 * for volume, brightness, ±10s skip, swipe seek, and compact status feedback.
 */
@Composable
fun BoxScope.VideoHudFeedbackPill(
    visible: Boolean,
    @DrawableRes iconRes: Int?,
    text: String,
    progress: Int?,
    maxProgress: Int = 100,
    controlsVisible: Boolean = false,
) {
    val topPadding by animateDpAsState(
        targetValue = if (controlsVisible) 68.dp else 20.dp,
        animationSpec = tween(durationMillis = 160),
        label = "hud_pill_top_padding",
    )
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(durationMillis = 90)),
        exit = fadeOut(animationSpec = tween(durationMillis = 150)),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = topPadding, start = 16.dp, end = 16.dp),
    ) {
        val hasBar = progress != null
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(HudPillBackground)
                .padding(
                    horizontal = if (hasBar) 15.dp else 13.dp,
                    vertical = if (hasBar) 9.dp else 7.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (iconRes != null) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(if (hasBar) 20.dp else 17.dp),
                    tint = Color.White,
                )
            }
            if (progress != null) {
                val fraction = (progress.toFloat() / maxProgress.coerceAtLeast(1)).coerceIn(0f, 1f)
                val barWidth = if (text.length > 6) 84.dp else 112.dp
                if (iconRes != null) Spacer(Modifier.width(12.dp))
                Box(
                    modifier = Modifier
                        .width(barWidth)
                        .height(3.5.dp)
                        .clip(CircleShape)
                        .background(HudTrackBackground),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fraction)
                            .clip(CircleShape)
                            .background(Color.White),
                    )
                }
                Spacer(Modifier.width(12.dp))
            } else if (iconRes != null) {
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                color = Color.White,
                fontSize = if (hasBar) 14.sp else 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                textAlign = if (hasBar) TextAlign.Center else TextAlign.Start,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = if (hasBar && text.length <= 5) {
                    Modifier.defaultMinSize(minWidth = 24.dp)
                } else {
                    Modifier
                },
            )
        }
    }
}

/**
 * Compact dark translucent speed-boost capsule shared by External and Vault video players.
 * Shows a tidy speed-tick bar while starting/sliding, then smoothly morphs into a compact
 * small "2x" pill matching the audio & brightness HUD style.
 */
@Composable
fun BoxScope.VideoSpeedBoostPill(
    visible: Boolean,
    showTicks: Boolean,
    currentIndex: Int,
    speedLabel: String,
    speeds: List<Float> = DefaultBoostSpeeds,
    controlsVisible: Boolean = false,
) {
    val topPadding by animateDpAsState(
        targetValue = if (controlsVisible) 68.dp else 20.dp,
        animationSpec = tween(durationMillis = 160),
        label = "speed_boost_pill_top_padding",
    )
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(durationMillis = 90)),
        exit = fadeOut(animationSpec = tween(durationMillis = 150)),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = topPadding, start = 12.dp, end = 12.dp),
    ) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(HudPillBackground)
                .animateContentSize(animationSpec = tween(durationMillis = 160))
                .padding(
                    horizontal = if (showTicks) 10.dp else 13.dp,
                    vertical = 7.dp,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (showTicks) {
                Row(
                    modifier = Modifier.padding(bottom = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    speeds.forEachIndexed { index, spd ->
                        val isSelected = index == currentIndex
                        Text(
                            text = formatCompactBoostSpeed(spd),
                            color = if (isSelected) Color.White else Color(0x8CFFFFFF),
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (isSelected) Color(0x30FFFFFF) else Color.Transparent)
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_speed_play),
                    contentDescription = stringResource(R.string.speed),
                    modifier = Modifier.size(if (showTicks) 14.dp else 15.dp),
                    tint = Color.White,
                )
                Text(
                    text = speedLabel,
                    color = Color.White,
                    fontSize = if (showTicks) 12.sp else 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}

/**
 * Compact auto-hiding frosted zoom control pill shared by both the regular Video Player and
 * Private Vault Video Player. Appears only during/after pinch zoom (fingers-only trigger),
 * sits cleanly near the top edge, and auto-hides shortly after zoom interaction finishes.
 */
@Composable
fun BoxScope.VideoZoomControlOverlay(
    zoomScale: Float,
    zoomPillVisible: Boolean,
    controlsVisible: Boolean,
    isLocked: Boolean,
    accentColor: Color,
    onZoomOut: () -> Unit,
    onZoomIn: () -> Unit,
    onCenterZoom: () -> Unit,
    onResetZoom: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val isZoomed = zoomScale > 1.01f
    val showPill = !isLocked && zoomPillVisible

    val topPadding by animateDpAsState(
        targetValue = if (controlsVisible) 68.dp else 16.dp,
        animationSpec = tween(durationMillis = 160),
        label = "zoom_pill_top_padding",
    )

    AnimatedVisibility(
        visible = showPill,
        enter = fadeIn() + slideInVertically { -it / 2 },
        exit = fadeOut() + slideOutVertically { -it / 2 },
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = topPadding, start = 12.dp, end = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color(0xD916161C))
                .border(
                    1.dp,
                    if (isZoomed) accentColor.copy(alpha = 0.55f) else Color(0x38FFFFFF),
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
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onCenterZoom()
                },
            )

            if (isZoomed) {
                ZoomPillChip(
                    label = stringResource(R.string.zoom_reset),
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onResetZoom()
                    },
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
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(Color(0x1FFFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * 2-second frosted banner shown when opening a previously watched video from the beginning,
 * offering a one-tap "Resume" jump to the saved timestamp.
 */
@Composable
fun BoxScope.VideoResumeBanner(
    savedTimeText: String?,
    isLocked: Boolean,
    accentColor: Color,
    controlsVisible: Boolean = false,
    onResumeClick: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val bottomPadding by animateDpAsState(
        targetValue = if (controlsVisible) 112.dp else 24.dp,
        animationSpec = tween(durationMillis = 180),
        label = "resume_banner_bottom_padding",
    )

    AnimatedVisibility(
        visible = !savedTimeText.isNullOrBlank() && !isLocked,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = bottomPadding),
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
                text = stringResource(R.string.resume_from_prompt, savedTimeText.orEmpty()),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.resume_action),
                color = accentColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.16f))
                    .clickable {
                        HapticUtil.performTabSelect(context, view)
                        onResumeClick()
                    }
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}
