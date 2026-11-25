package com.deniscerri.ytdl.ui.compose.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.hypot

class ThemeRevealController internal constructor(
    private val trigger: (Offset?, () -> Unit) -> Unit,
) {
    fun run(origin: Offset? = null, onApply: () -> Unit) {
        trigger(origin, onApply)
    }
}

val LocalThemeReveal = staticCompositionLocalOf<ThemeRevealController?> { null }

fun Modifier.trackCenter(target: MutableState<Offset?>): Modifier = onGloballyPositioned { coords ->
    target.value = coords.boundsInRoot().center
}

/**
 * Snapshots the previous frame and wipes it outward in a circle centered on the tapped
 * swatch or theme card when switching themes or palettes.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ThemeRevealHost(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val scope: CoroutineScope = rememberCoroutineScope()
    val graphicsLayer = rememberGraphicsLayer()
    val effectsSpec: FiniteAnimationSpec<Float> = MaterialTheme.motionScheme.slowEffectsSpec()

    var snapshot by remember { mutableStateOf<ImageBitmap?>(null) }
    var origin by remember { mutableStateOf<Offset?>(null) }
    val progress = remember { Animatable(0f) }

    val controller = remember(config.reduceMotion, effectsSpec) {
        ThemeRevealController { tapOrigin, onApply ->
            if (config.reduceMotion || tapOrigin == null || snapshot != null) {
                onApply()
                return@ThemeRevealController
            }
            scope.launch {
                val captured = withTimeoutOrNull(120L) {
                    runCatching { graphicsLayer.toImageBitmap() }.getOrNull()
                }
                if (captured == null) {
                    onApply()
                    return@launch
                }
                origin = tapOrigin
                snapshot = captured
                progress.snapTo(0f)
                onApply()
                progress.animateTo(1f, effectsSpec)
                snapshot = null
                origin = null
            }
        }
    }

    CompositionLocalProvider(LocalThemeReveal provides controller) {
        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        graphicsLayer.record {
                            this@drawWithContent.drawContent()
                        }
                        drawLayer(graphicsLayer)
                    }
            ) {
                content()
            }

            val bmp = snapshot
            val center = origin
            if (bmp != null && center != null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val maxRadius = hypot(size.width, size.height) * 1.05f
                    val radius = (progress.value * maxRadius).coerceAtLeast(1f)
                    val path = Path().apply {
                        addOval(Rect(center = center, radius = radius))
                    }
                    clipPath(path, clipOp = ClipOp.Difference) {
                        drawImage(bmp)
                    }
                }
            }
        }
    }
}
