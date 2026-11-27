package com.deniscerri.ytdl.ui.downloadcard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.lyrics.LyricsFormat
import com.deniscerri.ytdl.lyrics.LyricsRepository
import com.deniscerri.ytdl.lyrics.model.LyricsCandidate
import com.deniscerri.ytdl.lyrics.model.LyricsQuery
import com.deniscerri.ytdl.ui.compose.components.YtdlBottomSheet
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.host.ComposeSheetFragment
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.Extensions.convertToTimestamp
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.util.extractors.LrcLibUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Lyrics bottom sheet dialog (Phase 5 + M3E Search Upgrade).
 *
 * Replaces `lyrics_sheet.xml`, `lyrics_line_item.xml`, and `lyrics_search_result_item.xml`,
 * and adds online search via [LyricsRepository] (BetterLyrics, LyricsPlus, LRCLIB) directly
 * inside the audio download configuration flow.
 */
class LyricsBottomSheetDialog(
    private val _item: DownloadItem? = null,
    private val urls: String? = null,
    private val onChanged: (() -> Unit)? = null
) : ComposeSheetFragment() {

    @Composable
    override fun Content() {
        val item = _item ?: run {
            dismiss()
            return
        }

        LyricsConfigSheet(
            item = item,
            onDismiss = {
                onChanged?.invoke()
                dismiss()
            },
            onChanged = {
                onChanged?.invoke()
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsConfigSheet(
    item: DownloadItem,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion
    val prefs = item.audioPreferences

    var embedLyrics by remember { mutableStateOf(prefs.embedLyrics) }
    var saveLrc by remember { mutableStateOf(prefs.saveLrc) }
    var embedTtml by remember { mutableStateOf(prefs.embedTtml) }
    var offset by remember { mutableLongStateOf(prefs.lyricsOffset) }
    var customLyricsFile by remember { mutableStateOf(prefs.customLyricsFile) }

    var trackQuery by remember(item.title) { mutableStateOf(item.title) }
    var artistQuery by remember(item.author) { mutableStateOf(item.author) }
    var candidates by remember { mutableStateOf<List<LyricsCandidate>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    var selectedCandidate by remember { mutableStateOf<LyricsCandidate?>(null) }

    var autoLyrics by remember { mutableStateOf<LrcLibUtil.Lyrics?>(null) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(item.title, item.author) {
        isLoading = true
        autoLyrics = withContext(Dispatchers.IO) {
            val chosen = item.audioPreferences.lyricsId
            if (chosen > 0) {
                LrcLibUtil.byId(chosen)
            } else {
                LrcLibUtil.find(
                    item.title,
                    item.author,
                    "",
                    (item.duration.convertToTimestamp() / 1000).toInt()
                )
            }
        }
        isLoading = false
    }

    fun runSearch() {
        val parsedTrack = trackQuery.trim()
        val parsedArtist = artistQuery.trim()
        if ((parsedTrack.isBlank() && parsedArtist.isBlank()) || isSearching) return
        HapticUtil.performTabSelect(context, view)
        isSearching = true
        scope.launch {
            val query = LyricsQuery(
                mediaId = item.url.ifBlank { parsedTrack },
                title = parsedTrack.ifBlank { parsedArtist },
                artist = parsedArtist.ifBlank { null },
                durationMs = item.duration.convertToTimestamp(),
            )
            val found = runCatching { LyricsRepository(context).searchCandidates(query) }.getOrDefault(emptyList())
            candidates = found
            isSearching = false
        }
    }

    YtdlBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = stringResource(R.string.lyrics),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = item.title.ifEmpty { item.url },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Button(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onDismiss()
                    },
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.done))
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Segmented Toggles Group (28 dp outer, 4 dp inner seams, 2 dp gap)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp)),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                LyricsToggleRow(
                    title = stringResource(R.string.embed_lyrics),
                    checked = embedLyrics,
                    reduceMotion = reduceMotion,
                    onToggle = { checked ->
                        embedLyrics = checked
                        prefs.embedLyrics = checked
                        if (!checked) {
                            embedTtml = false
                            prefs.embedTtml = false
                        }
                        onChanged()
                    }
                )
                LyricsToggleRow(
                    title = stringResource(R.string.save_lrc),
                    checked = saveLrc,
                    reduceMotion = reduceMotion,
                    onToggle = { checked ->
                        saveLrc = checked
                        prefs.saveLrc = checked
                        onChanged()
                    }
                )
                LyricsToggleRow(
                    title = stringResource(R.string.embed_ttml),
                    checked = embedTtml,
                    enabled = embedLyrics,
                    reduceMotion = reduceMotion,
                    onToggle = { checked ->
                        embedTtml = checked
                        prefs.embedTtml = checked
                        if (checked && !embedLyrics) {
                            embedLyrics = true
                            prefs.embedLyrics = true
                        }
                        onChanged()
                    }
                )
            }

            // Offset Adjuster
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "${stringResource(R.string.lyrics_offset)}: ${if (offset > 0) "+$offset" else "$offset"} ms",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(-500L to "-500", -100L to "-100", 100L to "+100", 500L to "+500").forEach { (delta, label) ->
                    FilledTonalButton(
                        onClick = {
                            HapticUtil.performStepTick(context, view)
                            offset = (offset + delta).coerceIn(-30_000L, 30_000L)
                            prefs.lyricsOffset = offset
                            onChanged()
                        },
                        shape = CircleShape,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "${label}ms",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            // Lyrics Search (BetterLyrics / LyricsPlus / LRCLIB)
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Search Providers (BetterLyrics · LyricsPlus · LRCLIB)",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = trackQuery,
                onValueChange = { trackQuery = it },
                label = { Text("Track title") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = artistQuery,
                    onValueChange = { artistQuery = it },
                    label = { Text("Artist (optional)") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(
                    onClick = { runSearch() },
                    enabled = !isSearching && (trackQuery.isNotBlank() || artistQuery.isNotBlank()),
                    shape = CircleShape,
                ) {
                    if (isSearching) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_search),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.search))
                    }
                }
            }

            if (candidates.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp)),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    candidates.take(8).forEach { cand ->
                        val isChosen = selectedCandidate == cand
                        val rowInteraction = remember { MutableInteractionSource() }
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = if (isChosen) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .bouncyPressScale(rowInteraction, reduceMotion = reduceMotion)
                                .clickable(
                                    interactionSource = rowInteraction,
                                    indication = ripple(bounded = true),
                                ) {
                                    HapticUtil.performToggle(context, view)
                                    selectedCandidate = cand
                                    scope.launch(Dispatchers.IO) {
                                        val ext = if (cand.format == LyricsFormat.TTML) "ttml" else "lrc"
                                        val file = File(context.cacheDir, "lyrics_picked_${item.id}_${System.currentTimeMillis()}.$ext")
                                        file.writeText(cand.raw, Charsets.UTF_8)
                                        withContext(Dispatchers.Main) {
                                            customLyricsFile = file.absolutePath
                                            prefs.customLyricsFile = file.absolutePath
                                            onChanged()
                                        }
                                    }
                                },
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${cand.artistName.orEmpty()} - ${cand.trackName}".trimStart(' ', '-'),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                    )
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                    ) {
                                        Text(
                                            text = buildString {
                                                append(cand.providerName)
                                                if (cand.hasWordTimings) append(" · Word")
                                                else if (cand.isSynced) append(" · Sync")
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                if (cand.preview.isNotBlank()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = cand.preview,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Lyrics Preview Section
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = if (selectedCandidate != null) "Selected (${selectedCandidate!!.providerName})"
                else if (customLyricsFile.isNotBlank()) "Custom Lyrics File Selected"
                else stringResource(R.string.preview),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(6.dp))

            val pickedCand = selectedCandidate
            if (pickedCand != null) {
                OutlinedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 200.dp),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp)
                    ) {
                        Text(
                            text = "${pickedCand.artistName.orEmpty()} - ${pickedCand.trackName}".trimStart(' ', '-'),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = pickedCand.raw.take(2400),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            } else if (isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                }
            } else {
                val currentLyrics = autoLyrics
                if (currentLyrics != null) {
                    OutlinedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(190.dp),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp)
                        ) {
                            Text(
                                text = "${currentLyrics.artistName} - ${currentLyrics.trackName}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            if (currentLyrics.isSynced) {
                                currentLyrics.synced.forEach { line ->
                                    Text(
                                        text = line.text,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(vertical = 2.dp)
                                    )
                                }
                            } else {
                                Text(
                                    text = currentLyrics.plain,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.lyrics_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun LyricsToggleRow(
    title: String,
    checked: Boolean,
    reduceMotion: Boolean,
    enabled: Boolean = true,
    onToggle: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .bouncyPressScale(interaction, reduceMotion = reduceMotion, enabled = enabled)
            .then(
                if (enabled) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = ripple(bounded = true),
                    ) {
                        HapticUtil.performToggle(context, view)
                        onToggle(!checked)
                    }
                } else Modifier
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            YtdlSwitch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = onToggle,
            )
        }
    }
}
