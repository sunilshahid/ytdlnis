package com.deniscerri.ytdl.cb.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.Icon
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
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbCookieSource
import com.deniscerri.ytdl.cb.CbDomainMatcher
import com.deniscerri.ytdl.cb.CbDownloadDestination
import com.deniscerri.ytdl.cb.CbEncryptedSettings
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil
import java.util.Locale

data class CbDownloadSubmission(
    val targetUrl: String,
    val pageUrl: String,
    val title: String,
    val destination: CbDownloadDestination,
    val quality: Int,
    val audioOnly: Boolean,
    val container: String,
    val cookieSource: CbCookieSource,
    val isDirectStream: Boolean,
    val openFullDownloader: Boolean = false,
    val selectedFormatId: String? = null,
    val selectedAudioFormatId: String? = null,
)

/**
 * Material 3 Expressive Confidential Download Sheet matching outside YTDLnis's
 * [com.deniscerri.ytdl.ui.compose.downloadcard.DownloadConfigSheet]:
 * - Custom drag handle, 84x56 RAM thumbnail header, connected Video/Audio ToggleButton group,
 *   morphing Private Vault & Tab RAM Cookies quick tiles, primary FormatSelectorPill with inline
 *   expandable real/quick format picker, segmented M3E container & collapsible Advanced group,
 *   and sticky bottom gradient Cancel / Download bar.
 * - Zero Room DB writes and zero Picasso disk caching when saving to Private Vault.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CbDownloadSheet(
    pageUrl: String,
    pageTitle: String,
    detectedMedia: List<CbDetectedMedia>,
    preselectedDirectUrl: String?,
    settings: CbEncryptedSettings,
    privateVaultInitialized: Boolean,
    isFetchingMetadata: Boolean,
    fetchedInfo: CbFetchedMediaInfo?,
    fetchError: String?,
    onRequestFetch: (CbCookieSource) -> Unit,
    onSkipFetch: () -> Unit,
    onOpenDownloadSettings: () -> Unit,
    onSubmit: (CbDownloadSubmission) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = themeConfig.reduceMotion
    val cs = MaterialTheme.colorScheme

    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    var destination by remember(privateVaultInitialized, settings.downloadDestination) {
        mutableStateOf(
            if (settings.downloadDestination == CbDownloadDestination.PRIVATE_VAULT && privateVaultInitialized) {
                CbDownloadDestination.PRIVATE_VAULT
            } else {
                CbDownloadDestination.REGULAR_DOWNLOADS
            }
        )
    }
    var audioOnly by remember {
        mutableStateOf(
            settings.directPresetAudioOnly && destination == CbDownloadDestination.REGULAR_DOWNLOADS
        )
    }
    var quality by remember { mutableIntStateOf(settings.directPresetQuality) }
    var selectedFetchedFormatId by remember(fetchedInfo?.url) { mutableStateOf<String?>(null) }
    var selectedAudioFormatId by remember(fetchedInfo?.url) { mutableStateOf<String?>(null) }
    var cookieSource by remember { mutableStateOf(CbCookieSource.TAB_COOKIES) }
    var selectedStreamUrl by remember(preselectedDirectUrl) { mutableStateOf(preselectedDirectUrl) }
    var showFormatPicker by remember { mutableStateOf(false) }
    var showAudioTrackPicker by remember { mutableStateOf(false) }
    var showAdvanced by remember(preselectedDirectUrl) { mutableStateOf(!preselectedDirectUrl.isNullOrBlank()) }
    var customTitle by remember(pageTitle) { mutableStateOf(pageTitle) }
    var container by remember { mutableStateOf("Default") }

    LaunchedEffect(settings.allowOutsideAppCookies) {
        if (!settings.allowOutsideAppCookies && cookieSource == CbCookieSource.APP_COOKIES) {
            cookieSource = CbCookieSource.TAB_COOKIES
        }
    }

    // Update custom title automatically when fetched metadata arrives (unless user edited it).
    LaunchedEffect(fetchedInfo?.title) {
        val fetchedTitle = fetchedInfo?.title?.trim().orEmpty()
        if (fetchedTitle.isNotEmpty() && (customTitle.isBlank() || customTitle == pageTitle)) {
            customTitle = fetchedTitle
        }
    }

    val host = remember(pageUrl) { CbDomainMatcher.extractHostFromUrl(pageUrl).ifBlank { "Web Media" } }
    val fetchedVideoFormats = remember(fetchedInfo) {
        fetchedInfo?.formats?.filter { !it.isAudioOnly }.orEmpty()
    }
    val fetchedAudioFormats = remember(fetchedInfo) {
        fetchedInfo?.formats?.filter { it.isAudioOnly }.orEmpty()
    }
    val isVaultMode = destination == CbDownloadDestination.PRIVATE_VAULT
    val usingFetchedFormats = selectedStreamUrl == null &&
        fetchedInfo != null &&
        ((!audioOnly && fetchedVideoFormats.isNotEmpty()) || (audioOnly && fetchedAudioFormats.isNotEmpty()))

    val activeVideoFormat = remember(selectedFetchedFormatId, fetchedVideoFormats) {
        selectedFetchedFormatId?.let { id -> fetchedVideoFormats.firstOrNull { it.formatId == id } }
    }
    val activeAudioFormat = remember(selectedFetchedFormatId, selectedAudioFormatId, audioOnly, fetchedAudioFormats) {
        val targetId = if (audioOnly) selectedFetchedFormatId else selectedAudioFormatId
        targetId?.let { id -> fetchedAudioFormats.firstOrNull { it.formatId == id } }
    }

    val primaryPillTitle = when {
        selectedStreamUrl != null -> {
            val stream = detectedMedia.firstOrNull { it.url == selectedStreamUrl }
            "Direct ${stream?.kind ?: "Media"} stream"
        }
        audioOnly && activeAudioFormat != null -> activeAudioFormat.label
        audioOnly -> "Best Audio"
        activeVideoFormat != null -> activeVideoFormat.label
        quality > 0 -> if (quality == 2160) "4K (2160p)" else "${quality}p"
        else -> stringResource(R.string.best_quality)
    }

    val primaryPillSubtitle = when {
        selectedStreamUrl != null -> "Direct stream · Tap Advanced to switch"
        audioOnly && activeAudioFormat != null -> {
            val sizeTxt = formatCompactSize(activeAudioFormat.filesizeBytes)
            listOfNotNull(
                activeAudioFormat.ext.uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
                sizeTxt.takeIf { it.isNotBlank() },
                "Tap to change",
            ).joinToString(" · ")
        }
        audioOnly -> {
            if (fetchedAudioFormats.isNotEmpty()) "${fetchedAudioFormats.size} tracks available · Tap to choose"
            else "Best available audio · Tap to choose"
        }
        activeVideoFormat != null -> {
            val sizeTxt = formatCompactSize(activeVideoFormat.filesizeBytes)
            listOfNotNull(
                activeVideoFormat.codecLabel.takeIf { it.isNotBlank() },
                activeVideoFormat.protocolLabel.takeIf { it.isNotBlank() },
                activeVideoFormat.ext.uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
                sizeTxt.takeIf { it.isNotBlank() },
                "Tap to change",
            ).distinctBy { it.uppercase(Locale.ROOT) }.joinToString(" · ")
        }
        usingFetchedFormats -> "${fetchedVideoFormats.size} formats ready · Tap to choose"
        else -> "Auto ceiling · Tap to choose resolution"
    }

    val expandEnter = if (reduceMotion) {
        fadeIn(snap())
    } else {
        expandVertically(
            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
            expandFrom = Alignment.Top,
        ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec())
    }
    val expandExit = if (reduceMotion) {
        fadeOut(snap())
    } else {
        shrinkVertically(
            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
            shrinkTowards = Alignment.Top,
        ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec())
    }

    fun submitNow(openFullDownloader: Boolean) {
        val chosenUrl = selectedStreamUrl ?: pageUrl
        val isDirect = selectedStreamUrl != null
        val chosenFmt = if (!isDirect) selectedFetchedFormatId else null
        val chosenAudioFmt = if (!isDirect && !audioOnly) selectedAudioFormatId else null
        onSubmit(
            CbDownloadSubmission(
                targetUrl = chosenUrl,
                pageUrl = pageUrl,
                title = customTitle.trim().ifBlank { fetchedInfo?.title?.ifBlank { host } ?: host },
                destination = destination,
                // MED-09: Direct streams carry a fixed media URL — never apply an unrelated ceiling.
                quality = if (isDirect) 0 else quality,
                audioOnly = audioOnly,
                container = container,
                cookieSource = if (!settings.allowOutsideAppCookies && cookieSource == CbCookieSource.APP_COOKIES) {
                    CbCookieSource.TAB_COOKIES
                } else {
                    cookieSource
                },
                isDirectStream = isDirect,
                openFullDownloader = openFullDownloader,
                selectedFormatId = chosenFmt,
                selectedAudioFormatId = chosenAudioFmt,
            )
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(cs.surface),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 112.dp),
            ) {
                // Drag handle matching outside DownloadConfigSheet
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(cs.primary.copy(alpha = 0.45f)),
                )
                Spacer(Modifier.height(16.dp))

                // Header: 84x56 RAM thumbnail + 2-line title + uploader/duration
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val thumbBmp = fetchedInfo?.thumbnail?.takeIf { !it.isRecycled }
                    if (thumbBmp != null) {
                        Image(
                            bitmap = thumbBmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(width = 84.dp, height = 56.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(cs.surfaceContainerHighest),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(width = 84.dp, height = 56.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(cs.primaryContainer.copy(alpha = 0.72f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isFetchingMetadata) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.2.dp,
                                    color = cs.primary,
                                )
                            } else {
                                Icon(
                                    painter = painterResource(
                                        if (audioOnly) R.drawable.ic_music_rounded else R.drawable.ic_video_rounded
                                    ),
                                    contentDescription = null,
                                    tint = cs.onPrimaryContainer,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        val displayTitle = fetchedInfo?.title?.takeIf { it.isNotBlank() }
                            ?: pageTitle.ifBlank { host }
                        Text(
                            text = displayTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val metaLine = remember(fetchedInfo, host) {
                            if (fetchedInfo != null) {
                                buildList {
                                    fetchedInfo.uploader.takeIf { it.isNotBlank() }?.let { add(it) }
                                    if (fetchedInfo.durationSec > 0L) add(formatDuration(fetchedInfo.durationSec))
                                    if (isEmpty()) add(host)
                                }.joinToString(" · ")
                            } else {
                                host
                            }
                        }
                        Text(
                            text = metaLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Inline fetching / error / quick-fetch strip
                if (isFetchingMetadata) {
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = cs.secondaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = cs.primary,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Fetching formats in RAM…",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = cs.onSecondaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onSkipFetch) {
                                Text("Skip", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                } else if (!fetchError.isNullOrBlank() && fetchedInfo == null && selectedStreamUrl == null) {
                    val isCookieError = fetchError.contains("bot detection", ignoreCase = true) ||
                        fetchError.contains("cookies required", ignoreCase = true) ||
                        fetchError.contains("sign-in", ignoreCase = true) ||
                        fetchError.contains("no enabled outside cookies", ignoreCase = true)
                    val isMissingOutside = fetchError.contains("no enabled outside cookies", ignoreCase = true)
                    val canOfferOutsideShortcut = isCookieError &&
                        !isMissingOutside &&
                        settings.allowOutsideAppCookies &&
                        cookieSource != CbCookieSource.APP_COOKIES
                    val canOfferSettingsShortcut = isCookieError &&
                        !isMissingOutside &&
                        !settings.allowOutsideAppCookies
                    val displayError = when {
                        canOfferOutsideShortcut ->
                            "$fetchError — sign in on this tab or switch to App Cookies"
                        canOfferSettingsShortcut ->
                            "$fetchError — sign in on this tab, or enable Outside App Cookies in Settings"
                        else -> fetchError
                    }
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (isCookieError) cs.errorContainer.copy(alpha = 0.65f) else cs.surfaceContainerHigh,
                        border = if (isCookieError) BorderStroke(1.dp, cs.error.copy(alpha = 0.32f)) else null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (canOfferOutsideShortcut || canOfferSettingsShortcut) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 6.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        painter = painterResource(R.drawable.baseline_error_24),
                                        contentDescription = null,
                                        tint = cs.error,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = displayError,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = cs.onErrorContainer,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(onClick = { onRequestFetch(cookieSource) }) {
                                        Text(
                                            "Retry",
                                            fontWeight = FontWeight.SemiBold,
                                            color = cs.onErrorContainer,
                                        )
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    if (canOfferOutsideShortcut) {
                                        FilledTonalButton(
                                            onClick = {
                                                HapticUtil.performToggle(context, view)
                                                cookieSource = CbCookieSource.APP_COOKIES
                                                onRequestFetch(CbCookieSource.APP_COOKIES)
                                            },
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                            colors = ButtonDefaults.filledTonalButtonColors(
                                                containerColor = cs.error,
                                                contentColor = cs.onError,
                                            ),
                                        ) {
                                            Text(
                                                "Use App Cookies",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    } else {
                                        FilledTonalButton(
                                            onClick = {
                                                HapticUtil.performTabSelect(context, view)
                                                onOpenDownloadSettings()
                                            },
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                            colors = ButtonDefaults.filledTonalButtonColors(
                                                containerColor = cs.error,
                                                contentColor = cs.onError,
                                            ),
                                        ) {
                                            Text(
                                                "Settings",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (isCookieError) {
                                    Icon(
                                        painter = painterResource(R.drawable.baseline_error_24),
                                        contentDescription = null,
                                        tint = cs.error,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    text = displayError,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (isCookieError) FontWeight.Medium else FontWeight.Normal,
                                    color = if (isCookieError) cs.onErrorContainer else cs.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { onRequestFetch(cookieSource) }) {
                                    Text(
                                        "Retry",
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isCookieError) cs.onErrorContainer else cs.primary,
                                    )
                                }
                            }
                        }
                    }
                } else if (fetchedInfo == null && selectedStreamUrl == null) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Quick presets (Don't fetch data)",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        TextButton(onClick = { onRequestFetch(cookieSource) }) {
                            Text("Fetch formats", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Connected M3E Type Selector (Video | Audio), matching outside DownloadConfigSheet
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    ToggleButton(
                        checked = !audioOnly,
                        onCheckedChange = {
                            if (audioOnly) {
                                HapticUtil.performTabSelect(context, view)
                                audioOnly = false
                                selectedFetchedFormatId = null
                                showFormatPicker = false
                                if (container.lowercase(Locale.ROOT) in setOf("mp3", "m4a", "opus")) {
                                    container = "Default"
                                }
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
                            painter = painterResource(R.drawable.ic_video_rounded),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.video),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    ToggleButton(
                        checked = audioOnly,
                        onCheckedChange = {
                            if (!audioOnly) {
                                HapticUtil.performTabSelect(context, view)
                                audioOnly = true
                                destination = CbDownloadDestination.REGULAR_DOWNLOADS
                                selectedFetchedFormatId = null
                                selectedAudioFormatId = null
                                showFormatPicker = false
                                showAudioTrackPicker = false
                                if (container.lowercase(Locale.ROOT) in setOf("mp4", "mkv")) {
                                    container = "Default"
                                }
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
                            painter = painterResource(R.drawable.ic_music_rounded),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.audio),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Morphing M3E Quick Tiles: Private Vault & Tab RAM Cookies (exact ConfigQuickTile motion)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CbQuickTile(
                        iconRes = R.drawable.ic_lock,
                        label = "Private Vault",
                        selected = isVaultMode,
                        enabled = privateVaultInitialized,
                        reduceMotion = reduceMotion,
                        onClick = {
                            HapticUtil.performToggle(context, view)
                            if (isVaultMode) {
                                destination = CbDownloadDestination.REGULAR_DOWNLOADS
                            } else {
                                destination = CbDownloadDestination.PRIVATE_VAULT
                                if (audioOnly) {
                                    audioOnly = false
                                    selectedFetchedFormatId = null
                                    if (container.lowercase(Locale.ROOT) in setOf("mp3", "m4a", "opus")) {
                                        container = "Default"
                                    }
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    CbCookieSourceTile(
                        cookieSource = cookieSource,
                        allowOutsideAppCookies = settings.allowOutsideAppCookies,
                        reduceMotion = reduceMotion,
                        onClick = {
                            HapticUtil.performToggle(context, view)
                            cookieSource = if (settings.allowOutsideAppCookies) {
                                when (cookieSource) {
                                    CbCookieSource.TAB_COOKIES -> CbCookieSource.APP_COOKIES
                                    CbCookieSource.APP_COOKIES -> CbCookieSource.NO_COOKIES
                                    CbCookieSource.NO_COOKIES -> CbCookieSource.TAB_COOKIES
                                }
                            } else {
                                if (cookieSource == CbCookieSource.TAB_COOKIES) {
                                    CbCookieSource.NO_COOKIES
                                } else {
                                    CbCookieSource.TAB_COOKIES
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }

                // Explicit warning notice whenever outside Cookie Center cookies are selected
                AnimatedVisibility(
                    visible = cookieSource == CbCookieSource.APP_COOKIES && settings.allowOutsideAppCookies,
                    enter = expandEnter,
                    exit = expandExit,
                ) {
                    val isDarkSurface = cs.surface.luminance() < 0.5f
                    val warnBg = if (isDarkSurface) Color(0xFF452D00) else Color(0xFFFFF3CD)
                    val warnFg = if (isDarkSurface) Color(0xFFFFD54F) else Color(0xFF5D3A00)
                    val warnBorder = if (isDarkSurface) Color(0xFFFFB74D).copy(alpha = 0.55f) else Color(0xFFD98200).copy(alpha = 0.5f)
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = warnBg,
                        border = BorderStroke(1.dp, warnBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.baseline_error_24),
                                contentDescription = null,
                                tint = warnFg,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Using outside Cookie Center cookies for $host only — linked to your main app account.",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = warnFg,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Section header + destination indicator
                CbSectionHeader(
                    title = if (audioOnly) stringResource(R.string.audio) else stringResource(R.string.video),
                    trailing = {
                        Surface(
                            shape = CircleShape,
                            color = if (isVaultMode) cs.primaryContainer.copy(alpha = 0.7f) else cs.surfaceContainerHigh,
                        ) {
                            Text(
                                text = if (isVaultMode) "Encrypted Vault" else "Regular Downloads",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isVaultMode) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    },
                )

                // Large Format Selector Pill (matching outside FormatSelectorPill pixel-for-pixel)
                CbFormatSelectorPill(
                    titleText = primaryPillTitle,
                    subtitleText = primaryPillSubtitle,
                    isAudio = audioOnly,
                    expanded = showFormatPicker,
                    reduceMotion = reduceMotion,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        if (selectedStreamUrl != null) {
                            showAdvanced = true
                        } else {
                            showFormatPicker = !showFormatPicker
                            if (showFormatPicker) showAudioTrackPicker = false
                        }
                    },
                )

                // Inline expandable Format Picker directly below the pill
                AnimatedVisibility(
                    visible = showFormatPicker && selectedStreamUrl == null,
                    enter = expandEnter,
                    exit = expandExit,
                ) {
                    Column(modifier = Modifier.padding(top = 8.dp)) {
                        CbSegmentedGroup(cornerRadius = 22.dp) {
                            if (usingFetchedFormats && !audioOnly) {
                                CbFormatChoiceRow(
                                    title = stringResource(R.string.best_quality),
                                    subtitle = "Auto highest compatible video",
                                    selected = selectedFetchedFormatId == null && quality == 0,
                                    reduceMotion = reduceMotion,
                                    onClick = {
                                        HapticUtil.performTabSelect(context, view)
                                        selectedFetchedFormatId = null
                                        quality = 0
                                        showFormatPicker = false
                                    },
                                )
                                fetchedVideoFormats.forEach { fmt ->
                                    val sizeTxt = formatCompactSize(fmt.filesizeBytes)
                                    val detail = listOfNotNull(
                                        fmt.codecLabel.takeIf { it.isNotBlank() },
                                        fmt.protocolLabel.takeIf { it.isNotBlank() },
                                        fmt.ext.uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
                                        sizeTxt.ifBlank { if (fmt.protocolLabel.isNotBlank()) "Stream" else null },
                                    ).distinctBy { it.uppercase(Locale.ROOT) }.joinToString(" · ")
                                    CbFormatChoiceRow(
                                        title = fmt.label,
                                        subtitle = detail.ifBlank { "Video stream" },
                                        selected = selectedFetchedFormatId == fmt.formatId,
                                        reduceMotion = reduceMotion,
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            selectedFetchedFormatId = fmt.formatId
                                            quality = fmt.height
                                            showFormatPicker = false
                                        },
                                    )
                                }
                            } else if (usingFetchedFormats && audioOnly) {
                                CbFormatChoiceRow(
                                    title = "Best Audio",
                                    subtitle = "Auto highest bitrate audio",
                                    selected = selectedFetchedFormatId == null,
                                    reduceMotion = reduceMotion,
                                    onClick = {
                                        HapticUtil.performTabSelect(context, view)
                                        selectedFetchedFormatId = null
                                        showFormatPicker = false
                                    },
                                )
                                fetchedAudioFormats.forEach { fmt ->
                                    val detail = listOfNotNull(
                                        fmt.ext.uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
                                        formatCompactSize(fmt.filesizeBytes).takeIf { it.isNotBlank() },
                                    ).joinToString(" · ")
                                    CbFormatChoiceRow(
                                        title = fmt.label,
                                        subtitle = detail.ifBlank { "Audio stream" },
                                        selected = selectedFetchedFormatId == fmt.formatId,
                                        reduceMotion = reduceMotion,
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            selectedFetchedFormatId = fmt.formatId
                                            showFormatPicker = false
                                        },
                                    )
                                }
                            } else if (!audioOnly) {
                                val presets = listOf(
                                    0 to ("Best Quality" to "Highest available resolution"),
                                    2160 to ("4K (2160p)" to "Ultra HD ceiling"),
                                    1080 to ("1080p" to "Full HD ceiling"),
                                    720 to ("720p" to "HD ceiling · balanced size"),
                                    480 to ("480p" to "SD · compact file size"),
                                    360 to ("360p" to "Low data mode"),
                                )
                                presets.forEach { (q, labels) ->
                                    CbFormatChoiceRow(
                                        title = labels.first,
                                        subtitle = labels.second,
                                        selected = selectedFetchedFormatId == null && quality == q,
                                        reduceMotion = reduceMotion,
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            selectedFetchedFormatId = null
                                            quality = q
                                            showFormatPicker = false
                                        },
                                    )
                                }
                            } else {
                                CbFormatChoiceRow(
                                    title = "Best Audio",
                                    subtitle = "Highest available audio track",
                                    selected = true,
                                    reduceMotion = reduceMotion,
                                    onClick = {
                                        HapticUtil.performTabSelect(context, view)
                                        selectedFetchedFormatId = null
                                        showFormatPicker = false
                                    },
                                )
                            }
                        }
                    }
                }

                // Secondary Audio Track Pill in Video mode when real audio tracks are available
                AnimatedVisibility(
                    visible = !audioOnly && selectedStreamUrl == null && fetchedAudioFormats.isNotEmpty(),
                    enter = expandEnter,
                    exit = expandExit,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Spacer(Modifier.height(8.dp))
                        val audioTitle = activeAudioFormat?.label ?: stringResource(R.string.best_quality)
                        val audioSub = activeAudioFormat?.let { fmt ->
                            listOfNotNull(
                                fmt.ext.uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
                                formatCompactSize(fmt.filesizeBytes).takeIf { it.isNotBlank() },
                                "Tap to change",
                            ).joinToString(" · ")
                        } ?: "Best audio · Tap to choose track"

                        CbFormatSelectorPill(
                            titleText = audioTitle,
                            subtitleText = audioSub,
                            isAudio = true,
                            expanded = showAudioTrackPicker,
                            reduceMotion = reduceMotion,
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                showAudioTrackPicker = !showAudioTrackPicker
                                if (showAudioTrackPicker) showFormatPicker = false
                            },
                        )

                        AnimatedVisibility(
                            visible = showAudioTrackPicker,
                            enter = expandEnter,
                            exit = expandExit,
                        ) {
                            Column(modifier = Modifier.padding(top = 8.dp)) {
                                CbSegmentedGroup(cornerRadius = 22.dp) {
                                    CbFormatChoiceRow(
                                        title = "Best Audio (Auto)",
                                        subtitle = "Automatically pair best audio stream",
                                        selected = selectedAudioFormatId == null,
                                        reduceMotion = reduceMotion,
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            selectedAudioFormatId = null
                                            showAudioTrackPicker = false
                                        },
                                    )
                                    fetchedAudioFormats.forEach { fmt ->
                                        val detail = listOfNotNull(
                                            fmt.ext.uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
                                            formatCompactSize(fmt.filesizeBytes).takeIf { it.isNotBlank() },
                                        ).joinToString(" · ")
                                        CbFormatChoiceRow(
                                            title = fmt.label,
                                            subtitle = detail.ifBlank { "Audio track" },
                                            selected = selectedAudioFormatId == fmt.formatId,
                                            reduceMotion = reduceMotion,
                                            onClick = {
                                                HapticUtil.performTabSelect(context, view)
                                                selectedAudioFormatId = fmt.formatId
                                                showAudioTrackPicker = false
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Segmented M3E Options Group (Container + Collapsible Advanced)
                CbSegmentedGroup {
                    CbRowSurface(reduceMotion = reduceMotion) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                            Text(
                                text = "Container",
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            val containerOptions = if (audioOnly) {
                                listOf("Default", "mp3", "m4a", "opus")
                            } else {
                                listOf("Default", "mp4", "mkv")
                            }
                            CbConnectedOptionGroup(
                                options = containerOptions,
                                selectedOption = container,
                                labelTransform = {
                                    if (it.equals("Default", ignoreCase = true)) "Default"
                                    else it.uppercase(Locale.ROOT)
                                },
                                onSelect = { container = it },
                            )
                        }
                    }

                    // Collapsible Advanced Header Row
                    val advSummary = buildList {
                        if (customTitle.isNotBlank() && customTitle != pageTitle && customTitle != fetchedInfo?.title) {
                            add("Custom title")
                        }
                        if (detectedMedia.isNotEmpty() || !preselectedDirectUrl.isNullOrBlank()) {
                            val total = detectedMedia.size + if (!preselectedDirectUrl.isNullOrBlank() && detectedMedia.none { it.url == preselectedDirectUrl }) 1 else 0
                            add("$total direct stream${if (total == 1) "" else "s"}")
                        }
                        if (!isVaultMode) add("Full downloader")
                    }.joinToString(" · ").ifBlank { "Title, streams & more" }

                    val advArrowRot by animateFloatAsState(
                        targetValue = if (showAdvanced) 90f else 0f,
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "cbAdvancedArrow",
                    )

                    CbRowSurface(
                        reduceMotion = reduceMotion,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            showAdvanced = !showAdvanced
                        },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(cs.primaryContainer.copy(alpha = 0.8f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_tune),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = cs.onPrimaryContainer,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Advanced",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = advSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(20.dp)
                                    .alpha(0.7f)
                                    .graphicsLayer { rotationZ = advArrowRot },
                                tint = cs.onSurfaceVariant,
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = showAdvanced,
                        enter = expandEnter,
                        exit = expandExit,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            CbRowSurface(reduceMotion = reduceMotion) {
                                Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                                    OutlinedTextField(
                                        value = customTitle,
                                        onValueChange = { customTitle = it },
                                        label = { Text("Custom title") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(16.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }

                            if (detectedMedia.isNotEmpty() || !preselectedDirectUrl.isNullOrBlank()) {
                                CbRowSurface(reduceMotion = reduceMotion) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = "Media source",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = cs.onSurfaceVariant,
                                        )
                                        SourceChoiceRow(
                                            selected = selectedStreamUrl == null,
                                            title = "Page URL via yt-dlp (Recommended)",
                                            subtitle = host,
                                            onClick = { selectedStreamUrl = null },
                                        )
                                        val streams = buildList {
                                            if (!preselectedDirectUrl.isNullOrBlank() &&
                                                detectedMedia.none { it.url == preselectedDirectUrl }
                                            ) {
                                                add(CbDetectedMedia(url = preselectedDirectUrl, kind = "DIRECT", isManifest = false))
                                            }
                                            addAll(detectedMedia.take(5))
                                        }
                                        streams.forEach { stream ->
                                            val sizeLabel = if (stream.contentLength > 0L) {
                                                val mb = stream.contentLength / (1024.0 * 1024.0)
                                                " · %.1f MB".format(Locale.US, mb)
                                            } else ""
                                            SourceChoiceRow(
                                                selected = selectedStreamUrl == stream.url,
                                                title = "Direct ${stream.kind} stream$sizeLabel",
                                                subtitle = stream.url.substringAfter("://").take(54),
                                                onClick = {
                                                    selectedStreamUrl = stream.url
                                                    selectedFetchedFormatId = null
                                                    selectedAudioFormatId = null
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            if (!isVaultMode) {
                                CbRowSurface(
                                    reduceMotion = reduceMotion,
                                    onClick = {
                                        HapticUtil.performTabSelect(context, view)
                                        submitNow(openFullDownloader = true)
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(cs.secondaryContainer),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_download_rounded),
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                                tint = cs.onSecondaryContainer,
                                            )
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Open in Full YTDLnis Downloader",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            Text(
                                                text = "Subtitles, SponsorBlock, Cut, Lyrics & Schedule",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Icon(
                                            painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp).alpha(0.6f),
                                            tint = cs.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    text = when {
                        isVaultMode && cookieSource == CbCookieSource.APP_COOKIES ->
                            "Encrypted Vault · outside cookies scoped to $host only"
                        isVaultMode && cookieSource == CbCookieSource.NO_COOKIES ->
                            "Zero-disk encrypted stream · anonymous (no cookies)"
                        isVaultMode ->
                            "Zero-disk encrypted stream · never logged to history"
                        else ->
                            "Handed to Regular Downloads · uses main app cookie settings"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }

            // Sticky Settings-style Bottom Gradient Bar (Cancel + Download / Save to Vault)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0.00f to cs.surface.copy(alpha = 0.00f),
                            0.32f to cs.surface.copy(alpha = 0.92f),
                            1.00f to cs.surface,
                        )
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onDismiss()
                        },
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                    Button(
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            submitNow(openFullDownloader = false)
                        },
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1.5f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(
                                if (isVaultMode) R.drawable.ic_lock else R.drawable.ic_download_rounded
                            ),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (isVaultMode) "Save to Vault" else stringResource(R.string.download),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CbQuickTile(
    @DrawableRes iconRes: Int,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val cs = MaterialTheme.colorScheme

    val cornerRadius by animateDpAsState(
        targetValue = if (selected) 32.dp else 14.dp,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "cbQuickTileCorner",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (!reduceMotion && selected) 1.08f else 1f,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "cbQuickTileIconScale",
    )
    val containerColor by animateColorAsState(
        targetValue = if (selected) cs.primary else cs.surfaceContainerHigh,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "cbQuickTileBg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) cs.onPrimary else cs.onSurfaceVariant,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "cbQuickTileFg",
    )

    Surface(
        modifier = modifier
            .height(52.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion, enabled = enabled)
            .semantics {
                contentDescription = label
                role = Role.Switch
            },
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        contentColor = contentColor,
        border = if (!selected) BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)) else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true),
                    onClick = onClick,
                )
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier
                    .size(19.dp)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    },
                tint = contentColor,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CbCookieSourceTile(
    cookieSource: CbCookieSource,
    allowOutsideAppCookies: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val cs = MaterialTheme.colorScheme
    val isDarkSurface = cs.surface.luminance() < 0.5f

    val effectiveSource = if (!allowOutsideAppCookies && cookieSource == CbCookieSource.APP_COOKIES) {
        CbCookieSource.TAB_COOKIES
    } else {
        cookieSource
    }
    val isActivePill = effectiveSource != CbCookieSource.NO_COOKIES
    val isOutsideWarning = effectiveSource == CbCookieSource.APP_COOKIES

    val targetContainer = when (effectiveSource) {
        CbCookieSource.TAB_COOKIES -> cs.primary
        CbCookieSource.APP_COOKIES -> if (isDarkSurface) Color(0xFF4E3400) else Color(0xFFFFECB3)
        CbCookieSource.NO_COOKIES -> cs.surfaceContainerHigh
    }
    val targetContent = when (effectiveSource) {
        CbCookieSource.TAB_COOKIES -> cs.onPrimary
        CbCookieSource.APP_COOKIES -> if (isDarkSurface) Color(0xFFFFD54F) else Color(0xFF5D3A00)
        CbCookieSource.NO_COOKIES -> cs.onSurfaceVariant
    }
    val borderStroke = when (effectiveSource) {
        CbCookieSource.TAB_COOKIES -> null
        CbCookieSource.APP_COOKIES -> BorderStroke(
            1.dp,
            if (isDarkSurface) Color(0xFFFFB74D).copy(alpha = 0.7f) else Color(0xFFD98200).copy(alpha = 0.6f),
        )
        CbCookieSource.NO_COOKIES -> BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f))
    }
    val label = when (effectiveSource) {
        CbCookieSource.TAB_COOKIES -> "Tab Cookies"
        CbCookieSource.APP_COOKIES -> "App Cookies"
        CbCookieSource.NO_COOKIES -> "No Cookies"
    }
    val iconRes = if (isOutsideWarning) R.drawable.baseline_error_24 else R.drawable.baseline_cookie_24

    val cornerRadius by animateDpAsState(
        targetValue = if (isActivePill) 32.dp else 14.dp,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "cbCookieTileCorner",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (!reduceMotion && isActivePill) 1.08f else 1f,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "cbCookieTileIconScale",
    )
    val containerColor by animateColorAsState(
        targetValue = targetContainer,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "cbCookieTileBg",
    )
    val contentColor by animateColorAsState(
        targetValue = targetContent,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "cbCookieTileFg",
    )

    Surface(
        modifier = modifier
            .height(52.dp)
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion, enabled = true)
            .semantics {
                contentDescription = label
                role = Role.Button
            },
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        contentColor = contentColor,
        border = borderStroke,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true),
                    onClick = onClick,
                )
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier
                    .size(19.dp)
                    .alpha(if (effectiveSource == CbCookieSource.NO_COOKIES) 0.55f else 1f)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    },
                tint = contentColor,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (isActivePill) FontWeight.Bold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CbFormatSelectorPill(
    titleText: String,
    subtitleText: String,
    isAudio: Boolean,
    expanded: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val cs = MaterialTheme.colorScheme
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "cbFormatPillChevron",
    )

    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = cs.primaryContainer,
        contentColor = cs.onPrimaryContainer,
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.25f)),
        interactionSource = interactionSource,
        modifier = Modifier
            .fillMaxWidth()
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(cs.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(if (isAudio) R.drawable.ic_music_rounded else R.drawable.ic_video_rounded),
                    contentDescription = null,
                    modifier = Modifier.size(19.dp),
                    tint = cs.onPrimary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = cs.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onPrimaryContainer.copy(alpha = 0.82f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                contentDescription = null,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer { rotationZ = chevronRot },
                tint = cs.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun CbFormatChoiceRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    CbRowSurface(
        reduceMotion = reduceMotion,
        containerColor = if (selected) cs.primaryContainer.copy(alpha = 0.65f) else cs.surfaceContainer,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) cs.onPrimaryContainer.copy(alpha = 0.82f) else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = "Selected",
                    tint = cs.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CbConnectedOptionGroup(
    options: List<String>,
    selectedOption: String,
    labelTransform: (String) -> String = { it.uppercase(Locale.ROOT) },
    onSelect: (String) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { index, option ->
            val isSelected = selectedOption.equals(option, ignoreCase = true)
            val shapes = when (index) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }
            ToggleButton(
                checked = isSelected,
                onCheckedChange = {
                    HapticUtil.performTabSelect(context, view)
                    onSelect(option)
                },
                modifier = Modifier.weight(1f),
                shapes = shapes,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                colors = ToggleButtonDefaults.colors(
                    containerColor = cs.surfaceContainerHigh,
                    contentColor = cs.onSurfaceVariant,
                    checkedContainerColor = cs.primaryContainer,
                    checkedContentColor = cs.onPrimaryContainer,
                ),
            ) {
                Text(
                    text = labelTransform(option),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}

@Composable
private fun CbSectionHeader(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 2.dp, top = 4.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        trailing?.invoke()
    }
}

@Composable
private fun CbSegmentedGroup(
    cornerRadius: androidx.compose.ui.unit.Dp = 28.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(cornerRadius)),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

@Composable
private fun CbRowSurface(
    reduceMotion: Boolean,
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surfaceContainer,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .bouncyPressScale(
                interactionSource = interactionSource,
                reduceMotion = reduceMotion,
                enabled = onClick != null,
            ),
        shape = RoundedCornerShape(4.dp),
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            interactionSource = interactionSource,
                            indication = ripple(bounded = true),
                            onClick = onClick,
                        )
                    } else Modifier
                ),
        ) {
            content()
        }
    }
}

@Composable
private fun SourceChoiceRow(
    selected: Boolean,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) cs.primaryContainer.copy(alpha = 0.55f) else cs.surface,
        border = if (selected) BorderStroke(1.5.dp, cs.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun formatDuration(totalSec: Long): String {
    if (totalSec <= 0L) return ""
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%d:%02d", m, s)
    }
}

private fun formatCompactSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    val mb = bytes / (1024.0 * 1024.0)
    return when {
        mb >= 1024.0 -> String.format(Locale.US, "%.2f GB", mb / 1024.0)
        mb >= 10.0 -> String.format(Locale.US, "%.0f MB", mb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        else -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }
}
