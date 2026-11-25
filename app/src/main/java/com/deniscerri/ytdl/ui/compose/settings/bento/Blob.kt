package com.deniscerri.ytdl.ui.compose.settings.bento

import androidx.annotation.DrawableRes
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.ui.compose.settings.LocalSettingsSharedTransitionScope
import com.deniscerri.ytdl.ui.compose.theme.ThemeController

/** Pill badge for a Bento card's top-end corner. */
@Composable
fun CountPill(value: Int, colors: BentoColors) {
    Box(
        Modifier
            .clip(CircleShape)
            .background(colors.accent.copy(alpha = 0.22f))
            .padding(horizontal = 9.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            value.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = colors.accent,
        )
    }
}

/** 48 dp Material 3 Expressive shaped badge wrapping the card's leading icon. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ScallopedIconBadge(
    @DrawableRes iconRes: Int,
    shape: RoundedPolygon,
    colors: BentoColors,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .background(colors.onContainer.copy(alpha = 0.14f), shape.toShape()),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = colors.onContainer,
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * Large translucent expressive shape anchored behind the card's bottom-end corner, rotating
 * continuously at draw phase (`graphicsLayer`) and frozen when reduce-motion is enabled.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalSharedTransitionApi::class)
@Composable
fun RotatingCornerShape(
    shape: RoundedPolygon,
    color: Color,
    size: Dp,
    modifier: Modifier = Modifier,
    periodMs: Int = 24_000,
) {
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val transitionActive = LocalSettingsSharedTransitionScope.current?.isTransitionActive == true
    val still = config.reduceMotion || transitionActive
    val transition = rememberInfiniteTransition(label = "bentoCornerSpin")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = if (still) 0f else 360f,
        animationSpec = infiniteRepeatable(tween(periodMs, easing = LinearEasing)),
        label = "bentoCornerAngle",
    )

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer { rotationZ = angle }
            .background(color, shape.toShape())
    )
}
