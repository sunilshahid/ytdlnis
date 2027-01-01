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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.shadow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.ui.compose.components.LiquidGlassSurface
import com.deniscerri.ytdl.ui.compose.theme.DockIndicatorStyle
import com.deniscerri.ytdl.ui.compose.theme.DockLabelMode
import com.deniscerri.ytdl.ui.compose.theme.DockStyle
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.ui.compose.theme.UiStyleConfig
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
    autoHideEnabled: Boolean = true,
) {
    private val _offset = Animatable(0f)
    var autoHideEnabled: Boolean = autoHideEnabled

    val offsetPx: Float get() = if (autoHideEnabled) _offset.value else 0f
    val hiddenFraction: Float
        get() = if (autoHideEnabled && maxHideOffsetPx > 0f) (_offset.value / maxHideOffsetPx).coerceIn(0f, 1f) else 0f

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
            if (!autoHideEnabled || maxHideOffsetPx <= 0f) return Offset.Zero
            val dy = consumed.y
            if (abs(dy) > 0.25f) {
                val next = (_offset.value - dy).coerceIn(0f, maxHideOffsetPx)
                scope.launch { _offset.snapTo(next) }
            }
            return Offset.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (!autoHideEnabled) return Velocity.Zero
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
    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    val autoHide = themeConfig.uiStyle.dockAutoHideOnScroll &&
        themeConfig.uiStyle.dockStyle != DockStyle.CLASSIC_EDGE_TO_EDGE
    val controller = remember(maxPx, scope) {
        MainNavDockController(maxHideOffsetPx = maxPx, scope = scope, autoHideEnabled = autoHide)
    }
    LaunchedEffect(autoHide) {
        controller.autoHideEnabled = autoHide
        if (!autoHide) controller.showImmediately()
    }
    return controller
}

/**
 * Fully customizable multi-style navigation dock driven live by [UiStyleConfig]:
 * - Liquid Glass Pill, Clean Frosted Icon Pill (evenly spaced crisp icons, no centered hero tile),
 *   Material 3 Expressive Pill, Minimal Dot Dock, and Classic Edge-to-Edge Bar.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MainBottomBar(
    tabs: List<ShellNavTab>,
    selectedId: Int,
    onSelect: (Int) -> Unit,
    onReselect: (Int) -> Unit,
    visible: Boolean,
    modifier: Modifier = Modifier,
    uiStyleOverride: UiStyleConfig? = null,
) {
    if (!visible || tabs.isEmpty()) return

    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val cs = MaterialTheme.colorScheme
    val isDark = cs.surface.luminance() < 0.5f
    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    val uiStyle = uiStyleOverride ?: themeConfig.uiStyle

    val dockStyle = uiStyle.dockStyle
    val labelMode = uiStyle.dockLabelMode
    val indicatorStyle = uiStyle.dockIndicatorStyle
    val dockSize = uiStyle.dockSize
    val glassLevel = uiStyle.clampedGlassIntensity
    val isClassicFullWidth = dockStyle == DockStyle.CLASSIC_EDGE_TO_EDGE
    val isEvenlySpacedIcons = dockStyle == DockStyle.CLEAN_FROSTED_ICON_PILL ||
        dockStyle == DockStyle.MINIMAL_DOT ||
        labelMode == DockLabelMode.HIDDEN

    // Track each tab's (leftPx, widthPx, heightPx) inside the Row to drive a smooth sliding indicator
    val tabBounds = remember(tabs.size, dockStyle, labelMode, dockSize) {
        mutableStateMapOf<Int, Triple<Float, Float, Float>>()
    }
    val selectedBounds = tabBounds[selectedId]
    val indicatorX by animateFloatAsState(
        targetValue = selectedBounds?.first ?: 0f,
        animationSpec = spring(
            dampingRatio = if (dockStyle == DockStyle.M3E_PILL) 0.72f else 0.84f,
            stiffness = if (dockStyle == DockStyle.M3E_PILL) 780f else 950f,
        ),
        label = "navPillSlideX",
    )
    val indicatorWidthPx by animateFloatAsState(
        targetValue = selectedBounds?.second ?: 0f,
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 1000f),
        label = "navPillSlideW",
    )
    val indicatorHeightPx = selectedBounds?.third ?: 0f

    val indicatorBg = when (dockStyle) {
        DockStyle.CLEAN_FROSTED_ICON_PILL ->
            if (isDark) Color.White.copy(alpha = 0.14f) else cs.primary.copy(alpha = 0.12f)
        DockStyle.M3E_PILL ->
            cs.primaryContainer.copy(alpha = if (isDark) 0.92f else 0.95f)
        else ->
            if (isDark) cs.primary.copy(alpha = 0.24f) else cs.primaryContainer.copy(alpha = 0.88f)
    }
    val indicatorBorder = when (dockStyle) {
        DockStyle.CLEAN_FROSTED_ICON_PILL ->
            if (isDark) Color.White.copy(alpha = 0.20f) else cs.primary.copy(alpha = 0.22f)
        DockStyle.M3E_PILL -> Color.Transparent
        else -> cs.primary.copy(alpha = if (isDark) 0.45f else 0.35f)
    }
    val m3eBadgeShape = MaterialShapes.Cookie6Sided.toShape()

    val innerContent: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .then(if (isClassicFullWidth) Modifier.fillMaxWidth() else Modifier)
                .padding(
                    horizontal = when (dockStyle) {
                        DockStyle.CLEAN_FROSTED_ICON_PILL -> 10.dp
                        DockStyle.CLASSIC_EDGE_TO_EDGE -> 12.dp
                        else -> 6.dp
                    },
                    vertical = when (dockStyle) {
                        DockStyle.MINIMAL_DOT -> 5.dp
                        DockStyle.CLASSIC_EDGE_TO_EDGE -> 8.dp
                        else -> 6.dp
                    },
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            // Sliding background indicator behind the tab row
            val showSlidingPill = selectedBounds != null &&
                indicatorWidthPx > 1f &&
                indicatorHeightPx > 1f &&
                indicatorStyle != DockIndicatorStyle.ICON_FILL_ONLY &&
                indicatorStyle != DockIndicatorStyle.UNDERLINE_GLOW &&
                dockStyle != DockStyle.MINIMAL_DOT

            if (showSlidingPill) {
                val indShape = if (indicatorStyle == DockIndicatorStyle.M3E_MORPH_BADGE) {
                    RoundedCornerShape(16.dp)
                } else {
                    CircleShape
                }
                Box(
                    modifier = Modifier
                        .graphicsLayer { translationX = indicatorX }
                        .width(with(density) { indicatorWidthPx.toDp() })
                        .height(with(density) { indicatorHeightPx.toDp() })
                        .clip(indShape)
                        .background(indicatorBg, indShape)
                        .then(
                            if (indicatorBorder.alpha > 0.01f) {
                                Modifier.border(width = 0.9.dp, color = indicatorBorder, shape = indShape)
                            } else Modifier
                        )
                )
            }

            // Minimal glowing dot / underline sliding under active icon
            val showGlowDot = selectedBounds != null &&
                indicatorWidthPx > 1f &&
                (indicatorStyle == DockIndicatorStyle.UNDERLINE_GLOW || dockStyle == DockStyle.MINIMAL_DOT)
            if (showGlowDot) {
                val dotW = 16.dp
                val dotWPx = with(density) { dotW.toPx() }
                val centerX = indicatorX + (indicatorWidthPx - dotWPx) * 0.5f
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .graphicsLayer { translationX = centerX }
                        .padding(bottom = 1.dp)
                        .width(dotW)
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(cs.primary)
                )
            }

            Row(
                modifier = if (isClassicFullWidth) Modifier.fillMaxWidth() else Modifier,
                horizontalArrangement = if (isClassicFullWidth) {
                    Arrangement.SpaceEvenly
                } else if (isEvenlySpacedIcons) {
                    Arrangement.spacedBy(6.dp)
                } else {
                    Arrangement.spacedBy(2.dp)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEach { tab ->
                    val selected = tab.id == selectedId
                    val label = stringResource(tab.labelRes)
                    val interactionSource = remember { MutableInteractionSource() }
                    val pressed by interactionSource.collectIsPressedAsState()
                    val pressScale by animateFloatAsState(
                        targetValue = if (pressed) 0.90f else if (selected && indicatorStyle == DockIndicatorStyle.ICON_FILL_ONLY) 1.08f else 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "navPillPress",
                    )

                    val targetContentColor = when {
                        selected && dockStyle == DockStyle.CLEAN_FROSTED_ICON_PILL -> cs.onSurface
                        selected && (indicatorStyle == DockIndicatorStyle.ICON_FILL_ONLY || indicatorStyle == DockIndicatorStyle.UNDERLINE_GLOW || dockStyle == DockStyle.MINIMAL_DOT) -> cs.primary
                        selected -> if (isDark && dockStyle != DockStyle.M3E_PILL) cs.onSurface else cs.onPrimaryContainer
                        else -> cs.onSurfaceVariant.copy(alpha = if (dockStyle == DockStyle.CLEAN_FROSTED_ICON_PILL) 0.72f else 0.86f)
                    }
                    val contentColor by animateColorAsState(
                        targetValue = targetContentColor,
                        animationSpec = tween(durationMillis = 120),
                        label = "navPillContent",
                    )

                    val showLabel = when (labelMode) {
                        DockLabelMode.ALWAYS -> true
                        DockLabelMode.HIDDEN -> false
                        DockLabelMode.ACTIVE_ONLY -> selected && dockStyle != DockStyle.CLEAN_FROSTED_ICON_PILL && dockStyle != DockStyle.MINIMAL_DOT
                    }

                    val horizontalPad by animateDpAsState(
                        targetValue = when {
                            isClassicFullWidth -> 10.dp
                            labelMode == DockLabelMode.HIDDEN || dockStyle == DockStyle.CLEAN_FROSTED_ICON_PILL -> 14.dp
                            selected && showLabel -> 13.dp
                            else -> 11.dp
                        },
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = 1200f,
                        ),
                        label = "navPillPad",
                    )

                    val tabItemModifier = Modifier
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
                        .padding(horizontal = horizontalPad, vertical = dockSize.verticalPad)

                    val iconSlot: @Composable () -> Unit = {
                        Box(contentAlignment = Alignment.Center) {
                            if (selected && indicatorStyle == DockIndicatorStyle.M3E_MORPH_BADGE && !showLabel) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(m3eBadgeShape)
                                        .background(cs.primary.copy(alpha = 0.20f))
                                )
                            }
                            Box(contentAlignment = Alignment.TopEnd) {
                                Icon(
                                    painter = painterResource(tab.iconRes),
                                    contentDescription = label,
                                    tint = contentColor,
                                    modifier = Modifier.size(dockSize.iconSize),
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
                        }
                    }

                    if (labelMode == DockLabelMode.ALWAYS) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = tabItemModifier,
                        ) {
                            iconSlot()
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = contentColor,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = tabItemModifier,
                        ) {
                            iconSlot()
                            AnimatedVisibility(
                                visible = showLabel,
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

    Box(
        modifier = if (isClassicFullWidth) modifier.fillMaxWidth() else modifier,
        contentAlignment = Alignment.Center,
    ) {
        when (dockStyle) {
            DockStyle.LIQUID_GLASS -> {
                LiquidGlassSurface(
                    shape = CircleShape,
                    glowColor = cs.primary,
                    borderWidth = 1.15.dp,
                    shadowElevation = if (isDark) (12 * glassLevel).dp else (7 * glassLevel).dp,
                    fillAlphaScale = 0.72f + 0.28f * glassLevel,
                    showAmbientTopGlow = glassLevel > 0.15f,
                ) { innerContent() }
            }

            DockStyle.CLEAN_FROSTED_ICON_PILL -> {
                // Clean frosted translucent capsule matching the user's reference — evenly spaced crisp icons
                val frostedBg = if (isDark) {
                    cs.surfaceContainerHigh.copy(alpha = 0.86f)
                } else {
                    Color.White.copy(alpha = 0.90f)
                }
                val frostedBorder = if (isDark) {
                    Color.White.copy(alpha = 0.18f)
                } else {
                    cs.outlineVariant.copy(alpha = 0.55f)
                }
                Box(
                    modifier = Modifier
                        .shadow(
                            elevation = if (isDark) 10.dp else 8.dp,
                            shape = CircleShape,
                            ambientColor = Color.Black.copy(alpha = 0.18f),
                            spotColor = Color.Black.copy(alpha = 0.20f),
                        )
                        .clip(CircleShape)
                        .background(frostedBg)
                        .border(width = 1.dp, color = frostedBorder, shape = CircleShape),
                ) { innerContent() }
            }

            DockStyle.M3E_PILL -> {
                Box(
                    modifier = Modifier
                        .shadow(elevation = if (isDark) 8.dp else 6.dp, shape = CircleShape)
                        .clip(CircleShape)
                        .background(cs.surfaceContainerHigh)
                        .border(width = 1.dp, color = cs.outlineVariant.copy(alpha = 0.35f), shape = CircleShape),
                ) { innerContent() }
            }

            DockStyle.MINIMAL_DOT -> {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(cs.surfaceContainer.copy(alpha = if (isDark) 0.92f else 0.95f))
                        .border(width = 1.dp, color = cs.outlineVariant.copy(alpha = 0.42f), shape = CircleShape),
                ) { innerContent() }
            }

            DockStyle.CLASSIC_EDGE_TO_EDGE -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cs.surfaceContainer)
                        .border(width = 0.8.dp, color = cs.outlineVariant.copy(alpha = 0.35f)),
                ) { innerContent() }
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
