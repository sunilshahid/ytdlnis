package com.deniscerri.ytdl.ui.compose.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Shared Settings-style M3 Expressive press squash + spring bounce modifier.
 *
 * Squashes quickly down to [pressedScale] (70ms) on press, joins on quick release so short taps
 * always register the squash, and bounces back cleanly via a damped spring.
 */
fun Modifier.bouncyPressScale(
    interactionSource: InteractionSource,
    reduceMotion: Boolean = false,
    enabled: Boolean = true,
    pressedScale: Float = 0.94f,
): Modifier = composed {
    val scale = remember { Animatable(1f) }

    LaunchedEffect(interactionSource, reduceMotion, enabled) {
        if (reduceMotion || !enabled) {
            scale.snapTo(1f)
            return@LaunchedEffect
        }
        var pressJob: Job? = null
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    pressJob?.cancel()
                    pressJob = launch {
                        scale.animateTo(
                            targetValue = pressedScale,
                            animationSpec = tween(durationMillis = 70, easing = FastOutSlowInEasing),
                        )
                    }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    val currentJob = pressJob
                    launch {
                        currentJob?.join()
                        scale.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = 0.45f,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                        )
                    }
                }
            }
        }
    }

    graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}
