package com.deniscerri.ytdl.ui.compose.settings

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.staticCompositionLocalOf

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSettingsSharedTransitionScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

val LocalSettingsAnimatedVisibilityScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }
