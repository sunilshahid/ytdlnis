package com.deniscerri.ytdl.ui.compose.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.util.HapticUtil

@Immutable
data class LiquidGlassBrushes(
    val fillBrush: Brush,
    val rimBrush: Brush,
    val ambientTopBrush: Brush,
    val isDark: Boolean,
)

/**
 * Shared Apple-style Liquid Glass brush palette (Android 9+ compatible without runtime blur).
 * Combines a translucent vertical gradient fill, diagonal specular rim highlight, and soft
 * radial top ambient glow anchored cleanly to the active theme palette.
 */
@Composable
fun rememberLiquidGlassBrushes(
    glowColor: Color = MaterialTheme.colorScheme.primary,
    fillAlphaScale: Float = 1f,
): LiquidGlassBrushes {
    val cs = MaterialTheme.colorScheme
    val isDark = cs.surface.luminance() < 0.5f

    return remember(isDark, glowColor, cs, fillAlphaScale) {
        val rimBrush = Brush.linearGradient(
            colors = if (isDark) {
                listOf(
                    Color.White.copy(alpha = 0.44f),
                    Color.White.copy(alpha = 0.10f),
                    glowColor.copy(alpha = 0.42f),
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.96f),
                    glowColor.copy(alpha = 0.28f),
                    glowColor.copy(alpha = 0.50f),
                )
            }
        )

        val a1 = (if (isDark) 0.80f else 0.94f) * fillAlphaScale
        val a2 = (if (isDark) 0.65f else 0.80f) * fillAlphaScale
        val a3 = (if (isDark) 0.40f else 0.65f) * fillAlphaScale
        val fillBrush = Brush.verticalGradient(
            if (isDark) {
                listOf(
                    cs.surfaceContainerHighest.copy(alpha = a1.coerceIn(0f, 1f)),
                    cs.surfaceContainer.copy(alpha = a2.coerceIn(0f, 1f)),
                    cs.primaryContainer.copy(alpha = a3.coerceIn(0f, 1f)),
                )
            } else {
                listOf(
                    Color.White.copy(alpha = a1.coerceIn(0f, 1f)),
                    cs.surfaceContainerLowest.copy(alpha = a2.coerceIn(0f, 1f)),
                    cs.primaryContainer.copy(alpha = a3.coerceIn(0f, 1f)),
                )
            }
        )

        val ambientTopBrush = Brush.radialGradient(
            colors = listOf(
                glowColor.copy(alpha = if (isDark) 0.22f else 0.16f),
                Color.Transparent,
            )
        )

        LiquidGlassBrushes(
            fillBrush = fillBrush,
            rimBrush = rimBrush,
            ambientTopBrush = ambientTopBrush,
            isDark = isDark,
        )
    }
}

/**
 * Reusable floating Liquid Glass container with layered gradient fill, specular rim border,
 * and tinted ambient drop shadow.
 */
@Composable
fun LiquidGlassSurface(
    shape: Shape,
    modifier: Modifier = Modifier,
    glowColor: Color = MaterialTheme.colorScheme.primary,
    borderWidth: Dp = 1.15.dp,
    shadowElevation: Dp? = null,
    fillAlphaScale: Float = 1f,
    showAmbientTopGlow: Boolean = true,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit,
) {
    val glass = rememberLiquidGlassBrushes(
        glowColor = glowColor,
        fillAlphaScale = fillAlphaScale,
    )
    val resolvedShadow = shadowElevation ?: if (glass.isDark) 10.dp else 6.dp

    Box(
        modifier = modifier
            .shadow(
                elevation = resolvedShadow,
                shape = shape,
                ambientColor = glowColor.copy(alpha = if (glass.isDark) 0.30f else 0.22f),
                spotColor = Color.Black.copy(alpha = if (glass.isDark) 0.36f else 0.14f),
            )
            .clip(shape)
            .background(glass.fillBrush)
            .then(if (showAmbientTopGlow) Modifier.background(glass.ambientTopBrush) else Modifier)
            .border(width = borderWidth, brush = glass.rimBrush, shape = shape),
        contentAlignment = contentAlignment,
        content = content,
    )
}

/**
 * Reusable Liquid Glass circular action/icon button with Material 3 Expressive spring press morph
 * and optional soft ambient halo glow ring.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LiquidGlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    glowColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    ambientHalo: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val isDark = cs.surface.luminance() < 0.5f
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "liquidGlassIconPressScale",
    )

    val buttonContent: @Composable () -> Unit = {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            LiquidGlassSurface(
                shape = CircleShape,
                glowColor = glowColor,
                shadowElevation = if (isDark) 8.dp else 5.dp,
                showAmbientTopGlow = false,
                modifier = (if (ambientHalo) Modifier else modifier)
                    .size(size)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    },
                contentAlignment = Alignment.Center,
            ) {
                // Keep clickable + bounded ripple strictly INSIDE LiquidGlassSurface's CircleShape clip
                // so tapping never flashes a rectangular ripple box outside the circular glass ring.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = ripple(bounded = true),
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                onClick()
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    content()
                }
            }
        }
    }

    if (ambientHalo) {
        val haloSize = size + 6.dp
        val haloBrush = remember(isDark, glowColor) {
            Brush.radialGradient(
                0.00f to glowColor.copy(alpha = if (isDark) 0.30f else 0.18f),
                0.60f to glowColor.copy(alpha = if (isDark) 0.10f else 0.06f),
                1.00f to Color.Transparent,
            )
        }
        Box(
            modifier = modifier.size(haloSize),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(haloSize)
                    .background(brush = haloBrush, shape = CircleShape)
            )
            buttonContent()
        }
    } else {
        buttonContent()
    }
}
