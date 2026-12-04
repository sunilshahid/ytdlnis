package com.deniscerri.ytdl.ui.compose.shell

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.height
import com.deniscerri.ytdl.ui.compose.components.LiquidGlassSurface
import com.deniscerri.ytdl.util.HapticUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

data class ShellNavTab(
    val id: Int,
    @param:StringRes val labelRes: Int,
    @param:DrawableRes val iconRes: Int,
    val badgeCount: Int = 0,
)

/**
 * Scroll-driven dock visibility controller for the floating navigation pill.
 * Reacts strictly to actual consumed scroll deltas (`consumed.y`) so non-scrollable or short
 * pages never hide the navigation pill.
 */
@Stable
class MainNavDockController(
    private val maxHideOffsetPx: Float,
    private val scope: CoroutineScope,
) {
    private val _offset = Animatable(0f)

    val offsetPx: Float get() = _offset.value
    val hiddenFraction: Float
        get() = if (maxHideOffsetPx > 0f) (_offset.value / maxHideOffsetPx).coerceIn(0f, 1f) else 0f

    fun showImmediately() {
        if (_offset.value == 0f && _offset.targetValue == 0f) return
        scope.launch {
            _offset.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                )
            )
        }
    }

    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            if (maxHideOffsetPx <= 0f) return Offset.Zero
            val dy = consumed.y
            if (abs(dy) > 0.25f) {
                val next = (_offset.value - dy).coerceIn(0f, maxHideOffsetPx)
                scope.launch { _offset.snapTo(next) }
            }
            return Offset.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            val cur = _offset.value
            if (maxHideOffsetPx > 0f && cur > 0.5f && cur < maxHideOffsetPx - 0.5f) {
                val shouldHide = cur > maxHideOffsetPx * 0.42f
                _offset.animateTo(
                    targetValue = if (shouldHide) maxHideOffsetPx else 0f,
                    animationSpec = spring(
                        dampingRatio = if (shouldHide) Spring.DampingRatioNoBouncy else Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    )
                )
            }
            return Velocity.Zero
        }
    }
}

@Composable
fun rememberMainNavDockController(maxHideDistance: Dp = 84.dp): MainNavDockController {
    val maxPx = with(LocalDensity.current) { maxHideDistance.toPx() }
    val scope = rememberCoroutineScope()
    return remember(maxPx, scope) {
        MainNavDockController(maxHideOffsetPx = maxPx, scope = scope)
    }
}

/**
 * Orion-inspired floating Liquid Glass navigation pill.
 * Keeps up to 5 tabs compact: only the active tab expands to show icon + label inside a tinted
 * inner pill with spring physics, while inactive tabs show icons cleanly.
 */
@Composable
fun MainBottomBar(
    tabs: List<ShellNavTab>,
    selectedId: Int,
    onSelect: (Int) -> Unit,
    onReselect: (Int) -> Unit,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!visible || tabs.isEmpty()) return

    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val cs = MaterialTheme.colorScheme
    val isDark = cs.surface.luminance() < 0.5f

    // Track each tab's (leftPx, widthPx, heightPx) inside the Row to drive a single sliding highlight pill
    val tabBounds = remember { mutableStateMapOf<Int, Triple<Float, Float, Float>>() }
    val selectedBounds = tabBounds[selectedId]
    val indicatorX by animateFloatAsState(
        targetValue = selectedBounds?.first ?: 0f,
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 950f),
        label = "navPillSlideX",
    )
    val indicatorWidthPx by animateFloatAsState(
        targetValue = selectedBounds?.second ?: 0f,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 1050f),
        label = "navPillSlideW",
    )
    val indicatorHeightPx = selectedBounds?.third ?: 0f
    val indicatorBg = if (isDark) cs.primary.copy(alpha = 0.24f) else cs.primaryContainer.copy(alpha = 0.88f)
    val indicatorBorder = cs.primary.copy(alpha = if (isDark) 0.45f else 0.35f)

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        LiquidGlassSurface(
            shape = CircleShape,
            glowColor = cs.primary,
            borderWidth = 1.15.dp,
            shadowElevation = if (isDark) 12.dp else 7.dp,
            showAmbientTopGlow = true,
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                // Single gliding pill indicator behind the tab Row
                if (selectedBounds != null && indicatorWidthPx > 1f && indicatorHeightPx > 1f) {
                    Box(
                        modifier = Modifier
                            .graphicsLayer { translationX = indicatorX }
                            .width(with(density) { indicatorWidthPx.toDp() })
                            .height(with(density) { indicatorHeightPx.toDp() })
                            .clip(CircleShape)
                            .background(indicatorBg, CircleShape)
                            .border(width = 0.9.dp, color = indicatorBorder, shape = CircleShape)
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEach { tab ->
                        val selected = tab.id == selectedId
                        val label = stringResource(tab.labelRes)
                        val interactionSource = remember { MutableInteractionSource() }
                        val pressed by interactionSource.collectIsPressedAsState()
                        val pressScale by animateFloatAsState(
                            targetValue = if (pressed) 0.92f else 1f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMedium,
                            ),
                            label = "navPillPress",
                        )

                        val targetContentColor = if (selected) {
                            if (isDark) cs.onSurface else cs.onPrimaryContainer
                        } else {
                            cs.onSurfaceVariant.copy(alpha = 0.88f)
                        }
                        val contentColor by animateColorAsState(
                            targetValue = targetContentColor,
                            animationSpec = tween(durationMillis = 110),
                            label = "navPillContent",
                        )
                        val horizontalPad by animateDpAsState(
                            targetValue = if (selected) 13.dp else 11.dp,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = 1200f,
                            ),
                            label = "navPillPad",
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .onGloballyPositioned { coords ->
                                    val posX = coords.positionInParent().x
                                    val w = coords.size.width.toFloat()
                                    val h = coords.size.height.toFloat()
                                    val cur = tabBounds[tab.id]
                                    if (cur == null || abs(cur.first - posX) > 0.5f || abs(cur.second - w) > 0.5f || abs(cur.third - h) > 0.5f) {
                                        tabBounds[tab.id] = Triple(posX, w, h)
                                    }
                                }
                                .graphicsLayer {
                                    scaleX = pressScale
                                    scaleY = pressScale
                                }
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = interactionSource,
                                    indication = ripple(bounded = true),
                                    role = Role.Tab,
                                    onClick = {
                                        HapticUtil.performTabSelect(context, view)
                                        if (selected) onReselect(tab.id) else onSelect(tab.id)
                                    },
                                )
                                .padding(horizontal = horizontalPad, vertical = 9.dp),
                        ) {
                            Box(contentAlignment = Alignment.TopEnd) {
                                Icon(
                                    painter = painterResource(tab.iconRes),
                                    contentDescription = label,
                                    tint = contentColor,
                                    modifier = Modifier.size(21.dp),
                                )
                                if (tab.badgeCount > 0) {
                                    val badgeText = if (tab.badgeCount > 99) "99+" else tab.badgeCount.toString()
                                    Box(
                                        modifier = Modifier
                                            .offset(x = 6.dp, y = (-4).dp)
                                            .sizeIn(minWidth = 15.dp, minHeight = 15.dp)
                                            .clip(CircleShape)
                                            .background(cs.error)
                                            .padding(horizontal = 3.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = badgeText,
                                            color = cs.onError,
                                            fontSize = 8.5.sp,
                                            lineHeight = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

                            AnimatedVisibility(
                                visible = selected,
                                enter = expandHorizontally(
                                    animationSpec = spring(
                                        dampingRatio = 0.88f,
                                        stiffness = 1200f,
                                    )
                                ) + fadeIn(tween(110)),
                                exit = shrinkHorizontally(
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = 1400f,
                                    )
                                ) + fadeOut(tween(80)),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = contentColor,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Wide-screen companion navigation rail styled with the same Liquid Glass palette.
 */
@Composable
fun MainNavigationRail(
    tabs: List<ShellNavTab>,
    selectedId: Int,
    onSelect: (Int) -> Unit,
    onReselect: (Int) -> Unit,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!visible || tabs.isEmpty()) return

    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme

    LiquidGlassSurface(
        shape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
        glowColor = cs.primary,
        borderWidth = 1.dp,
        showAmbientTopGlow = true,
        modifier = modifier
            .fillMaxHeight()
            .padding(vertical = 8.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 6.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            tabs.forEach { tab ->
                val selected = tab.id == selectedId
                val label = stringResource(tab.labelRes)
                NavigationRailItem(
                    selected = selected,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        if (selected) onReselect(tab.id) else onSelect(tab.id)
                    },
                    icon = {
                        if (tab.badgeCount > 0) {
                            BadgedBox(
                                badge = {
                                    Badge {
                                        Text(
                                            text = if (tab.badgeCount > 99) "99+" else tab.badgeCount.toString(),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            ) {
                                Icon(
                                    painter = painterResource(tab.iconRes),
                                    contentDescription = label,
                                )
                            }
                        } else {
                            Icon(
                                painter = painterResource(tab.iconRes),
                                contentDescription = label,
                            )
                        }
                    },
                    label = {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    alwaysShowLabel = true,
                    colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = cs.onPrimaryContainer,
                        selectedTextColor = cs.onSurface,
                        indicatorColor = cs.primaryContainer.copy(alpha = 0.85f),
                        unselectedIconColor = cs.onSurfaceVariant,
                        unselectedTextColor = cs.onSurfaceVariant,
                    ),
                )
            }
        }
    }
}
