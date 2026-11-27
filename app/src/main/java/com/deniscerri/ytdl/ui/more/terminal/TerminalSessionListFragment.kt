package com.deniscerri.ytdl.ui.more.terminal

import android.os.Bundle
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.bundleOf
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.viewmodel.TerminalViewModel
import com.deniscerri.ytdl.ui.compose.components.EmptyState
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.ui.compose.host.ComposeFragment
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil

/**
 * Terminal session list (Phase 3 & Phase 9).
 *
 * Self-contained ComposeFragment using [YtdlScaffold], decoupled from activity_terminal.xml.
 */
class TerminalSessionListFragment : ComposeFragment() {

    private lateinit var terminalViewModel: TerminalViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        terminalViewModel = ViewModelProvider(requireActivity())[TerminalViewModel::class.java]
    }

    @Composable
    override fun Content() {
        val headerTop = rememberGradientHeaderTopPadding()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface),
        ) {
            TerminalSessionListContent(
                terminalViewModel = terminalViewModel,
                onOpen = { session ->
                    findNavController().navigate(
                        R.id.terminalFragment,
                        bundleOf("id" to session),
                    )
                },
                onBackPressed = {
                    requireActivity().onBackPressedDispatcher.onBackPressed()
                },
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = headerTop + 4.dp,
                    bottom = 24.dp,
                ),
            )
            SettingsStyleTopBar(
                title = stringResource(R.string.terminal),
                onBack = { requireActivity().finish() },
                modifier = Modifier.align(Alignment.TopCenter),
                actions = {
                    Spacer(Modifier.width(8.dp))
                    GlassActionButton(
                        iconRes = R.drawable.ic_plus,
                        contentDescription = stringResource(R.string.add),
                        onClick = {
                            findNavController().navigate(
                                R.id.terminalFragment,
                                bundleOf("new" to true),
                                NavOptions.Builder().setPopUpTo(R.id.terminalFragment, true).build(),
                            )
                        },
                    )
                },
            )
        }
    }
}

@Composable
fun TerminalSessionListContent(
    terminalViewModel: TerminalViewModel,
    onOpen: (String) -> Unit,
    onBackPressed: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
) {
    val context = LocalContext.current
    val view = LocalView.current
    val isBound = terminalViewModel.isBound
    var version by remember { mutableIntStateOf(0) }
    val sessions: List<String> = remember(isBound, version) {
        if (isBound) {
            terminalViewModel.sessionBinder?.getService()?.sessionList?.keys?.toList().orEmpty()
        } else {
            emptyList()
        }
    }

    val deleteSession: (String) -> Unit = { id ->
        terminalViewModel.sessionBinder?.terminateSession(id)
        version++
        val remaining = terminalViewModel.sessionBinder?.getService()?.sessionList?.keys?.toList()
        if (remaining.isNullOrEmpty()) {
            onBackPressed()
        }
    }

    val columns = context.resources.getInteger(R.integer.grid_size).coerceAtLeast(1)

    Box(modifier.fillMaxSize()) {
        if (columns == 1) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(sessions.size, key = { idx -> sessions[idx] }) { idx ->
                    val session = sessions[idx]
                    SessionCard(
                        name = session,
                        shape = segmentedItemShape(idx, sessions.size),
                        onOpen = {
                            HapticUtil.performTabSelect(context, view)
                            onOpen(session)
                        },
                        onDelete = {
                            HapticUtil.performToggle(context, view)
                            deleteSession(session)
                        },
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPadding,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(sessions, key = { it }) { session ->
                    SessionCard(
                        name = session,
                        onOpen = {
                            HapticUtil.performTabSelect(context, view)
                            onOpen(session)
                        },
                        onDelete = {
                            HapticUtil.performToggle(context, view)
                            deleteSession(session)
                        },
                    )
                }
            }
        }

        if (isBound && sessions.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.no_results),
                iconRes = R.drawable.ic_no_results,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

/** Segmented session card matching Settings & Logs styling. */
@Composable
fun SessionCard(
    name: String,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    shape: RoundedCornerShape = RoundedCornerShape(24.dp),
) {
    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    var appeared by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (appeared) 1f else 0.92f,
        animationSpec = tween(260, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)),
        label = "sessionCardPop",
    )
    LaunchedEffect(Unit) { appeared = true }
    val interactionSource = remember { MutableInteractionSource() }

    Surface(
        onClick = onOpen,
        interactionSource = interactionSource,
        modifier = Modifier
            .fillMaxWidth()
            .bouncyPressScale(
                interactionSource,
                reduceMotion = themeConfig.reduceMotion,
            )
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(R.drawable.ic_terminal_rounded),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.size(14.dp))
            Text(
                text = name,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = onDelete) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete_rounded),
                    contentDescription = stringResource(R.string.delete),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}
