package com.deniscerri.ytdl.ui.compose.cookies

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.CookieItem
import com.deniscerri.ytdl.ui.compose.components.EmptyState
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil

/**
 * Cookies management screen styled with Settings' M3 Expressive segmented containers
 * (28 dp outer corners, 4 dp inner seams, 2 dp gaps, bouncy squash & haptics).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CookiesScreen(
    cookies: List<CookieItem>,
    useCookies: Boolean,
    onUseCookiesChanged: (Boolean) -> Unit,
    youtubeAccountCookies: Boolean,
    onYoutubeAccountCookiesChanged: (Boolean) -> Unit,
    checkYoutubeCookies: Boolean,
    onCheckYoutubeCookiesChanged: (Boolean) -> Unit,
    youtubeAccountSummary: String,
    youtubeCookieStatusText: String?,
    onCheckSessionNow: () -> Unit,
    onManageYoutubeAccount: () -> Unit,
    swipeGestures: Boolean,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onNewCookie: () -> Unit,
    onCookieClick: (CookieItem) -> Unit,
    onCookieEnabledChanged: (CookieItem, Boolean) -> Unit,
    onDeleteCookie: (CookieItem) -> Unit,
    onDeleteAllCookies: () -> Unit,
    onImportClipboard: () -> Unit,
    onExportClipboard: () -> Unit,
    onExportFile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion
    var menuExpanded by remember { mutableStateOf(false) }
    val headerTop = rememberGradientHeaderTopPadding()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding(),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = headerTop + 4.dp,
                bottom = 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(key = "cookies_settings_group") {
                val ytBottomCorner = if (useCookies && youtubeAccountCookies) 4.dp else 28.dp
                // Settings-style Segmented Controls Container (28 dp outer, 4 dp inner seams, 2 dp gaps)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp)
                        .clip(RoundedCornerShape(28.dp)),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    // Master Use Cookies Row
                    val masterInteraction = remember { MutableInteractionSource() }
                    Surface(
                        shape = RoundedCornerShape(
                            topStart = 28.dp,
                            topEnd = 28.dp,
                            bottomStart = 4.dp,
                            bottomEnd = 4.dp,
                        ),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .bouncyPressScale(masterInteraction, reduceMotion = reduceMotion)
                            .combinedClickable(
                                interactionSource = masterInteraction,
                                indication = ripple(bounded = true),
                                onClick = {
                                    HapticUtil.performToggle(context, view)
                                    onUseCookiesChanged(!useCookies)
                                },
                            ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.use_cookies),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            YtdlSwitch(
                                checked = useCookies,
                                onCheckedChange = onUseCookiesChanged,
                            )
                        }
                    }

                    // YouTube Account Cookies Row
                    val ytInteraction = remember { MutableInteractionSource() }
                    Surface(
                        shape = RoundedCornerShape(
                            topStart = 4.dp,
                            topEnd = 4.dp,
                            bottomStart = ytBottomCorner,
                            bottomEnd = ytBottomCorner,
                        ),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (useCookies) 1.0f else 0.45f)
                            .bouncyPressScale(ytInteraction, reduceMotion = reduceMotion, enabled = useCookies)
                            .then(
                                if (useCookies) {
                                    Modifier.combinedClickable(
                                        interactionSource = ytInteraction,
                                        indication = ripple(bounded = true),
                                        onClick = {
                                            HapticUtil.performToggle(context, view)
                                            onYoutubeAccountCookiesChanged(!youtubeAccountCookies)
                                        },
                                    )
                                } else Modifier
                            ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 16.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.youtube_account_cookies),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = youtubeAccountSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            YtdlSwitch(
                                checked = youtubeAccountCookies,
                                onCheckedChange = onYoutubeAccountCookiesChanged,
                                enabled = useCookies,
                            )
                        }
                    }

                    // Check YouTube Cookies Section
                    AnimatedVisibility(
                        visible = useCookies && youtubeAccountCookies,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        val checkInteraction = remember { MutableInteractionSource() }
                        Surface(
                            shape = RoundedCornerShape(
                                topStart = 4.dp,
                                topEnd = 4.dp,
                                bottomStart = 28.dp,
                                bottomEnd = 28.dp,
                            ),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .bouncyPressScale(checkInteraction, reduceMotion = reduceMotion)
                                .combinedClickable(
                                    interactionSource = checkInteraction,
                                    indication = ripple(bounded = true),
                                    onClick = {
                                        HapticUtil.performToggle(context, view)
                                        onCheckYoutubeCookiesChanged(!checkYoutubeCookies)
                                    },
                                ),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 16.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.check_youtube_cookies_on_open),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = stringResource(R.string.check_youtube_cookies_on_open_summary),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )

                                    if (youtubeCookieStatusText != null) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = youtubeCookieStatusText,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }

                                    Spacer(Modifier.height(8.dp))
                                    FilledTonalButton(
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            onCheckSessionNow()
                                        },
                                        shape = CircleShape,
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_refresh_rounded),
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(R.string.check_now),
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                }

                                YtdlSwitch(
                                    checked = checkYoutubeCookies,
                                    onCheckedChange = onCheckYoutubeCookiesChanged,
                                )
                            }
                        }
                    }
                }
            }

            // New Cookie Action Pill
            item(key = "new_cookie_action") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                ) {
                    FilledTonalButton(
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onNewCookie()
                        },
                        enabled = useCookies,
                        shape = CircleShape,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_plus),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.new_cookie))
                    }
                }
            }

            if (cookies.isEmpty()) {
                item(key = "cookies_empty") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmptyState(
                            title = stringResource(R.string.no_results),
                            iconRes = R.drawable.ic_no_results,
                        )
                    }
                }
            } else {
                itemsIndexed(
                    items = cookies,
                    key = { _, item -> item.id },
                ) { index, item ->
                    val isFirst = index == 0
                    val isLast = index == cookies.lastIndex
                    val shape = RoundedCornerShape(
                        topStart = if (isFirst) 28.dp else 4.dp,
                        topEnd = if (isFirst) 28.dp else 4.dp,
                        bottomStart = if (isLast) 28.dp else 4.dp,
                        bottomEnd = if (isLast) 28.dp else 4.dp,
                    )
                    val cardContent = @Composable {
                        CookieCard(
                            item = item,
                            shape = shape,
                            reduceMotion = reduceMotion,
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                onCookieClick(item)
                            },
                            onLongClick = {
                                HapticUtil.performToggle(context, view)
                                onDeleteCookie(item)
                            },
                            onEnabledChange = { isEnabled ->
                                onCookieEnabledChanged(item, isEnabled)
                            },
                        )
                    }

                    if (swipeGestures) {
                        @Suppress("DEPRECATION")
                        val dismissState = rememberSwipeToDismissBoxState(
                            confirmValueChange = { value ->
                                if (value == SwipeToDismissBoxValue.EndToStart) {
                                    onDeleteCookie(item)
                                }
                                false
                            },
                        )
                        val isSwiping = dismissState.targetValue != SwipeToDismissBoxValue.Settled
                        SwipeToDismissBox(
                            state = dismissState,
                            enableDismissFromStartToEnd = false,
                            backgroundContent = { SwipeDeleteBackground(visible = isSwiping, shape = shape) },
                        ) {
                            cardContent()
                        }
                    } else {
                        cardContent()
                    }
                }
            }
        }

        SettingsStyleTopBar(
            title = stringResource(R.string.cookies),
            onBack = onBack,
            modifier = Modifier.align(Alignment.TopCenter),
            actions = {
                if (useCookies && youtubeAccountCookies) {
                    Spacer(Modifier.width(8.dp))
                    GlassActionButton(
                        iconRes = R.drawable.baseline_person_24,
                        contentDescription = stringResource(R.string.select_youtube_account),
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onManageYoutubeAccount()
                        },
                    )
                }

                Spacer(Modifier.width(8.dp))
                Box {
                    GlassActionButton(
                        iconRes = R.drawable.baseline_more_vert_24,
                        contentDescription = stringResource(R.string.more),
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            menuExpanded = true
                        },
                    )

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete_all_cookies)) },
                            onClick = {
                                menuExpanded = false
                                onDeleteAllCookies()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.import_from_clipboard)) },
                            onClick = {
                                menuExpanded = false
                                onImportClipboard()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.export_from_clipboard)) },
                            onClick = {
                                menuExpanded = false
                                onExportClipboard()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.export_file)) },
                            onClick = {
                                menuExpanded = false
                                onExportFile()
                            },
                        )
                    }
                }
            },
        )

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CookieCard(
    item: CookieItem,
    shape: RoundedCornerShape,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion)
            .clip(shape)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            ) {
                Text(
                    text = item.description.ifBlank { item.url },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.content,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            YtdlSwitch(
                checked = item.enabled,
                onCheckedChange = onEnabledChange,
            )
        }
    }
}

@Composable
private fun SwipeDeleteBackground(
    visible: Boolean,
    shape: RoundedCornerShape,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(shape)
            .background(if (visible) MaterialTheme.colorScheme.errorContainer else Color.Transparent)
            .padding(end = 24.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        if (visible) {
            Icon(
                painter = painterResource(R.drawable.baseline_delete_24),
                contentDescription = stringResource(R.string.delete),
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}
