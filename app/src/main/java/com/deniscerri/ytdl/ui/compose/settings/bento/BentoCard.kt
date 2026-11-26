package com.deniscerri.ytdl.ui.compose.settings.bento

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.ui.compose.components.PulsingStatusDot
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.settings.LocalSettingsAnimatedVisibilityScope
import com.deniscerri.ytdl.ui.compose.settings.LocalSettingsSharedTransitionScope
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil

@OptIn(
    ExperimentalFoundationApi::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalSharedTransitionApi::class,
)
@Composable
fun BentoCard(
    spec: BentoCardSpec,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val colors = bentoColors(spec.hue)
    val shape = RoundedCornerShape(28.dp)

    val interactionSource = remember { MutableInteractionSource() }

    val sharedScope = LocalSettingsSharedTransitionScope.current
    val animScope = LocalSettingsAnimatedVisibilityScope.current
    val sharedModifier = if (sharedScope != null && animScope != null) {
        with(sharedScope) {
            Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(key = "bento_${spec.id}"),
                animatedVisibilityScope = animScope,
                resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(
                    contentScale = ContentScale.FillWidth,
                    alignment = Alignment.TopCenter,
                ),
            )
        }
    } else {
        Modifier
    }

    Surface(
        modifier = modifier
            .then(sharedModifier)
            .fillMaxWidth()
            .heightIn(min = spec.minHeight.dp)
            .bouncyPressScale(interactionSource, reduceMotion = config.reduceMotion),
        shape = shape,
        color = colors.container,
        contentColor = colors.onContainer,
    ) {
        Box(
            Modifier
                .clip(shape)
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true),
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onClick()
                    },
                    onLongClick = {
                        HapticUtil.performToggle(context, view)
                        onLongClick()
                    },
                )
        ) {
            RotatingCornerShape(
                shape = spec.shape,
                color = colors.onContainer.copy(alpha = 0.11f),
                size = if (spec.fullWidth && spec.minHeight < 150) 128.dp else 164.dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(34.dp, 34.dp),
            )

            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ScallopedIconBadge(spec.iconRes, spec.shape, colors)
                    Spacer(Modifier.weight(1f))
                    spec.badge?.let { CountPill(it, colors) }
                }
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.height(12.dp))
                Text(
                    text = spec.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                spec.subtitle?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onContainer.copy(alpha = 0.78f),
                    )
                }
                spec.metric?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onContainer.copy(alpha = 0.9f),
                    )
                }
            }

            spec.statusHealthy?.let { healthy ->
                PulsingStatusDot(
                    healthy = healthy,
                    reduceMotion = config.reduceMotion,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 12.dp, bottom = 12.dp),
                )
            }
        }
    }
}
