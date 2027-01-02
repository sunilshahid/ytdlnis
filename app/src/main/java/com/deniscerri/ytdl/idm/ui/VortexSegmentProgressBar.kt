package com.deniscerri.ytdl.idm.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * IDM-style Material 3 multi-segment download progress bar rendering live fill progress for
 * every active Vortex Engine worker slot side-by-side.
 */
@Composable
fun VortexSegmentProgressBar(
    segmentFills: List<Float>,
    overallProgress: Float,
    isPaused: Boolean,
    modifier: Modifier = Modifier,
    barHeight: Dp = 5.dp,
    activeColor: Color = MaterialTheme.colorScheme.primary,
    pausedColor: Color = MaterialTheme.colorScheme.outline,
    trackColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
) {
    val fillColor = if (isPaused) pausedColor else activeColor
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(barHeight),
    ) {
        val count = segmentFills.size.coerceAtMost(16)
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        if (count <= 1) {
            drawRoundRect(
                color = trackColor,
                topLeft = Offset.Zero,
                size = size,
                cornerRadius = radius,
            )
            val clamped = overallProgress.coerceIn(0f, 1f)
            if (clamped > 0f) {
                drawRoundRect(
                    color = fillColor,
                    topLeft = Offset.Zero,
                    size = Size(size.width * clamped, size.height),
                    cornerRadius = radius,
                )
            }
            return@Canvas
        }

        val gapPx = 2.dp.toPx()
        val totalGaps = gapPx * (count - 1)
        val slotW = ((size.width - totalGaps) / count.toFloat()).coerceAtLeast(2f)
        val slotRadius = CornerRadius(size.height / 2f, size.height / 2f)

        for (i in 0 until count) {
            val left = i * (slotW + gapPx)
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(left, 0f),
                size = Size(slotW, size.height),
                cornerRadius = slotRadius,
            )
            val fill = segmentFills[i].coerceIn(0f, 1f)
            if (fill > 0.005f) {
                drawRoundRect(
                    color = fillColor,
                    topLeft = Offset(left, 0f),
                    size = Size((slotW * fill).coerceAtLeast(size.height * 0.5f).coerceAtMost(slotW), size.height),
                    cornerRadius = slotRadius,
                )
            }
        }
    }
}
