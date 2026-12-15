package com.deniscerri.ytdl.ui.compose.play

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

private val ExpressiveBarEasing = CubicBezierEasing(0.38f, 0f, 0.22f, 1f)

/**
 * Material 3 Expressive 3-bar animated now-playing equalizer indicator.
 *
 * Uses three incommensurate multi-keyframe loops so the bars organically take turns
 * rising and falling without robotic lockstep. All animated floats are read inside
 * the [Canvas] draw lambda for zero per-frame recompositions.
 */
@Composable
fun PlayingEqualizerBars(
    color: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    isAnimating: Boolean = true,
) {
    val bar0: State<Float>
    val bar1: State<Float>
    val bar2: State<Float>

    if (isAnimating) {
        val transition = rememberInfiniteTransition(label = "playingEqualizerBars")
        bar0 = transition.animateFloat(
            initialValue = 0.28f,
            targetValue = 0.28f,
            animationSpec = infiniteRepeatable(
                animation = keyframes {
                    durationMillis = 860
                    0.28f at 0 using ExpressiveBarEasing
                    0.92f at 250 using ExpressiveBarEasing
                    0.38f at 490 using ExpressiveBarEasing
                    0.70f at 680 using ExpressiveBarEasing
                    0.28f at 860
                },
                repeatMode = RepeatMode.Restart,
            ),
            label = "eqBar0",
        )
        bar1 = transition.animateFloat(
            initialValue = 0.96f,
            targetValue = 0.96f,
            animationSpec = infiniteRepeatable(
                animation = keyframes {
                    durationMillis = 700
                    0.96f at 0 using ExpressiveBarEasing
                    0.32f at 220 using ExpressiveBarEasing
                    0.82f at 430 using ExpressiveBarEasing
                    0.46f at 580 using ExpressiveBarEasing
                    0.96f at 700
                },
                repeatMode = RepeatMode.Restart,
            ),
            label = "eqBar1",
        )
        bar2 = transition.animateFloat(
            initialValue = 0.54f,
            targetValue = 0.54f,
            animationSpec = infiniteRepeatable(
                animation = keyframes {
                    durationMillis = 980
                    0.54f at 0 using ExpressiveBarEasing
                    0.24f at 200 using ExpressiveBarEasing
                    0.94f at 510 using ExpressiveBarEasing
                    0.36f at 760 using ExpressiveBarEasing
                    0.54f at 980
                },
                repeatMode = RepeatMode.Restart,
            ),
            label = "eqBar2",
        )
    } else {
        bar0 = rememberUpdatedState(0.38f)
        bar1 = rememberUpdatedState(0.84f)
        bar2 = rememberUpdatedState(0.58f)
    }

    val semanticsModifier = if (contentDescription != null) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else {
        Modifier
    }

    Canvas(modifier = modifier.then(semanticsModifier)) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val barWidth = w * 0.18f
        val barGap = w * 0.11f
        val totalWidth = barWidth * 3f + barGap * 2f
        val startX = (w - totalWidth) * 0.5f

        val topInset = h * 0.12f
        val bottomY = h * 0.88f
        val maxHeight = (bottomY - topInset).coerceAtLeast(barWidth)
        val corner = CornerRadius(barWidth * 0.5f, barWidth * 0.5f)

        val h0 = (maxHeight * bar0.value).coerceIn(barWidth, maxHeight)
        val h1 = (maxHeight * bar1.value).coerceIn(barWidth, maxHeight)
        val h2 = (maxHeight * bar2.value).coerceIn(barWidth, maxHeight)

        drawRoundRect(
            color = color,
            topLeft = Offset(startX, bottomY - h0),
            size = Size(barWidth, h0),
            cornerRadius = corner,
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(startX + barWidth + barGap, bottomY - h1),
            size = Size(barWidth, h1),
            cornerRadius = corner,
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(startX + (barWidth + barGap) * 2f, bottomY - h2),
            size = Size(barWidth, h2),
            cornerRadius = corner,
        )
    }
}
