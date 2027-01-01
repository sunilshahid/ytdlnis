package com.deniscerri.ytdl.ui.compose.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.ui.compose.theme.DockStyle
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.ui.compose.play.InAppLyricsOverlay
import com.deniscerri.ytdl.ui.compose.play.audio.AudioPlayerScreen

/**
 * Root Compose shell hosting persistent edge-to-edge tab content, wide-screen navigation rail,
 * floating Liquid Glass Orion pill with scroll-driven hide/reveal, MiniPlayer, Incognito banner,
 * spring-morphing Full Audio Player, and smooth slide-up/down in-tree Lyrics Overlay.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun MainShellScreen(
    tabs: List<ShellNavTab>,
    selectedTabId: Int,
    onSelectTab: (Int) -> Unit,
    onReselectTab: (Int) -> Unit,
    isIncognito: Boolean,
    showBottomBar: Boolean,
    miniPlayerAllowed: Boolean,
    onIncognitoDisabled: () -> Unit,
    onOpenPlayer: () -> Unit,
    isPlayerExpanded: Boolean = false,
    onClosePlayer: () -> Unit = {},
    onOpenLyrics: () -> Unit = {},
    isLyricsOpen: Boolean = false,
    onCloseLyrics: () -> Unit = {},
    onOpenLyricsSettings: (LyricsDocument?) -> Unit = {},
    playerAnimationsActive: Boolean = true,
    lyricsAnimationsActive: Boolean = true,
    dockController: MainNavDockController = rememberMainNavDockController(),
    content: @Composable () -> Unit,
) {
    LaunchedEffect(selectedTabId, showBottomBar) {
        if (showBottomBar) {
            dockController.showImmediately()
        }
    }

    // Layered back handling: Lyrics closes first, then AudioPlayer collapses back to MiniPlayer
    BackHandler(enabled = isPlayerExpanded && !isLyricsOpen) {
        onClosePlayer()
    }
    BackHandler(enabled = isLyricsOpen) {
        onCloseLyrics()
    }

    // Expressive spring curve for the 48dp MiniPlayer artwork <-> large Full Player artwork flight
    val playerBoundsTransform = remember {
        BoundsTransform { _, _ ->
            spring(
                dampingRatio = 0.74f,
                stiffness = 340f,
            )
        }
    }

    SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isWideScreen = maxWidth >= 600.dp

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Row(modifier = Modifier.fillMaxSize()) {
                    if (isWideScreen) {
                        MainNavigationRail(
                            tabs = tabs,
                            selectedId = selectedTabId,
                            onSelect = onSelectTab,
                            onReselect = onReselectTab,
                            visible = showBottomBar && !isPlayerExpanded,
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                    ) {
                        IncognitoBanner(
                            isIncognito = isIncognito,
                            onIncognitoDisabled = onIncognitoDisabled,
                        )

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .clipToBounds()
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .nestedScroll(dockController.nestedScrollConnection)
                            ) {
                                content()
                            }

                            if (!isWideScreen) {
                                val density = LocalDensity.current
                                val defaultNavHeightPx = remember(density) { with(density) { 80.dp.roundToPx() } }
                                var measuredBottomBarHeightPx by remember { mutableIntStateOf(defaultNavHeightPx) }

                                // Keep MiniPlayer decoupled from MainBottomBar with real layout coordinates (no
                                // graphicsLayer translationY) so it NEVER clips at the bottom edge on scroll and
                                // SharedTransitionLayout always launches/lands the artwork morph with pixel accuracy.
                                val effectiveBarHeightPx = if (measuredBottomBarHeightPx > 0) measuredBottomBarHeightPx else defaultNavHeightPx
                                val miniBottomClearanceDp = if (showBottomBar) {
                                    with(density) {
                                        (effectiveBarHeightPx * (1f - dockController.hiddenFraction)).toDp()
                                    }.coerceAtLeast(8.dp)
                                } else {
                                    8.dp
                                }

                                // Bottom navigation pill: independent overlay so expanding Full Player never
                                // collapses/shifts MiniPlayer's layout bounds mid-transition.
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = showBottomBar,
                                    enter = fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) +
                                        slideInVertically(
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioLowBouncy,
                                                stiffness = Spring.StiffnessMediumLow,
                                            )
                                        ) { it },
                                    exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { it },
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .windowInsetsPadding(WindowInsets.navigationBars)
                                        .onSizeChanged { size ->
                                            if (size.height > 0) measuredBottomBarHeightPx = size.height
                                        }
                                        .graphicsLayer {
                                            translationY = dockController.offsetPx
                                            alpha = (1f - dockController.hiddenFraction * 0.9f).coerceIn(0f, 1f)
                                        },
                                ) {
                                    val themeCfg by ThemeController.config.collectAsStateWithLifecycle()
                                    val isClassicBar = themeCfg.uiStyle.dockStyle == DockStyle.CLASSIC_EDGE_TO_EDGE
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        MainBottomBar(
                                            tabs = tabs,
                                            selectedId = selectedTabId,
                                            onSelect = onSelectTab,
                                            onReselect = onReselectTab,
                                            visible = true,
                                            modifier = if (isClassicBar) {
                                                Modifier.fillMaxWidth()
                                            } else {
                                                Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                                            },
                                        )
                                    }
                                }

                                MiniPlayer(
                                    allowed = miniPlayerAllowed,
                                    isPlayerExpanded = isPlayerExpanded,
                                    onOpenPlayer = onOpenPlayer,
                                    sharedTransitionScope = this@SharedTransitionLayout,
                                    boundsTransform = playerBoundsTransform,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .windowInsetsPadding(WindowInsets.navigationBars)
                                        .padding(horizontal = 10.dp)
                                        .padding(bottom = miniBottomClearanceDp),
                                )
                            } else {
                                MiniPlayer(
                                    allowed = miniPlayerAllowed,
                                    isPlayerExpanded = isPlayerExpanded,
                                    onOpenPlayer = onOpenPlayer,
                                    sharedTransitionScope = this@SharedTransitionLayout,
                                    boundsTransform = playerBoundsTransform,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .windowInsetsPadding(WindowInsets.navigationBars)
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Full-screen in-Activity Audio Player whose artwork morphs with spring physics from/to MiniPlayer
            AnimatedVisibility(
                visible = isPlayerExpanded,
                enter = fadeIn(tween(240)) + slideInVertically(
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 360f),
                    initialOffsetY = { it / 6 },
                ),
                exit = fadeOut(tween(220)) + slideOutVertically(
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                    targetOffsetY = { it / 6 },
                ),
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(10f),
            ) {
                AudioPlayerScreen(
                    onBackClick = onClosePlayer,
                    onOpenLyrics = onOpenLyrics,
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this,
                    boundsTransform = playerBoundsTransform,
                    animationsActive = playerAnimationsActive,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Full-screen in-tree Compose Lyrics overlay with guaranteed 60 FPS open & close slide animations
            AnimatedVisibility(
                visible = isLyricsOpen,
                enter = slideInVertically(
                    animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f),
                    initialOffsetY = { it },
                ) + fadeIn(tween(200)),
                exit = slideOutVertically(
                    animationSpec = tween(250, easing = FastOutSlowInEasing),
                    targetOffsetY = { it },
                ) + fadeOut(tween(180)),
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(20f),
            ) {
                InAppLyricsOverlay(
                    onClose = onCloseLyrics,
                    onOpenSettings = onOpenLyricsSettings,
                    animationsActive = lyricsAnimationsActive,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
