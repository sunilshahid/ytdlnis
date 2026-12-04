package com.deniscerri.ytdl.ui.compose.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.deniscerri.ytdl.ui.compose.play.audio.AudioPlayerScreen

/**
 * Root Compose shell hosting persistent edge-to-edge tab content, wide-screen navigation rail,
 * floating Liquid Glass Orion pill with scroll-driven hide/reveal, MiniPlayer, and Incognito banner.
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
    playerAnimationsActive: Boolean = true,
    dockController: MainNavDockController = rememberMainNavDockController(),
    content: @Composable () -> Unit,
) {
    LaunchedEffect(selectedTabId, showBottomBar) {
        if (showBottomBar) {
            dockController.showImmediately()
        }
    }

    BackHandler(enabled = isPlayerExpanded) {
        onClosePlayer()
    }

    val playerBoundsTransform = remember {
        BoundsTransform { _, _ ->
            spring(
                dampingRatio = 0.78f,
                stiffness = 380f,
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
                                Column(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .windowInsetsPadding(WindowInsets.navigationBars)
                                        .graphicsLayer {
                                            translationY = if (showBottomBar) dockController.offsetPx else 0f
                                        },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    AnimatedVisibility(
                                        visible = !isPlayerExpanded,
                                        enter = fadeIn(tween(180)),
                                        exit = fadeOut(tween(120)),
                                    ) {
                                        MiniPlayer(
                                            allowed = miniPlayerAllowed,
                                            onOpenPlayer = onOpenPlayer,
                                            sharedTransitionScope = this@SharedTransitionLayout,
                                            animatedVisibilityScope = this,
                                            boundsTransform = playerBoundsTransform,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp)
                                                .padding(bottom = if (showBottomBar) 4.dp else 8.dp),
                                        )
                                    }

                                    AnimatedVisibility(
                                        visible = showBottomBar && !isPlayerExpanded,
                                        enter = fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) +
                                            slideInVertically(
                                                animationSpec = spring(
                                                    dampingRatio = Spring.DampingRatioLowBouncy,
                                                    stiffness = Spring.StiffnessMediumLow,
                                                )
                                            ) { it },
                                        exit = fadeOut(tween(120)) + slideOutVertically(tween(140)) { it },
                                    ) {
                                        MainBottomBar(
                                            tabs = tabs,
                                            selectedId = selectedTabId,
                                            onSelect = onSelectTab,
                                            onReselect = onReselectTab,
                                            visible = true,
                                            modifier = Modifier
                                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                                .graphicsLayer {
                                                    alpha = (1f - dockController.hiddenFraction * 0.9f).coerceIn(0f, 1f)
                                                },
                                        )
                                    }
                                }
                            } else {
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = !isPlayerExpanded,
                                    enter = fadeIn(tween(180)),
                                    exit = fadeOut(tween(120)),
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .windowInsetsPadding(WindowInsets.navigationBars)
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                ) {
                                    MiniPlayer(
                                        allowed = miniPlayerAllowed,
                                        onOpenPlayer = onOpenPlayer,
                                        sharedTransitionScope = this@SharedTransitionLayout,
                                        animatedVisibilityScope = this,
                                        boundsTransform = playerBoundsTransform,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Full-screen in-Activity Audio Player morphing smoothly from/to the MiniPlayer artwork
            AnimatedVisibility(
                visible = isPlayerExpanded,
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(170)),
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
        }
    }
}
