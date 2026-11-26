package com.deniscerri.ytdl.ui.compose.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * Breathing, glowing circular status dot for live health indicators (e.g. YouTube cookies).
 * Green when [healthy] is true, red when false.
 */
@Composable
fun PulsingStatusDot(
    healthy: Boolean,
    reduceMotion: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val dotColor = if (healthy) Color(0xFF22C55E) else Color(0xFFEF4444)

    val transition = rememberInfiniteTransition(label = "statusDotPulse")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1350, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "statusDotFraction",
    )

    val glowScale = if (reduceMotion) 1f else 0.82f + 0.45f * pulse
    val glowAlpha = if (reduceMotion) 0.30f else 0.18f + 0.44f * pulse
    val coreScale = if (reduceMotion) 1f else 0.86f + 0.24f * pulse

    Box(
        modifier = modifier.size(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(16.dp)
                .graphicsLayer {
                    scaleX = glowScale
                    scaleY = glowScale
                }
                .clip(CircleShape)
                .background(dotColor.copy(alpha = glowAlpha))
        )
        Box(
            modifier = Modifier
                .size(8.dp)
                .graphicsLayer {
                    scaleX = coreScale
                    scaleY = coreScale
                }
                .clip(CircleShape)
                .background(dotColor)
        )
    }
}
