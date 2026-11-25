package com.deniscerri.ytdl.ui.compose.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val InstantMotion = object : MotionScheme {
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = snap()
}

/**
 * Root Material 3 Expressive theme for every Compose screen.
 *
 * Driven dynamically by [ThemeController] and [PaletteEngine], providing live palette,
 * motion scheme, and theme mode switching without activity recreation flash.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun YtdlnisTheme(
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val systemDark = isSystemInDarkTheme()
    val dark = when (config.mode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        else -> true
    }
    val colorScheme = remember(context, config, dark) { resolveScheme(context, config, dark) }
    val motionScheme = remember(config.reduceMotion) {
        if (config.reduceMotion) InstantMotion else MotionScheme.expressive()
    }

    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = motionScheme,
        typography = YtdlTypography,
        shapes = YtdlShapes,
    ) {
        CompositionLocalProvider(LocalContentColor provides colorScheme.onSurface) {
            content()
        }
    }
}

@Composable
fun YtdlTheme(
    content: @Composable () -> Unit,
) = YtdlnisTheme(content = content)
