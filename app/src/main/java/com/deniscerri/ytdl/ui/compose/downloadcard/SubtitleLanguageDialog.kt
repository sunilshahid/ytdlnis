package com.deniscerri.ytdl.ui.compose.downloadcard

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.YtdlBottomSheet
import com.deniscerri.ytdl.util.HapticUtil

/**
 * Subtitle language picker sheet replacing `subtitle_dialog.xml` (A21).
 *
 * Uses [YtdlBottomSheet] by default when hosted inside Compose screens so it opens as an overlay
 * sheet rather than pushing the underlying config sheet down; [useModalSheet] = false stays supported
 * for legacy `BottomSheetDialog` callers in `UiUtil`.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SubtitleLanguageDialog(
    currentValue: String,
    availableSubtitles: List<String> = emptyList(),
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    useModalSheet: Boolean = true,
) {
    val context = LocalContext.current
    val view = LocalView.current
    var languages by remember(currentValue) { mutableStateOf(currentValue) }
    val scrollState = rememberScrollState()

    val commonPresets = remember {
        listOf(".*-orig", "en", "es", "fr", "de", "it", "pt", "ru", "ja", "ko", "zh", "all")
    }

    val sheetBody: @Composable () -> Unit = {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .verticalScroll(scrollState)
        ) {
            if (!useModalSheet) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                )
                Spacer(modifier = Modifier.height(16.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.subtitle_languages),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                TextButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        val browserIntent = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/yt-dlp/yt-dlp#subtitle-options")
                        )
                        context.startActivity(browserIntent)
                    }
                ) {
                    Text("Help (?)")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = languages,
                onValueChange = { languages = it },
                label = { Text(stringResource(R.string.subtitle_languages)) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            if (availableSubtitles.isNotEmpty()) {
                Text(
                    text = "Available Subtitles",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    availableSubtitles.forEach { sub ->
                        FilterChip(
                            selected = languages.contains(sub),
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                languages = if (languages.isBlank() || languages == ".*-orig") {
                                    sub
                                } else if (!languages.contains(sub)) {
                                    "$languages,$sub"
                                } else {
                                    languages
                                }
                            },
                            label = { Text(sub) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            Text(
                text = "Presets",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                commonPresets.forEach { preset ->
                    FilterChip(
                        selected = languages == preset,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            languages = if (preset == "all") "all" else preset
                        },
                        label = { Text(preset) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onDismiss()
                    },
                    shape = CircleShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.cancel))
                }
                Button(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onConfirm(languages.trim())
                    },
                    shape = CircleShape,
                    modifier = Modifier.weight(1.5f)
                ) {
                    Text(stringResource(R.string.ok))
                }
            }
        }
    }

    if (useModalSheet) {
        YtdlBottomSheet(onDismissRequest = onDismiss) {
            sheetBody()
        }
    } else {
        sheetBody()
    }
}
