package com.deniscerri.ytdl.ui.compose.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.settings.GlassIconButton
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.ui.compose.theme.TopHeaderStyle

/**
 * Returns the segmented Material 3 Expressive card shape matching Settings and Logs,
 * scaled live by the user's [CornerRoundness] customization preset.
 */
fun segmentedItemShape(index: Int, count: Int): RoundedCornerShape {
    val roundness = ThemeController.config.value.uiStyle.cornerRoundness
    val outer = roundness.outerDp.dp
    val inner = roundness.innerDp.dp
    val isFirst = index == 0
    val isLast = index >= count - 1
    return RoundedCornerShape(
        topStart = if (isFirst) outer else inner,
        topEnd = if (isFirst) outer else inner,
        bottomStart = if (isLast) outer else inner,
        bottomEnd = if (isLast) outer else inner,
    )
}

/**
 * Top padding required for scrollable content placed beneath [SettingsStyleTopBar] inside a Box.
 */
@Composable
fun rememberGradientHeaderTopPadding(): Dp {
    return WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 72.dp
}

/**
 * Reusable Settings-style smooth vertical gradient top bar with Liquid Glass icon buttons and
 * expandable rounded search pill (`RoundedCornerShape(24.dp)`).
 *
 * - Pass `onBack = null` on root bottom-navigation tabs so no Back button is shown.
 * - Pass `isSearchAllowed = false` on screens without search so no Search button is added.
 */
@Composable
fun SettingsStyleTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    @DrawableRes navigationIconRes: Int = R.drawable.ic_back,
    navigationContentDescription: String? = null,
    isSearchAllowed: Boolean = false,
    isSearchActive: Boolean = false,
    searchQuery: String = "",
    searchHint: String = stringResource(R.string.search),
    onSearchActiveChange: (Boolean) -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    surfaceColor: Color = MaterialTheme.colorScheme.surface,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val uiStyle = config.uiStyle
    val focusRequester = remember { FocusRequester() }
    val paletteGlow = MaterialTheme.colorScheme.primary
    val resolvedNavIconRes = if (navigationIconRes == R.drawable.ic_back) {
        uiStyle.backArrowStyle.iconRes
    } else {
        navigationIconRes
    }

    LaunchedEffect(isSearchActive) {
        if (isSearchActive) {
            focusRequester.requestFocus()
        }
    }

    val headerBackdropMod = when {
        surfaceColor.alpha <= 0f -> Modifier
        uiStyle.topHeaderStyle == TopHeaderStyle.SOLID_CLEAN -> Modifier.background(surfaceColor)
        uiStyle.topHeaderStyle == TopHeaderStyle.FLOATING_PILL -> Modifier.background(
            Brush.verticalGradient(
                0.00f to surfaceColor.copy(alpha = 0.88f),
                0.65f to surfaceColor.copy(alpha = 0.45f),
                1.00f to Color.Transparent,
            )
        )
        else -> Modifier.background(
            Brush.verticalGradient(
                0.00f to surfaceColor,
                0.58f to surfaceColor,
                0.82f to surfaceColor.copy(alpha = surfaceColor.alpha * 0.82f),
                1.00f to surfaceColor.copy(alpha = 0.00f),
            )
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(headerBackdropMod)
            .statusBarsPadding()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .padding(bottom = if (uiStyle.topHeaderStyle == TopHeaderStyle.SOLID_CLEAN) 6.dp else 14.dp),
    ) {
        if (isSearchAllowed && isSearchActive) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassIconButton(
                    onClick = { onSearchActiveChange(false) },
                    glowColor = paletteGlow,
                ) {
                    Icon(
                        painter = painterResource(uiStyle.backArrowStyle.iconRes),
                        contentDescription = stringResource(R.string.back),
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }

                Spacer(Modifier.width(10.dp))

                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_search),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = onSearchQueryChange,
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(focusRequester),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            decorationBox = { innerTextField ->
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = searchHint,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                innerTextField()
                            },
                        )
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { onSearchQueryChange("") },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.baseline_close_24),
                                    contentDescription = stringResource(R.string.clear),
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    GlassIconButton(
                        onClick = onBack,
                        glowColor = paletteGlow,
                    ) {
                        Icon(
                            painter = painterResource(resolvedNavIconRes),
                            contentDescription = navigationContentDescription ?: stringResource(R.string.back),
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                } else {
                    Spacer(Modifier.width(4.dp))
                }

                AnimatedContent(
                    targetState = title,
                    transitionSpec = {
                        if (config.reduceMotion) {
                            fadeIn(snap()) togetherWith fadeOut(snap())
                        } else {
                            (fadeIn(animationSpec = tween(220, delayMillis = 40)) +
                                slideInVertically(animationSpec = tween(240)) { it / 3 })
                                .togetherWith(
                                    fadeOut(animationSpec = tween(180)) +
                                        slideOutVertically(animationSpec = tween(180)) { -it / 3 }
                                )
                        }
                    },
                    modifier = Modifier.weight(1f),
                    label = "TopBarTitleTransition",
                ) { targetTitle ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = targetTitle,
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp,
                                letterSpacing = (-0.2).sp,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                if (isSearchAllowed) {
                    Spacer(Modifier.width(8.dp))
                    GlassIconButton(
                        onClick = { onSearchActiveChange(true) },
                        glowColor = paletteGlow,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_search),
                            contentDescription = stringResource(R.string.search),
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                actions()
            }
        }
    }
}

/**
 * Convenience wrapper around [GlassIconButton] for top-bar trailing actions (`+`, `⋮`, etc.).
 */
@Composable
fun GlassActionButton(
    @DrawableRes iconRes: Int,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconTint: Color = MaterialTheme.colorScheme.primary,
) {
    GlassIconButton(
        onClick = onClick,
        glowColor = MaterialTheme.colorScheme.primary,
        modifier = modifier,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            modifier = Modifier.size(20.dp),
            tint = iconTint,
        )
    }
}
