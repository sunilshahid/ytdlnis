package com.deniscerri.ytdl.ui.compose.downloadcard

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.YtdlBottomSheet
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil

/**
 * M3 Expressive SponsorBlock category selector sheet replacing old AlertDialog multi-choice list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SponsorBlockCategoriesDialog(
    selectedFilters: List<String>,
    onConfirm: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion

    val entries = stringArrayResource(R.array.sponsorblock_settings_entries).toList()
    val values = stringArrayResource(R.array.sponsorblock_settings_values).toList()

    var activeFilters by remember(selectedFilters) { mutableStateOf(selectedFilters.toSet()) }

    val sheetSurface = MaterialTheme.colorScheme.surfaceContainerLow

    YtdlBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Select SponsorBlock",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        activeFilters = if (activeFilters.size == values.size) emptySet() else values.toSet()
                    }
                ) {
                    Text(
                        if (activeFilters.size == values.size) stringResource(R.string.clear)
                        else stringResource(R.string.select_all)
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            Box(modifier = Modifier.fillMaxWidth()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    contentPadding = PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(entries) { idx, label ->
                        val filterValue = values.getOrNull(idx) ?: return@itemsIndexed
                        val checked = activeFilters.contains(filterValue)
                        val isFirst = idx == 0
                        val isLast = idx == entries.lastIndex
                        val shape = RoundedCornerShape(
                            topStart = if (isFirst) 28.dp else 4.dp,
                            topEnd = if (isFirst) 28.dp else 4.dp,
                            bottomStart = if (isLast) 28.dp else 4.dp,
                            bottomEnd = if (isLast) 28.dp else 4.dp,
                        )
                        val interaction = remember { MutableInteractionSource() }
                        val toggle = {
                            HapticUtil.performToggle(context, view)
                            activeFilters = if (checked) activeFilters - filterValue else activeFilters + filterValue
                        }

                        Surface(
                            shape = shape,
                            color = if (checked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .bouncyPressScale(interaction, reduceMotion = reduceMotion)
                                .clip(shape)
                                .clickable(
                                    interactionSource = interaction,
                                    indication = ripple(bounded = true),
                                    onClick = toggle,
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
                                    text = label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 12.dp),
                                )
                                YtdlSwitch(
                                    checked = checked,
                                    onCheckedChange = { toggle() },
                                )
                            }
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(14.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                0.0f to sheetSurface,
                                1.0f to sheetSurface.copy(alpha = 0f),
                            )
                        )
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(16.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                0.0f to sheetSurface.copy(alpha = 0f),
                                1.0f to sheetSurface,
                            )
                        )
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onDismiss()
                    },
                    shape = CircleShape,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.cancel))
                }
                Button(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onConfirm(values.filter { activeFilters.contains(it) })
                    },
                    shape = CircleShape,
                    modifier = Modifier.weight(1.3f),
                ) {
                    Text(stringResource(R.string.ok))
                }
            }
        }
    }
}
