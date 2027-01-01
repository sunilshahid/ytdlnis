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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.ui.compose.theme.ButtonShapeStyle
import com.deniscerri.ytdl.ui.compose.theme.ButtonSurfaceStyle
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.ui.compose.theme.UiStyleConfig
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
    useOutlineDrawing: Boolean = false,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit,
) {
    val glass = rememberLiquidGlassBrushes(
        glowColor = glowColor,
        fillAlphaScale = fillAlphaScale,
    )
    val resolvedShadow = shadowElevation ?: if (glass.isDark) 10.dp else 6.dp

    if (useOutlineDrawing) {
        val shadowTint = Color.Black.copy(alpha = if (glass.isDark) 0.34f else 0.12f)
        Box(
            modifier = modifier.drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                val stroke = Stroke(width = borderWidth.toPx())
                val shadowOffsetY = (resolvedShadow.toPx() * 0.22f).coerceIn(1f, 4f)
                onDrawBehind {
                    if (resolvedShadow > 0.dp) {
                        translate(top = shadowOffsetY) {
                            drawOutline(outline = outline, color = shadowTint)
                        }
                    }
                    drawOutline(outline = outline, brush = glass.fillBrush)
                    if (showAmbientTopGlow) {
                        drawOutline(outline = outline, brush = glass.ambientTopBrush)
                    }
                    drawOutline(outline = outline, brush = glass.rimBrush, style = stroke)
                }
            },
            contentAlignment = contentAlignment,
            content = content,
        )
    } else {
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
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun resolveStyledButtonShape(shapeStyle: ButtonShapeStyle): Shape = when (shapeStyle) {
    ButtonShapeStyle.CIRCLE -> CircleShape
    ButtonShapeStyle.SQUIRCLE -> RoundedCornerShape(14.dp)
    ButtonShapeStyle.ROUNDED_SQUARE -> RoundedCornerShape(10.dp)
    ButtonShapeStyle.M3E_COOKIE -> MaterialShapes.Cookie4Sided.toShape()
}

/**
 * Renders the user's configured Back Arrow style (`Classic`, `Chevron`, `Bold M3E`, `Long Tail`).
 */
@Composable
fun StyledBackIcon(
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    uiStyleOverride: UiStyleConfig? = null,
) {
    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    val arrowStyle = (uiStyleOverride ?: themeConfig.uiStyle).backArrowStyle
    Icon(
        painter = painterResource(arrowStyle.iconRes),
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier,
    )
}

/**
 * Reusable global action/icon button obeying [UiStyleConfig] (`buttonSurface`, `buttonShape`,
 * and `glassIntensity`) with Material 3 Expressive spring press morph and optional ambient halo.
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
    uiStyleOverride: UiStyleConfig? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val isDark = cs.surface.luminance() < 0.5f
    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    val uiStyle = uiStyleOverride ?: themeConfig.uiStyle
    val surfaceStyle = uiStyle.buttonSurface
    val resolvedShape = resolveStyledButtonShape(uiStyle.buttonShape)
    val glassLevel = uiStyle.clampedGlassIntensity

    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "liquidGlassIconPressScale",
    )

    val isCookieShape = uiStyle.buttonShape == ButtonShapeStyle.M3E_COOKIE

    val clickableInner: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isCookieShape) Modifier else Modifier.clip(resolvedShape))
                .clickable(
                    interactionSource = interactionSource,
                    indication = if (isCookieShape) {
                        ripple(bounded = false, radius = size * 0.46f)
                    } else {
                        ripple(bounded = true)
                    },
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

    val buttonMod = (if (ambientHalo && surfaceStyle == ButtonSurfaceStyle.LIQUID_GLASS && glassLevel > 0.15f) Modifier else modifier)
        .size(size)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }

    // Key by (buttonShape, surfaceStyle) so switching away from concave Outline.Generic
    // (M3E Cookie) cleanly disposes any cached API-28 ViewLayer clip mask or BorderCache.
    val buttonContent: @Composable () -> Unit = {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            key(uiStyle.buttonShape, surfaceStyle) {
                when (surfaceStyle) {
                    ButtonSurfaceStyle.LIQUID_GLASS -> {
                        LiquidGlassSurface(
                            shape = resolvedShape,
                            glowColor = glowColor,
                            shadowElevation = (if (isDark) 8.dp else 5.dp) * glassLevel.coerceAtLeast(0.2f),
                            fillAlphaScale = 0.72f + 0.28f * glassLevel,
                            showAmbientTopGlow = false,
                            useOutlineDrawing = isCookieShape,
                            modifier = buttonMod,
                            contentAlignment = Alignment.Center,
                        ) { clickableInner() }
                    }

                    ButtonSurfaceStyle.SOFT_TONAL -> {
                        val fill = cs.surfaceContainerHigh
                        Box(
                            modifier = if (isCookieShape) {
                                buttonMod.drawWithCache {
                                    val outline = resolvedShape.createOutline(this.size, layoutDirection, this)
                                    onDrawBehind { drawOutline(outline = outline, color = fill) }
                                }
                            } else {
                                buttonMod
                                    .clip(resolvedShape)
                                    .background(fill)
                            },
                            contentAlignment = Alignment.Center,
                        ) { clickableInner() }
                    }

                    ButtonSurfaceStyle.CRISP_OUTLINE -> {
                        val fill = cs.surface.copy(alpha = if (isDark) 0.35f else 0.55f)
                        val strokeColor = cs.outlineVariant.copy(alpha = if (isDark) 0.80f else 0.90f)
                        Box(
                            modifier = if (isCookieShape) {
                                buttonMod.drawWithCache {
                                    val outline = resolvedShape.createOutline(this.size, layoutDirection, this)
                                    val stroke = Stroke(width = 1.15.dp.toPx())
                                    onDrawBehind {
                                        drawOutline(outline = outline, color = fill)
                                        drawOutline(outline = outline, color = strokeColor, style = stroke)
                                    }
                                }
                            } else {
                                buttonMod
                                    .clip(resolvedShape)
                                    .background(fill)
                                    .border(
                                        width = 1.15.dp,
                                        color = strokeColor,
                                        shape = resolvedShape,
                                    )
                            },
                            contentAlignment = Alignment.Center,
                        ) { clickableInner() }
                    }

                    ButtonSurfaceStyle.MINIMAL_BARE -> {
                        Box(
                            modifier = if (isCookieShape) buttonMod else buttonMod.clip(resolvedShape),
                            contentAlignment = Alignment.Center,
                        ) { clickableInner() }
                    }

                    ButtonSurfaceStyle.ELEVATED_CARD -> {
                        val fill = cs.surfaceContainerHighest
                        val shadowTint = Color.Black.copy(alpha = if (isDark) 0.32f else 0.14f)
                        Box(
                            modifier = if (isCookieShape) {
                                buttonMod.drawWithCache {
                                    val outline = resolvedShape.createOutline(this.size, layoutDirection, this)
                                    val offsetY = 2.dp.toPx()
                                    onDrawBehind {
                                        translate(top = offsetY) {
                                            drawOutline(outline = outline, color = shadowTint)
                                        }
                                        drawOutline(outline = outline, color = fill)
                                    }
                                }
                            } else {
                                buttonMod
                                    .shadow(
                                        elevation = if (isDark) 7.dp else 5.dp,
                                        shape = resolvedShape,
                                        ambientColor = glowColor.copy(alpha = 0.20f),
                                        spotColor = Color.Black.copy(alpha = 0.28f),
                                    )
                                    .clip(resolvedShape)
                                    .background(fill)
                            },
                            contentAlignment = Alignment.Center,
                        ) { clickableInner() }
                    }
                }
            }
        }
    }

    if (ambientHalo && surfaceStyle == ButtonSurfaceStyle.LIQUID_GLASS && glassLevel > 0.15f) {
        val haloSize = size + 6.dp
        val haloBrush = remember(isDark, glowColor, glassLevel) {
            Brush.radialGradient(
                0.00f to glowColor.copy(alpha = (if (isDark) 0.30f else 0.18f) * glassLevel),
                0.60f to glowColor.copy(alpha = (if (isDark) 0.10f else 0.06f) * glassLevel),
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
