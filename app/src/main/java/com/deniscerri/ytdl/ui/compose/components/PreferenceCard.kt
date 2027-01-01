package com.deniscerri.ytdl.ui.compose.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.ui.compose.theme.CardSurfaceStyle
import com.deniscerri.ytdl.ui.compose.theme.IconThemeStyle
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R

/**
 * CompositionLocal indicating whether a preference row is rendered inside a connected
 * SettingsGroup card container.
 */
val LocalInSettingsGroup = compositionLocalOf { false }

/**
 * The M3 preference row used by Settings, Lyrics settings and More.
 *
 * Mirrors `res/layout/preference.xml` exactly: 20 dp corners, `colorSurfaceContainer` fill,
 * 1 dp `colorOutlineVariant` stroke, a 42 dp circular icon badge, a 16 sp medium
 * title, a 13 sp summary, interactive tactile press bounce, and trailing slot for a switch/chevron.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PreferenceCard(
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    @DrawableRes iconRes: Int? = null,
    badgeColor: Color? = null,
    iconTint: Color? = null,
    showChevron: Boolean = false,
    @Suppress("UNUSED_PARAMETER") showDivider: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val isCompact = config.compact
    val reduceMotion = config.reduceMotion
    val uiStyle = config.uiStyle
    val inGroup = LocalInSettingsGroup.current

    val isSegmentedInGroup = inGroup && uiStyle.cardSurfaceStyle == CardSurfaceStyle.SEGMENTED_M3E
    val isOutlined = uiStyle.cardSurfaceStyle == CardSurfaceStyle.OUTLINED_MINIMAL
    val shape = if (isSegmentedInGroup) {
        RoundedCornerShape(uiStyle.cornerRoundness.innerDp.dp)
    } else {
        RoundedCornerShape(uiStyle.cornerRoundness.standaloneDp.dp)
    }
    val cardBg = if (isOutlined) {
        MaterialTheme.colorScheme.surface
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val border = when {
        isOutlined -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f))
        inGroup && uiStyle.cardSurfaceStyle == CardSurfaceStyle.FLOATING_CARDS ->
            BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f))
        inGroup -> null
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }
    val interactionSource = remember { MutableInteractionSource() }
    val isInteractive = onClick != null || onLongClick != null

    val actualTrailing: (@Composable () -> Unit)? = trailing ?: if (showChevron) {
        {
            Icon(
                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                contentDescription = null,
                modifier = Modifier
                    .size(20.dp)
                    .alpha(0.6f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else null

    val outer = if (inGroup) {
        modifier
            .fillMaxWidth()
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion, enabled = isInteractive)
    } else {
        modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.5.dp)
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion, enabled = isInteractive)
    }

    val content: @Composable () -> Unit = {
        PreferenceCardContent(
            title = title,
            summary = summary,
            iconRes = iconRes,
            badgeColor = badgeColor,
            iconTint = iconTint,
            iconTheme = uiStyle.iconTheme,
            trailing = actualTrailing,
            isCompact = isCompact,
        )
    }

    if (inGroup) {
        Surface(
            modifier = outer
                .clip(shape)
                .then(
                    if (onClick != null || onLongClick != null) {
                        Modifier.combinedClickable(
                            interactionSource = interactionSource,
                            indication = ripple(),
                            onClick = { onClick?.invoke() },
                            onLongClick = onLongClick
                        )
                    } else Modifier
                ),
            shape = shape,
            color = cardBg,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = border,
            content = content,
        )
    } else if (onLongClick != null) {
        Surface(
            modifier = outer
                .clip(shape)
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = ripple(),
                    onClick = { onClick?.invoke() },
                    onLongClick = onLongClick
                ),
            shape = shape,
            color = cardBg,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = border,
            content = content,
        )
    } else if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = outer,
            shape = shape,
            color = cardBg,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = border,
            interactionSource = interactionSource,
            content = content,
        )
    } else {
        Surface(
            modifier = outer,
            shape = shape,
            color = cardBg,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = border,
            content = content,
        )
    }
}

@Composable
private fun PreferenceCardContent(
    title: String,
    summary: String?,
    @DrawableRes iconRes: Int?,
    badgeColor: Color?,
    iconTint: Color?,
    iconTheme: IconThemeStyle,
    trailing: (@Composable () -> Unit)?,
    isCompact: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = if (isCompact) 52.dp else 64.dp)
            .padding(
                start = 16.dp,
                top = if (isCompact) 6.dp else 11.dp,
                end = 16.dp,
                bottom = if (isCompact) 6.dp else 11.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (iconRes != null) {
            IconBadge(
                iconRes = iconRes,
                explicitBadgeColor = badgeColor,
                explicitIconTint = iconTint,
                iconTheme = iconTheme,
            )
            Spacer(Modifier.width(if (iconTheme == IconThemeStyle.CLEAN_MONOCHROME) 14.dp else 16.dp))
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
        ) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.SansSerif,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!summary.isNullOrBlank()) {
                Text(
                    text = summary,
                    modifier = Modifier.padding(top = 2.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        trailing?.invoke()
    }
}

private val PASTEL_BADGE_HUES = listOf(
    Color(0xFF38BDF8), // Sky
    Color(0xFF34D399), // Mint
    Color(0xFFA78BFA), // Violet
    Color(0xFFF472B6), // Rose
    Color(0xFFFBBF24), // Amber
    Color(0xFFFB923C), // Coral
)

@Composable
private fun IconBadge(
    @DrawableRes iconRes: Int,
    explicitBadgeColor: Color?,
    explicitIconTint: Color?,
    iconTheme: IconThemeStyle,
) {
    val cs = MaterialTheme.colorScheme
    when (iconTheme) {
        IconThemeStyle.CLEAN_MONOCHROME -> {
            Box(
                modifier = Modifier.size(30.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = explicitIconTint ?: cs.onSurface.copy(alpha = 0.85f),
                )
            }
        }
        IconThemeStyle.ACCENT_TINTED -> {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .border(1.dp, cs.primary.copy(alpha = 0.34f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = explicitIconTint ?: cs.primary,
                )
            }
        }
        IconThemeStyle.COLORFUL_BADGES -> {
            val hue = PASTEL_BADGE_HUES[(iconRes.hashCode() and 0x7FFFFFFF) % PASTEL_BADGE_HUES.size]
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(explicitBadgeColor ?: hue.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = explicitIconTint ?: hue,
                )
            }
        }
        IconThemeStyle.TONAL_PILL -> {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(explicitBadgeColor ?: cs.primaryContainer.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = explicitIconTint ?: cs.primary,
                )
            }
        }
    }
}
