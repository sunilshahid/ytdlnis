package com.deniscerri.ytdl.cb.ui

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbCookieSource
import com.deniscerri.ytdl.cb.CbDomainMatcher
import com.deniscerri.ytdl.cb.CbDownloadDestination
import com.deniscerri.ytdl.cb.CbEncryptedSettings
import com.deniscerri.ytdl.idm.CbTabIdmState
import com.deniscerri.ytdl.idm.IdmAudioTrack
import com.deniscerri.ytdl.idm.IdmDrmStatus
import com.deniscerri.ytdl.idm.IdmMediaGroup
import com.deniscerri.ytdl.idm.IdmMediaKind
import com.deniscerri.ytdl.idm.IdmVideoVariant
import com.deniscerri.ytdl.util.HapticUtil
import java.util.Locale

data class CbVortexSubmission(
    val group: IdmMediaGroup,
    val selectedVariant: IdmVideoVariant?,
    val selectedAudioTrack: IdmAudioTrack?,
    val audioOnly: Boolean,
    val title: String,
    val destination: CbDownloadDestination,
    val connections: Int,
    val container: String,
    val cookieSource: CbCookieSource,
)

/**
 * Material 3 Expressive Vortex Engine (IDM-Class) resolution picker sheet:
 * - Zero `yt-dlp` wait: displays sniffed HLS/DASH/Progressive/SABR streams immediately.
 * - Multi-video group pill strip when multiple videos are detected on the page.
 * - Ranked video resolution rows with codec/protocol/HDR/size chips, DRM lock badges,
 *   and Option-1 LIVE stream block with 1-tap "Try yt-dlp" fallback.
 * - Auto-paired audio track selector + Audio-Only download mode (auto-switching destination
 *   to Normal since Private Vault stores video items only).
 * - Decoy isolation: hides `App` cookies whenever [allowOutsideAppCookies] is false.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CbIdmDownloadSheet(
    pageUrl: String,
    pageTitle: String,
    idmState: CbTabIdmState,
    settings: CbEncryptedSettings,
    privateVaultInitialized: Boolean,
    allowOutsideAppCookies: Boolean,
    isProbingManifests: Boolean,
    isRescanningDom: Boolean,
    onRescanPage: () -> Unit,
    onSwitchToYtDlp: () -> Unit,
    onSubmit: (CbVortexSubmission) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val isDark = cs.surface.luminance() < 0.5f

    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    val groups = idmState.groups
    var selectedGroupKey by remember(groups.map { it.groupKey }) {
        mutableStateOf(
            groups.firstOrNull { it.hasDownloadableVariant }?.groupKey
                ?: groups.firstOrNull()?.groupKey
                ?: ""
        )
    }
    val activeGroup = remember(groups, selectedGroupKey) {
        groups.firstOrNull { it.groupKey == selectedGroupKey } ?: groups.firstOrNull()
    }

    val host = remember(pageUrl) { CbDomainMatcher.extractHostFromUrl(pageUrl).ifBlank { "Web Media" } }
    var editableTitle by remember(activeGroup?.groupKey, activeGroup?.title) {
        mutableStateOf(
            activeGroup?.title?.takeIf { it.isNotBlank() }
                ?: pageTitle.takeIf { it.isNotBlank() && it != "New Tab" }
                ?: host
        )
    }
    var isEditingTitle by remember { mutableStateOf(false) }

    var destination by remember(privateVaultInitialized, settings.downloadDestination) {
        mutableStateOf(
            if (settings.downloadDestination == CbDownloadDestination.PRIVATE_VAULT && privateVaultInitialized) {
                CbDownloadDestination.PRIVATE_VAULT
            } else {
                CbDownloadDestination.REGULAR_DOWNLOADS
            }
        )
    }
    var connections by remember(settings.vortexConnections) {
        mutableIntStateOf(settings.vortexConnections.coerceIn(1, 16))
    }
    var cookieSource by remember { mutableStateOf(CbCookieSource.TAB_COOKIES) }
    var container by remember { mutableStateOf("Default") }

    // Selection state inside active group
    var audioOnlySelected by remember(activeGroup?.groupKey) {
        mutableStateOf(activeGroup != null && activeGroup.variants.isEmpty() && activeGroup.audioTracks.isNotEmpty())
    }
    var selectedVariantId by remember(activeGroup?.groupKey, activeGroup?.variants) {
        mutableStateOf(
            activeGroup?.variants?.firstOrNull { it.isDownloadable }?.id
                ?: activeGroup?.variants?.firstOrNull()?.id
        )
    }
    var selectedAudioId by remember(activeGroup?.groupKey, activeGroup?.audioTracks) {
        mutableStateOf(
            activeGroup?.audioTracks?.firstOrNull { it.isDefault && it.isDownloadable }?.id
                ?: activeGroup?.audioTracks?.firstOrNull { it.isDownloadable }?.id
        )
    }
    var showAudioPicker by remember { mutableStateOf(false) }

    LaunchedEffect(allowOutsideAppCookies) {
        if (!allowOutsideAppCookies && cookieSource == CbCookieSource.APP_COOKIES) {
            cookieSource = CbCookieSource.TAB_COOKIES
        }
    }

    LaunchedEffect(audioOnlySelected) {
        if (audioOnlySelected && destination == CbDownloadDestination.PRIVATE_VAULT) {
            destination = CbDownloadDestination.REGULAR_DOWNLOADS
        }
    }

    val selectedVariant = remember(activeGroup, selectedVariantId) {
        activeGroup?.variants?.firstOrNull { it.id == selectedVariantId }
    }
    val matchingAudioTracks = remember(activeGroup, selectedVariant) {
        val all = activeGroup?.audioTracks.orEmpty()
        val groupId = selectedVariant?.audioGroupId
        if (!groupId.isNullOrBlank()) {
            all.filter { it.groupId == groupId }.ifEmpty { all }
        } else {
            all
        }
    }
    val selectedAudioTrack = remember(matchingAudioTracks, selectedAudioId) {
        matchingAudioTracks.firstOrNull { it.id == selectedAudioId }
            ?: matchingAudioTracks.firstOrNull { it.isDefault && it.isDownloadable }
            ?: matchingAudioTracks.firstOrNull { it.isDownloadable }
    }

    val canDownloadNow = when {
        activeGroup == null -> false
        audioOnlySelected -> selectedAudioTrack?.isDownloadable == true
        else -> selectedVariant?.isDownloadable == true
    }

    val isVaultMode = destination == CbDownloadDestination.PRIVATE_VAULT
    val density = LocalDensity.current
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val composeNavBottomPx = WindowInsets.navigationBars.getBottom(density)
    val hostNavBottomPx = remember(context) {
        var cur = context
        while (cur is ContextWrapper && cur !is Activity) {
            cur = cur.baseContext
        }
        val decor = (cur as? Activity)?.window?.decorView
        decor?.let {
            ViewCompat.getRootWindowInsets(it)
                ?.getInsets(WindowInsetsCompat.Type.navigationBars())
                ?.bottom
        } ?: 0
    }
    val navBottomDp = with(density) { maxOf(composeNavBottomPx, hostNavBottomPx).toDp() }
    val maxSheetHeight = (screenHeightDp * 0.86f).dp
    val showStickyActionBar = activeGroup != null

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.statusBarsPadding(),
        containerColor = cs.surface,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .background(cs.surface),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = 20.dp,
                        end = 20.dp,
                        top = 12.dp,
                        bottom = if (showStickyActionBar) 108.dp + navBottomDp else 24.dp + navBottomDp,
                    ),
            ) {
                // Drag handle
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(cs.primary.copy(alpha = 0.45f)),
                )
                Spacer(Modifier.height(14.dp))

                // Header: Vortex badge + Title (tap edit icon to rename) + Re-scan icon
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(cs.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_speed),
                            contentDescription = null,
                            tint = cs.onPrimaryContainer,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Vortex Engine",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = cs.primary,
                            )
                            if (activeGroup != null && activeGroup.durationSec > 0.0) {
                                Text(
                                    text = "· ${formatIdmDuration(activeGroup.durationSec.toLong())}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            text = editableTitle.ifBlank { host },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            isEditingTitle = !isEditingTitle
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_edit),
                            contentDescription = "Edit title",
                            tint = if (isEditingTitle) cs.primary else cs.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onRescanPage()
                        },
                        enabled = !isRescanningDom,
                        modifier = Modifier.size(36.dp),
                    ) {
                        if (isRescanningDom) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = cs.primary,
                            )
                        } else {
                            Icon(
                                painter = painterResource(R.drawable.ic_refresh_rounded),
                                contentDescription = "Re-scan page",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = isEditingTitle,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    OutlinedTextField(
                        value = editableTitle,
                        onValueChange = { editableTitle = it },
                        singleLine = true,
                        label = { Text("Filename / Title") },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                    )
                }

                // Multi-video group pills
                if (groups.size > 1) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        groups.forEachIndexed { idx, grp ->
                            val isSelected = grp.groupKey == activeGroup?.groupKey
                            val isAudioGroup = grp.kind == IdmMediaKind.AUDIO ||
                                (grp.variants.isEmpty() && grp.audioTracks.isNotEmpty())
                            val topLabel = grp.variants.firstOrNull { it.isDownloadable }?.label
                                ?: if (isAudioGroup) "Audio" else grp.kind.name
                            val prefix = if (isAudioGroup) "Audio" else "Video"
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (isSelected) cs.primaryContainer else cs.surfaceContainerHigh,
                                border = if (isSelected) BorderStroke(1.dp, cs.primary) else null,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable {
                                        HapticUtil.performTabSelect(context, view)
                                        selectedGroupKey = grp.groupKey
                                    },
                            ) {
                                Text(
                                    text = "$prefix ${idx + 1} · $topLabel",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                }

                // Probing strip while unresolved manifests are fetched
                if (isProbingManifests) {
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = cs.secondaryContainer.copy(alpha = 0.65f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = cs.primary,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Resolving stream qualities in RAM…",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = cs.onSecondaryContainer,
                            )
                        }
                    }
                }

                // Empty state
                if (activeGroup == null) {
                    Spacer(Modifier.height(16.dp))
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = cs.surfaceContainerHigh,
                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_video_rounded),
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(30.dp),
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "No streams detected yet",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Tap Play on the video for a moment so Vortex can capture its streams, or use yt-dlp directly.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(14.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onRescanPage,
                                    enabled = !isRescanningDom,
                                    shape = RoundedCornerShape(18.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = "Re-scan",
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                FilledTonalButton(
                                    onClick = onSwitchToYtDlp,
                                    shape = RoundedCornerShape(18.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = "Try yt-dlp",
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Spacer(Modifier.height(14.dp))

                    // Location (Vault | Normal)
                    Text(
                        text = "Location",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp, bottom = 5.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        ToggleButton(
                            checked = isVaultMode,
                            enabled = privateVaultInitialized && !audioOnlySelected,
                            onCheckedChange = {
                                if (!isVaultMode && privateVaultInitialized && !audioOnlySelected) {
                                    HapticUtil.performTabSelect(context, view)
                                    destination = CbDownloadDestination.PRIVATE_VAULT
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                            colors = ToggleButtonDefaults.colors(
                                containerColor = cs.surfaceContainerHigh,
                                contentColor = cs.onSurfaceVariant,
                                checkedContainerColor = cs.primaryContainer,
                                checkedContentColor = cs.onPrimaryContainer,
                            ),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_lock),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Vault", maxLines = 1, softWrap = false)
                        }
                        ToggleButton(
                            checked = !isVaultMode,
                            onCheckedChange = {
                                if (isVaultMode) {
                                    HapticUtil.performTabSelect(context, view)
                                    destination = CbDownloadDestination.REGULAR_DOWNLOADS
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                            colors = ToggleButtonDefaults.colors(
                                containerColor = cs.surfaceContainerHigh,
                                contentColor = cs.onSurfaceVariant,
                                checkedContainerColor = cs.primaryContainer,
                                checkedContentColor = cs.onPrimaryContainer,
                            ),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_download_rounded),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Normal", maxLines = 1, softWrap = false)
                        }
                    }
                    if (audioOnlySelected && privateVaultInitialized) {
                        Text(
                            text = "Private Vault stores videos only — saving audio to Normal Downloads.",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(start = 6.dp, top = 4.dp),
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    // Connections (1× | 4× | 8× | 16×)
                    Text(
                        text = "Parallel Connections",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp, bottom = 5.dp),
                    )
                    val connOptions = listOf(1, 4, 8, 16)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        connOptions.forEachIndexed { idx, value ->
                            ToggleButton(
                                checked = connections == value,
                                onCheckedChange = {
                                    if (connections != value) {
                                        HapticUtil.performTabSelect(context, view)
                                        connections = value
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shapes = when (idx) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    connOptions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                colors = ToggleButtonDefaults.colors(
                                    containerColor = cs.surfaceContainerHigh,
                                    contentColor = cs.onSurfaceVariant,
                                    checkedContainerColor = cs.secondaryContainer,
                                    checkedContentColor = cs.onSecondaryContainer,
                                ),
                            ) {
                                Text("${value}×", maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Cookies (Tab | None | App; App hidden in Decoy)
                    Text(
                        text = "Cookies",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp, bottom = 5.dp),
                    )
                    val appCookieBg = if (isDark) Color(0xFF4E3400) else Color(0xFFFFECB3)
                    val appCookieFg = if (isDark) Color(0xFFFFD54F) else Color(0xFF5D3A00)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        ToggleButton(
                            checked = cookieSource == CbCookieSource.TAB_COOKIES,
                            onCheckedChange = {
                                if (cookieSource != CbCookieSource.TAB_COOKIES) {
                                    HapticUtil.performTabSelect(context, view)
                                    cookieSource = CbCookieSource.TAB_COOKIES
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            colors = ToggleButtonDefaults.colors(
                                containerColor = cs.surfaceContainerHigh,
                                contentColor = cs.onSurfaceVariant,
                                checkedContainerColor = cs.primaryContainer,
                                checkedContentColor = cs.onPrimaryContainer,
                            ),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.baseline_cookie_24),
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text("Tab", maxLines = 1, softWrap = false)
                        }
                        ToggleButton(
                            checked = cookieSource == CbCookieSource.NO_COOKIES,
                            onCheckedChange = {
                                if (cookieSource != CbCookieSource.NO_COOKIES) {
                                    HapticUtil.performTabSelect(context, view)
                                    cookieSource = CbCookieSource.NO_COOKIES
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shapes = if (allowOutsideAppCookies) {
                                ButtonGroupDefaults.connectedMiddleButtonShapes()
                            } else {
                                ButtonGroupDefaults.connectedTrailingButtonShapes()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            colors = ToggleButtonDefaults.colors(
                                containerColor = cs.surfaceContainerHigh,
                                contentColor = cs.onSurfaceVariant,
                                checkedContainerColor = cs.secondaryContainer,
                                checkedContentColor = cs.onSecondaryContainer,
                            ),
                        ) {
                            Text("None", maxLines = 1, softWrap = false)
                        }
                        if (allowOutsideAppCookies) {
                            ToggleButton(
                                checked = cookieSource == CbCookieSource.APP_COOKIES,
                                onCheckedChange = {
                                    if (cookieSource != CbCookieSource.APP_COOKIES) {
                                        HapticUtil.performToggle(context, view)
                                        cookieSource = CbCookieSource.APP_COOKIES
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                colors = ToggleButtonDefaults.colors(
                                    containerColor = cs.surfaceContainerHigh,
                                    contentColor = cs.onSurfaceVariant,
                                    checkedContainerColor = appCookieBg,
                                    checkedContentColor = appCookieFg,
                                ),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.baseline_error_24),
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text("App", maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    // Video Quality list
                    if (activeGroup.variants.isNotEmpty()) {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "Video Quality",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
                        )
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = cs.surfaceContainerLow,
                            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                activeGroup.variants.forEachIndexed { idx, variant ->
                                    val isSelected = !audioOnlySelected && variant.id == selectedVariantId
                                    IdmVariantRow(
                                        variant = variant,
                                        selected = isSelected,
                                        isDark = isDark,
                                        onSelect = {
                                            HapticUtil.performTabSelect(context, view)
                                            audioOnlySelected = false
                                            selectedVariantId = variant.id
                                        },
                                        onTryYtDlp = onSwitchToYtDlp,
                                    )
                                    if (idx < activeGroup.variants.lastIndex) {
                                        HorizontalDivider(
                                            color = cs.outlineVariant.copy(alpha = 0.3f),
                                            modifier = Modifier.padding(horizontal = 14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Paired Audio Track picker (when selected video variant is video-only)
                    if (!audioOnlySelected &&
                        selectedVariant != null &&
                        !selectedVariant.hasMuxedAudio &&
                        matchingAudioTracks.isNotEmpty()
                    ) {
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = cs.surfaceContainerHigh,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .clickable {
                                    HapticUtil.performTabSelect(context, view)
                                    showAudioPicker = !showAudioPicker
                                },
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_music_rounded),
                                        contentDescription = null,
                                        tint = cs.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Audio Track (Auto-Paired)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                        Text(
                                            text = selectedAudioTrack?.label ?: "Best Audio",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (matchingAudioTracks.size > 1) {
                                        Text(
                                            text = if (showAudioPicker) "Hide" else "Change",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = cs.primary,
                                        )
                                    }
                                }
                                AnimatedVisibility(visible = showAudioPicker && matchingAudioTracks.size > 1) {
                                    Column(modifier = Modifier.padding(bottom = 8.dp)) {
                                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
                                        matchingAudioTracks.forEach { track ->
                                            val active = track.id == selectedAudioTrack?.id
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable(enabled = track.isDownloadable) {
                                                        HapticUtil.performTabSelect(context, view)
                                                        selectedAudioId = track.id
                                                        showAudioPicker = false
                                                    }
                                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    text = track.label,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (active) cs.primary else cs.onSurface,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                if (active) {
                                                    Icon(
                                                        painter = painterResource(R.drawable.ic_check),
                                                        contentDescription = null,
                                                        tint = cs.primary,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Audio-Only section
                    val downloadableAudios = remember(activeGroup) {
                        activeGroup.audioTracks.filter { it.isDownloadable }
                    }
                    if (downloadableAudios.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "Audio Only",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
                        )
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = cs.surfaceContainerLow,
                            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                downloadableAudios.take(4).forEachIndexed { idx, track ->
                                    val isSelected = audioOnlySelected && track.id == selectedAudioTrack?.id
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(if (isSelected) cs.primaryContainer.copy(alpha = 0.45f) else Color.Transparent)
                                            .clickable {
                                                HapticUtil.performTabSelect(context, view)
                                                audioOnlySelected = true
                                                selectedAudioId = track.id
                                            }
                                            .padding(horizontal = 14.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_music_rounded),
                                            contentDescription = null,
                                            tint = if (isSelected) cs.primary else cs.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = track.label,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = cs.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val meta = listOfNotNull(
                                                track.codecFamily.takeIf { it.isNotBlank() },
                                                if (track.bitrateKbps > 0) "${track.bitrateKbps} kbps" else null,
                                                formatIdmBytes(track.exactSizeBytes).takeIf { it.isNotBlank() },
                                            ).joinToString(" · ")
                                            if (meta.isNotBlank()) {
                                                Text(
                                                    text = meta,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cs.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        if (isSelected) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_check),
                                                contentDescription = null,
                                                tint = cs.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                    if (idx < downloadableAudios.take(4).lastIndex) {
                                        HorizontalDivider(
                                            color = cs.outlineVariant.copy(alpha = 0.3f),
                                            modifier = Modifier.padding(horizontal = 14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Container selector (Auto | MP4 | MKV for video; Auto | M4A | OPUS for audio-only)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Container",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp, bottom = 5.dp),
                    )
                    val containerOptions = if (audioOnlySelected) {
                        listOf("Default" to "Auto", "m4a" to "M4A", "opus" to "OPUS")
                    } else {
                        listOf("Default" to "Auto", "mp4" to "MP4", "mkv" to "MKV")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        containerOptions.forEachIndexed { idx, (value, label) ->
                            ToggleButton(
                                checked = container.equals(value, ignoreCase = true),
                                onCheckedChange = {
                                    if (!container.equals(value, ignoreCase = true)) {
                                        HapticUtil.performTabSelect(context, view)
                                        container = value
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shapes = when (idx) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    containerOptions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                colors = ToggleButtonDefaults.colors(
                                    containerColor = cs.surfaceContainerHigh,
                                    contentColor = cs.onSurfaceVariant,
                                    checkedContainerColor = cs.secondaryContainer,
                                    checkedContentColor = cs.onSecondaryContainer,
                                ),
                            ) {
                                Text(label, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }

            // Sticky bottom action bar with gradient scrim (hidden on empty state to avoid duplicate buttons)
            val stickyGroup = activeGroup
            if (stickyGroup != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    cs.surface.copy(alpha = 0f),
                                    cs.surface.copy(alpha = 0.96f),
                                    cs.surface,
                                )
                            )
                        )
                        .padding(
                            start = 20.dp,
                            end = 20.dp,
                            top = 14.dp,
                            bottom = 14.dp + navBottomDp,
                        ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                onSwitchToYtDlp()
                            },
                            shape = RoundedCornerShape(22.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            modifier = Modifier.height(48.dp),
                        ) {
                            Text(
                                text = "yt-dlp",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Button(
                            onClick = {
                                HapticUtil.performToggle(context, view)
                                val safeCookies = if (!allowOutsideAppCookies && cookieSource == CbCookieSource.APP_COOKIES) {
                                    CbCookieSource.TAB_COOKIES
                                } else {
                                    cookieSource
                                }
                                onSubmit(
                                    CbVortexSubmission(
                                        group = stickyGroup,
                                        selectedVariant = if (audioOnlySelected) null else selectedVariant,
                                        selectedAudioTrack = selectedAudioTrack,
                                        audioOnly = audioOnlySelected,
                                        title = editableTitle.trim().ifBlank { host },
                                        destination = if (audioOnlySelected) CbDownloadDestination.REGULAR_DOWNLOADS else destination,
                                        connections = connections,
                                        container = container,
                                        cookieSource = safeCookies,
                                    )
                                )
                            },
                            enabled = canDownloadNow,
                            shape = RoundedCornerShape(22.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.primary,
                                contentColor = cs.onPrimary,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(if (isVaultMode) R.drawable.ic_lock else R.drawable.ic_download_rounded),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            val label = when {
                                !canDownloadNow -> "Select Stream"
                                isVaultMode -> "Download to Vault"
                                audioOnlySelected -> "Download Audio"
                                else -> "Download ${selectedVariant?.label.orEmpty()}".trim()
                            }
                            Text(
                                text = label,
                                fontWeight = FontWeight.Bold,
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

@Composable
private fun IdmVariantRow(
    variant: IdmVideoVariant,
    selected: Boolean,
    isDark: Boolean,
    onSelect: () -> Unit,
    onTryYtDlp: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isBlockedDrm = variant.drmStatus.isBlocked
    val isBlockedLive = variant.isLive
    val isEnabled = variant.isDownloadable

    val drmBg = if (isDark) Color(0xFF3E2900) else Color(0xFFFFF3CD)
    val drmFg = if (isDark) Color(0xFFFFD54F) else Color(0xFF7A4B00)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                when {
                    selected && isEnabled -> cs.primaryContainer.copy(alpha = 0.48f)
                    else -> Color.Transparent
                }
            )
            .clickable(enabled = isEnabled, onClick = onSelect)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Selection / lock indicator
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(
                    when {
                        isBlockedDrm -> drmBg
                        selected && isEnabled -> cs.primary
                        else -> cs.surfaceContainerHighest
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isBlockedDrm -> Icon(
                    painter = painterResource(R.drawable.ic_lock),
                    contentDescription = "DRM protected",
                    tint = drmFg,
                    modifier = Modifier.size(13.dp),
                )
                selected && isEnabled -> Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    tint = cs.onPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = variant.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    color = if (isEnabled) cs.onSurface else cs.onSurfaceVariant,
                )
                if (variant.isHdr) {
                    IdmMiniBadge("HDR", cs.tertiaryContainer, cs.onTertiaryContainer)
                }
                if (variant.protocolBadge.isNotBlank()) {
                    IdmMiniBadge(variant.protocolBadge, cs.surfaceContainerHighest, cs.onSurfaceVariant)
                }
                if (isBlockedLive) {
                    IdmMiniBadge("LIVE", cs.errorContainer, cs.onErrorContainer)
                }
                if (variant.drmStatus == IdmDrmStatus.HLS_AES_128) {
                    IdmMiniBadge("AES-128", cs.secondaryContainer, cs.onSecondaryContainer)
                }
            }
            val detailLine = when {
                isBlockedDrm -> "DRM protected (${drmFriendlyName(variant.drmStatus)}) — cannot download"
                isBlockedLive -> "Live streams are not supported yet — try yt-dlp"
                else -> buildList {
                    if (variant.codecFamily.isNotBlank()) add(variant.codecFamily)
                    if (variant.bandwidthBps > 0L) add(formatIdmBitrate(variant.bandwidthBps))
                    val size = when {
                        variant.exactSizeBytes > 0L -> formatIdmBytes(variant.exactSizeBytes)
                        variant.estimatedSizeBytes > 0L -> "~${formatIdmBytes(variant.estimatedSizeBytes)}"
                        else -> ""
                    }
                    if (size.isNotBlank()) add(size)
                }.joinToString(" · ")
            }
            if (detailLine.isNotBlank()) {
                Text(
                    text = detailLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isBlockedDrm) drmFg else cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isBlockedLive) {
            TextButton(
                onClick = onTryYtDlp,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("Try yt-dlp", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun IdmMiniBadge(text: String, bg: Color, fg: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bg,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
            color = fg,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

private fun drmFriendlyName(status: IdmDrmStatus): String = when (status) {
    IdmDrmStatus.DRM_WIDEVINE -> "Widevine"
    IdmDrmStatus.DRM_PLAYREADY -> "PlayReady"
    IdmDrmStatus.DRM_FAIRPLAY -> "FairPlay"
    IdmDrmStatus.DRM_UNKNOWN -> "Encrypted"
    else -> ""
}

private fun formatIdmBytes(bytes: Long): String {
    if (bytes <= 0L) return ""
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        else -> String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
    }
}

private fun formatIdmBitrate(bps: Long): String {
    if (bps <= 0L) return ""
    val mbps = bps / 1_000_000.0
    return if (mbps >= 1.0) {
        String.format(Locale.US, "%.1f Mbps", mbps)
    } else {
        "${(bps / 1000L).coerceAtLeast(1L)} kbps"
    }
}

private fun formatIdmDuration(sec: Long): String {
    if (sec <= 0L) return ""
    val h = sec / 3600L
    val m = (sec % 3600L) / 60L
    val s = sec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%d:%02d", m, s)
    }
}
