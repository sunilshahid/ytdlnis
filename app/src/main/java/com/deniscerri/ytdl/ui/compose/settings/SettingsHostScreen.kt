package com.deniscerri.ytdl.ui.compose.settings

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.SearchSettingsItem
import com.deniscerri.ytdl.ui.compose.components.EmptyState
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil

/**
 * Apple Liquid Glass circular icon button with Material 3 Expressive spring press morph,
 * diagonal specular rim highlight, and ambient palette glow.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    glowColor: Color = MaterialTheme.colorScheme.primary,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.90f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "glassScale",
    )

    val cs = MaterialTheme.colorScheme
    val isDark = cs.surface.luminance() < 0.5f

    val rimBrush = remember(isDark, glowColor) {
        Brush.linearGradient(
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
    }

    val glassFillBrush = remember(isDark, glowColor, cs) {
        Brush.verticalGradient(
            if (isDark) {
                listOf(
                    cs.surfaceContainerHighest.copy(alpha = 0.80f),
                    cs.surfaceContainer.copy(alpha = 0.65f),
                    cs.primaryContainer.copy(alpha = 0.40f),
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.94f),
                    cs.surfaceContainerLowest.copy(alpha = 0.80f),
                    cs.primaryContainer.copy(alpha = 0.65f),
                )
            }
        )
    }

    val glowBrush = remember(isDark, glowColor) {
        Brush.radialGradient(
            0.00f to glowColor.copy(alpha = if (isDark) 0.30f else 0.18f),
            0.60f to glowColor.copy(alpha = if (isDark) 0.10f else 0.06f),
            1.00f to Color.Transparent,
        )
    }

    Box(
        modifier = modifier.size(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Ambient palette glow ring around the glass button
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(brush = glowBrush, shape = CircleShape)
        )

        Box(
            modifier = Modifier
                .size(42.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .shadow(
                    elevation = if (isDark) 8.dp else 5.dp,
                    shape = CircleShape,
                    ambientColor = glowColor.copy(alpha = if (isDark) 0.28f else 0.22f),
                    spotColor = Color.Black.copy(alpha = if (isDark) 0.34f else 0.12f),
                )
                .clip(CircleShape)
                .background(glassFillBrush)
                .border(width = 1.15.dp, brush = rimBrush, shape = CircleShape)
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

/**
 * Modern Material 3 Expressive shell host for Settings.
 * Renders full-bleed scrollable content beneath a smooth top-solid to bottom-translucent
 * gradient header with Liquid Glass Back & Search buttons and animated title transitions.
 */
@Composable
fun SettingsHostScreen(
    title: String,
    isSearchAllowed: Boolean,
    isSearchActive: Boolean,
    searchQuery: String,
    searchResults: List<SearchSettingsItem>,
    onSearchActiveChange: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSearchResultClick: (SearchSettingsItem) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val focusRequester = remember { FocusRequester() }
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val surfaceColor = MaterialTheme.colorScheme.surface
    val paletteGlow = MaterialTheme.colorScheme.primary

    LaunchedEffect(isSearchActive) {
        if (isSearchActive) {
            focusRequester.requestFocus()
        }
    }

    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(surfaceColor)
        ) {
        // Layer 0: Scrollable Settings content flows edge-to-edge behind the gradient top bar
        Box(modifier = Modifier.fillMaxSize()) {
            content()
        }

        // Layer 1: Dimmed backdrop when search is active
        AnimatedVisibility(
            visible = isSearchActive,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        onSearchActiveChange(false)
                    }
            )
        }

        // Layer 2: Search results (shown only when user types something)
        if (isSearchActive && searchQuery.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = statusBarTop + 82.dp)
            ) {
                if (searchResults.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp)
                    ) {
                        EmptyState(
                            title = stringResource(R.string.no_settings_found),
                            message = stringResource(R.string.no_settings_found_summary),
                            iconRes = R.drawable.ic_search,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(searchResults) { item ->
                            Surface(
                                onClick = {
                                    HapticUtil.performTabSelect(context, view)
                                    onSearchResultClick(item)
                                },
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        if (!item.groupTitle.isNullOrBlank()) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                                modifier = Modifier.padding(bottom = 4.dp)
                                            ) {
                                                Text(
                                                    text = item.groupTitle,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (!item.summary.isNullOrBlank()) {
                                            Text(
                                                text = item.summary,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(top = 2.dp)
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Icon(
                                        painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Layer 3: Smooth Top-Solid to Bottom-Translucent Gradient Header with Liquid Glass Buttons
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        0.00f to surfaceColor,
                        0.58f to surfaceColor,
                        0.82f to surfaceColor.copy(alpha = 0.82f),
                        1.00f to surfaceColor.copy(alpha = 0.00f),
                    )
                )
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .padding(bottom = 18.dp)
        ) {
            if (isSearchActive) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassIconButton(
                        onClick = { onSearchActiveChange(false) },
                        glowColor = paletteGlow,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_back),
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
                            .height(46.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_search),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary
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
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                decorationBox = { innerTextField ->
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.search_settings_hint),
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        )
                                    }
                                    innerTextField()
                                }
                            )
                            if (searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { onSearchQueryChange("") },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.baseline_close_24),
                                        contentDescription = stringResource(R.string.clear),
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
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
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassIconButton(
                        onClick = onBackClick,
                        glowColor = paletteGlow,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_back),
                            contentDescription = stringResource(R.string.back),
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }

                    Spacer(Modifier.width(12.dp))

                    AnimatedContent(
                        targetState = title.ifBlank { stringResource(R.string.settings) },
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
                        label = "SettingsTitleTransition"
                    ) { targetTitle ->
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = targetTitle,
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 20.sp,
                                    letterSpacing = (-0.2).sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val subtitle = getSettingsSubtitle(targetTitle, context)
                            if (subtitle.isNotEmpty()) {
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
                }
            }
        }
    }
    }
}

private fun getSettingsSubtitle(title: String, context: Context): String {
    val res = context.resources
    return when (title) {
        res.getString(R.string.settings), "" -> "Preferences & controls"
        res.getString(R.string.appearance), res.getString(R.string.look_and_feel) -> res.getString(R.string.look_and_feel_summary)
        res.getString(R.string.general) -> "Language, search and clipboard"
        res.getString(R.string.downloads) -> "Concurrent downloads and rate limit"
        res.getString(R.string.player) -> "Device files, lyrics and playback"
        res.getString(R.string.directories) -> "Directories and file templates"
        res.getString(R.string.temporary_files) -> "Cache and temporary storage"
        res.getString(R.string.processing) -> "SponsorBlock, subtitles and chapters"
        res.getString(R.string.updating) -> "App updates and channel"
        res.getString(R.string.update_app) -> "Release channel and versions"
        res.getString(R.string.changelog) -> "Version history and notes"
        res.getString(R.string.packages) -> "Runtime tools and plugins"
        res.getString(R.string.advanced) -> "PO Token and custom arguments"
        res.getString(R.string.player_client) -> "YouTube client priority"
        res.getString(R.string.generate_potokens) -> "Visitor data and session tokens"
        res.getString(R.string.update_ytdl) -> "Channel and engine updates"
        res.getString(R.string.backup_restore) -> "Export, import and auto backup"
        res.getString(R.string.about) -> "Version, translators and community"
        else -> ""
    }
}
