package com.deniscerri.ytdl.cb.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import kotlin.math.PI
import kotlin.math.sin

private data class EmberSeed(
    val xFraction: Float,
    val phase: Float,
    val speed: Float,
    val radiusDp: Float,
    val drift: Float,
)

/**
 * Satisfying GPU-rendered DuckDuckGo-inspired rising Fire sweep overlay played on manual 🔥 tap
 * while cookies and RAM are being shredded in parallel on Dispatchers.IO.
 *
 * - Runs ~640 ms normally (~220 ms when Reduce Motion is enabled).
 * - Never blocks emergency snatch/theft burn (which kills instantaneously).
 */
@Composable
fun CbFireBurnOverlay(
    fireproofCount: Int,
    onAnimationComplete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion
    val progress = remember { Animatable(0f) }

    val embers = remember {
        List(22) { idx ->
            val seed = (idx * 37 + 13) % 100
            EmberSeed(
                xFraction = ((idx * 19 + 7) % 92 + 4) / 100f,
                phase = (seed / 100f) * 0.45f,
                speed = 0.85f + ((idx * 29) % 45) / 100f,
                radiusDp = 2.2f + (idx % 4) * 1.3f,
                drift = if (idx % 2 == 0) 1f else -1f,
            )
        }
    }

    LaunchedEffect(Unit) {
        val durationMs = if (reduceMotion) 220 else 640
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = durationMs,
                easing = if (reduceMotion) LinearEasing else FastOutSlowInEasing,
            ),
        )
        onAnimationComplete()
    }

    val p = progress.value

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // Darken the underlying page smoothly ahead of the flame wave
            drawRect(
                color = Color(0xFF0E0907).copy(alpha = (p * 0.72f).coerceIn(0f, 0.88f)),
            )

            if (reduceMotion) {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFFE64A19).copy(alpha = (p * 0.85f).coerceIn(0f, 0.9f)),
                            Color(0xFF1A0904).copy(alpha = (p * 0.96f).coerceIn(0f, 0.98f)),
                        ),
                    ),
                )
            } else {
                // Flame front sweeps from below bottom (1.18h) up past top (-0.22h)
                val baseY = h * (1.18f - p * 1.42f)
                val waveAmp = h * 0.055f * (1f - (p * 0.35f))

                // Back crimson/ember flame wave
                val backPath = buildFlamePath(
                    width = w,
                    height = h,
                    frontY = baseY - h * 0.06f,
                    amplitude = waveAmp * 1.25f,
                    frequency = 2.6f,
                    phase = p * 7.2f,
                )
                drawPath(
                    path = backPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFFFF6D00).copy(alpha = 0.72f),
                            Color(0xFFD84315).copy(alpha = 0.92f),
                            Color(0xFF1C0A05),
                        ),
                        startY = (baseY - h * 0.14f).coerceAtLeast(0f),
                        endY = h,
                    ),
                )

                // Mid vibrant orange flame wave
                val midPath = buildFlamePath(
                    width = w,
                    height = h,
                    frontY = baseY,
                    amplitude = waveAmp,
                    frequency = 3.4f,
                    phase = -p * 9.5f + 1.2f,
                )
                drawPath(
                    path = midPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFFFFAB00).copy(alpha = 0.92f),
                            Color(0xFFFF5722).copy(alpha = 0.96f),
                            Color(0xFF210B05),
                        ),
                        startY = (baseY - h * 0.06f).coerceAtLeast(0f),
                        endY = (baseY + h * 0.45f).coerceAtMost(h),
                    ),
                )

                // Inner hot gold rim at the flame crest
                val frontPath = buildFlamePath(
                    width = w,
                    height = h,
                    frontY = baseY + h * 0.045f,
                    amplitude = waveAmp * 0.7f,
                    frequency = 4.6f,
                    phase = p * 11.4f + 2.4f,
                )
                drawPath(
                    path = frontPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFFFFD54F).copy(alpha = 0.75f),
                            Color(0xFFBF360C).copy(alpha = 0.94f),
                            Color(0xFF120705),
                        ),
                        startY = baseY.coerceAtLeast(0f),
                        endY = (baseY + h * 0.34f).coerceAtMost(h),
                    ),
                )

                // Rising glowing embers ahead of the crest
                for (ember in embers) {
                    val ep = ((p - ember.phase * 0.4f) * ember.speed).coerceIn(0f, 1f)
                    if (ep <= 0.01f || ep >= 0.98f) continue
                    val ex = w * ember.xFraction + sin(ep * 2f * PI.toFloat()) * 16.dp.toPx() * ember.drift
                    val ey = baseY - ep * h * 0.36f
                    val alpha = (1f - ep) * 0.92f
                    drawCircle(
                        color = Color(0xFFFFD180).copy(alpha = alpha),
                        radius = ember.radiusDp.dp.toPx() * (1f - ep * 0.4f),
                        center = Offset(ex, ey),
                    )
                }

                // Final clean fade to deep obsidian right before process exit
                if (p > 0.76f) {
                    val fade = ((p - 0.76f) / 0.24f).coerceIn(0f, 1f)
                    drawRect(color = Color(0xFF0E0907).copy(alpha = fade * 0.92f))
                }
            }
        }

        // Centered burning status badge
        val badgeAlpha = when {
            p < 0.14f -> p / 0.14f
            p > 0.85f -> (1f - p) / 0.15f
            else -> 1f
        }.coerceIn(0f, 1f)
        val badgeScale = 0.88f + (p * 0.16f).coerceAtMost(0.14f)

        Surface(
            shape = RoundedCornerShape(28.dp),
            color = Color(0xFF1F1411).copy(alpha = 0.90f),
            tonalElevation = 8.dp,
            modifier = Modifier
                .graphicsLayer {
                    alpha = badgeAlpha
                    scaleX = badgeScale
                    scaleY = badgeScale
                }
                .padding(horizontal = 32.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 26.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFFFF6D00).copy(alpha = 0.24f),
                    modifier = Modifier.size(54.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(R.drawable.ic_cb_fire),
                            contentDescription = null,
                            tint = Color(0xFFFFAB40),
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Burning session…",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (fireproofCount > 0) {
                        "Wiping RAM • Keeping $fireproofCount Fireproof site(s)"
                    } else {
                        "Wiping tabs, cookies & RAM"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.78f),
                )
            }
        }
    }
}

private fun buildFlamePath(
    width: Float,
    height: Float,
    frontY: Float,
    amplitude: Float,
    frequency: Float,
    phase: Float,
): Path {
    val path = Path()
    val steps = 28
    path.moveTo(0f, height + 20f)
    path.lineTo(0f, frontY)
    for (i in 0..steps) {
        val t = i.toFloat() / steps.toFloat()
        val x = width * t
        val primary = sin(t * frequency * 2f * PI.toFloat() + phase)
        val secondary = sin(t * frequency * 4.3f * PI.toFloat() - phase * 1.4f) * 0.42f
        val y = frontY + (primary + secondary) * amplitude
        path.lineTo(x, y)
    }
    path.lineTo(width, height + 20f)
    path.close()
    return path
}
