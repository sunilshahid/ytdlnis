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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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

    AnimatedVisibility(
        visible = showPill,
        enter = fadeIn() + slideInVertically { -it / 2 },
        exit = fadeOut() + slideOutVertically { -it / 2 },
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = if (controlsVisible) 56.dp else 16.dp, start = 12.dp, end = 12.dp),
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
    onResumeClick: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    AnimatedVisibility(
        visible = !savedTimeText.isNullOrBlank() && !isLocked,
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
