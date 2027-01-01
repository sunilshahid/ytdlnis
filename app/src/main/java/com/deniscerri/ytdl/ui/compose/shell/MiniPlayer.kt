package com.deniscerri.ytdl.ui.compose.shell

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.theme.MiniPlayerStyle
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.playback.PlaybackLauncher
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackSource
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.util.PlaybackColors
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private data class MiniPlayerChromeState(
    val item: PlaybackItem? = null,
    val playing: Boolean = false,
)

/**
 * Jetpack Compose Mini-Player.
 *
 * - Isolates position ticks to [MiniPlayerProgressBar] so the card never recomposes every 500 ms.
 * - Uses a single [AnimatedVisibility] shared with [SharedTransitionScope] so the 48.dp artwork
 *   flies smoothly with spring physics into the full [AudioPlayerScreen] artwork card and back.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun MiniPlayer(
    modifier: Modifier = Modifier,
    allowed: Boolean = true,
    isPlayerExpanded: Boolean = false,
    onOpenPlayer: (() -> Unit)? = null,
    sharedTransitionScope: SharedTransitionScope? = null,
    boundsTransform: BoundsTransform? = null,
) {
    val context = LocalContext.current
    val chromeFlow = remember {
        PlaybackController.state
            .map { MiniPlayerChromeState(item = it.currentItem, playing = it.playing) }
            .distinctUntilChanged()
    }
    val chrome by chromeFlow.collectAsState(
        initial = PlaybackController.state.value.let { MiniPlayerChromeState(it.currentItem, it.playing) }
    )
    val item = chrome.item
    val prefs = remember(context) { PreferenceManager.getDefaultSharedPreferences(context) }
    val isDismissed = prefs.getBoolean("playback_dismissed", false)
    val hasActiveAudio = item != null &&
        allowed &&
        item.type != PlaybackType.VIDEO &&
        (!isDismissed || chrome.playing)

    val visible = hasActiveAudio && !isPlayerExpanded

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(220)) + slideInVertically(tween(240)) { it / 2 },
        exit = fadeOut(tween(180)) + slideOutVertically(tween(200)) { it / 2 },
        modifier = modifier
    ) {
        if (item != null) {
            MiniPlayerCard(
                item = item,
                isPlaying = chrome.playing,
                context = context,
                onOpenPlayer = onOpenPlayer ?: { PlaybackLauncher.openPlayer(context) },
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = this,
                boundsTransform = boundsTransform,
            )
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun MiniPlayerCard(
    item: PlaybackItem,
    isPlaying: Boolean,
    context: Context,
    onOpenPlayer: () -> Unit,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    boundsTransform: BoundsTransform? = null,
    modifier: Modifier = Modifier,
) {
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    val onPrimaryContainer = MaterialTheme.colorScheme.onPrimaryContainer
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    val glowColorInt by produceState<Int?>(initialValue = null, key1 = item.mediaId) {
        value = PlaybackColors.artworkGlowColor(context, item)
    }

    val cardBg = remember(glowColorInt, surfaceColor) {
        if (glowColorInt != null) {
            Color(ColorUtils.blendARGB(glowColorInt!!, surfaceColor.toArgb(), 0.72f))
        } else {
            surfaceColor
        }
    }

    val playBg = remember(glowColorInt, primaryContainer) {
        if (glowColorInt != null) {
            Color(ColorUtils.blendARGB(glowColorInt!!, android.graphics.Color.WHITE, 0.32f))
        } else {
            primaryContainer
        }
    }

    val onPlayIcon = remember(glowColorInt, playBg, onPrimaryContainer) {
        if (glowColorInt != null) {
            if (ColorUtils.calculateLuminance(playBg.toArgb()) > 0.45) Color.Black else Color.White
        } else {
            onPrimaryContainer
        }
    }

    val iconTint = remember(glowColorInt, cardBg, onSurfaceVariant) {
        if (glowColorInt != null) {
            val isDarkCard = ColorUtils.calculateLuminance(cardBg.toArgb()) < 0.45
            val targetColor = if (isDarkCard) android.graphics.Color.WHITE else android.graphics.Color.parseColor("#1E1A29")
            Color(ColorUtils.blendARGB(glowColorInt!!, targetColor, 0.78f))
        } else {
            onSurfaceVariant
        }
    }

    val source = when (item.source) {
        PlaybackSource.YOUTUBE -> stringResource(R.string.youtube)
        PlaybackSource.DOWNLOAD -> stringResource(R.string.downloads)
        PlaybackSource.LOCAL -> null
    }
    val type = stringResource(
        if (item.type == PlaybackType.VIDEO) R.string.video else R.string.audio
    )
    val subtitle = remember(item.artist, source, type) {
        listOfNotNull(
            item.artist?.takeIf { it.isNotBlank() },
            source,
            type
        ).joinToString(" · ")
    }

    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    val miniStyle = themeConfig.uiStyle.miniPlayerStyle
    val artShape = remember(miniStyle) {
        when (miniStyle) {
            MiniPlayerStyle.COMPACT_CAPSULE -> CircleShape
            MiniPlayerStyle.DOCKED_BAR -> RoundedCornerShape(8.dp)
            MiniPlayerStyle.FLOATING_PILL -> RoundedCornerShape(12.dp)
        }
    }
    val sharedArtModifier = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            if (boundsTransform != null) {
                Modifier.sharedElement(
                    sharedContentState = rememberSharedContentState(key = "player_artwork"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = boundsTransform,
                    clipInOverlayDuringTransition = OverlayClip(artShape),
                )
            } else {
                Modifier.sharedElement(
                    sharedContentState = rememberSharedContentState(key = "player_artwork"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    clipInOverlayDuringTransition = OverlayClip(artShape),
                )
            }
        }
    } else Modifier

    val cardShape = when (miniStyle) {
        MiniPlayerStyle.COMPACT_CAPSULE -> CircleShape
        MiniPlayerStyle.DOCKED_BAR -> RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
        MiniPlayerStyle.FLOATING_PILL -> RoundedCornerShape(themeConfig.uiStyle.cornerRoundness.standaloneDp.dp)
    }
    val cardPaddingH = if (miniStyle == MiniPlayerStyle.DOCKED_BAR) 0.dp else 12.dp
    val cardPaddingV = if (miniStyle == MiniPlayerStyle.DOCKED_BAR) 0.dp else 6.dp

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = cardPaddingH, vertical = cardPaddingV)
            .clickable(onClick = onOpenPlayer),
        shape = cardShape,
        colors = CardDefaults.cardColors(containerColor = cardBg),
        elevation = CardDefaults.cardElevation(defaultElevation = if (miniStyle == MiniPlayerStyle.DOCKED_BAR) 2.dp else 6.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 8.dp, end = 10.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Square-rounded Artwork (shared element anchor for springy Full Player morph)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .then(sharedArtModifier)
                        .clip(artShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    PicassoImage(
                        url = item.artworkUri?.takeIf { it.isNotBlank() } ?: item.localUri,
                        contentDescription = stringResource(R.string.now_playing),
                        placeholderRes = if (item.type == PlaybackType.VIDEO) R.drawable.ic_video else R.drawable.ic_music,
                        placeholderIconSize = 22.dp,
                        fallbackUri = item.localUri,
                        modifier = Modifier.size(48.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                // Title & Subtitle metadata
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 6.dp)
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }

                // Expressive Play/Pause pill button
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(playBg)
                        .clickable {
                            val player = PlaybackController.player()
                            if (player == null || player.mediaItemCount == 0) {
                                PlaybackController.resume()
                            } else {
                                PlaybackController.togglePlayPause()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(
                            if (isPlaying) R.drawable.ic_lyrics_pause else R.drawable.ic_lyrics_play
                        ),
                        contentDescription = stringResource(if (isPlaying) R.string.pause else R.string.play),
                        tint = onPlayIcon,
                        modifier = Modifier.size(24.dp)
                    )
                }

                // Next Track Button
                IconButton(
                    onClick = { PlaybackController.next() },
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_skip_next),
                        contentDescription = stringResource(R.string.next),
                        tint = iconTint,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // Close / Dismiss Button
                IconButton(
                    onClick = { PlaybackController.stop(dismissed = true) },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_cancel),
                        contentDescription = stringResource(R.string.close),
                        tint = iconTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Isolated leaf progress bar — only this 2.5dp strip updates on position ticks
            MiniPlayerProgressBar(color = playBg)
        }
    }
}

@Composable
private fun MiniPlayerProgressBar(color: Color) {
    val progressFlow = remember {
        PlaybackController.state
            .map { state ->
                if (state.durationMs > 0L) {
                    (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
                } else {
                    -1f
                }
            }
            .distinctUntilChanged()
    }
    val progress by progressFlow.collectAsState(initial = -1f)
    if (progress >= 0f) {
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp),
            color = color,
            trackColor = Color.Transparent
        )
    }
}
