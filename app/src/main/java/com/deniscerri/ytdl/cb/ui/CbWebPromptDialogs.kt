package com.deniscerri.ytdl.cb.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.R
import java.util.Calendar
import java.util.Locale

data class CbWebChoiceItem(
    val id: String,
    val label: String,
    val selected: Boolean,
    val disabled: Boolean,
    val isGroupHeader: Boolean,
    val isSeparator: Boolean,
    val indentLevel: Int = 0,
)

enum class CbWebDateTimeKind {
    DATE,
    TIME,
    DATETIME_LOCAL,
    MONTH,
    WEEK,
}

sealed class CbWebPromptRequest {
    abstract val onDismiss: () -> Unit

    data class Choice(
        val title: String,
        val message: String,
        val isMultiple: Boolean,
        val isMenu: Boolean,
        val choices: List<CbWebChoiceItem>,
        val onConfirmSingle: (String) -> Unit,
        val onConfirmMultiple: (List<String>) -> Unit,
        override val onDismiss: () -> Unit,
    ) : CbWebPromptRequest()

    data class Alert(
        val title: String,
        val message: String,
        override val onDismiss: () -> Unit,
    ) : CbWebPromptRequest()

    data class Confirm(
        val title: String,
        val message: String,
        val onResult: (Boolean) -> Unit,
        override val onDismiss: () -> Unit,
    ) : CbWebPromptRequest()

    data class TextInput(
        val title: String,
        val message: String,
        val defaultValue: String,
        val onConfirm: (String) -> Unit,
        override val onDismiss: () -> Unit,
    ) : CbWebPromptRequest()

    data class DateTime(
        val title: String,
        val kind: CbWebDateTimeKind,
        val defaultValue: String,
        val minValue: String,
        val maxValue: String,
        val onConfirm: (String) -> Unit,
        override val onDismiss: () -> Unit,
    ) : CbWebPromptRequest()
}

@Composable
fun CbWebPromptHost(prompt: CbWebPromptRequest?) {
    if (prompt == null) return
    when (prompt) {
        is CbWebPromptRequest.Choice -> CbWebChoicePromptSheet(prompt)
        is CbWebPromptRequest.Alert -> {
            AlertDialog(
                onDismissRequest = prompt.onDismiss,
                title = { Text(prompt.title.ifBlank { "Page message" }) },
                text = { Text(prompt.message) },
                confirmButton = {
                    TextButton(onClick = prompt.onDismiss) { Text("OK") }
                },
            )
        }
        is CbWebPromptRequest.Confirm -> {
            AlertDialog(
                onDismissRequest = prompt.onDismiss,
                title = { Text(prompt.title.ifBlank { "Confirm" }) },
                text = { Text(prompt.message) },
                confirmButton = {
                    TextButton(onClick = { prompt.onResult(true) }) { Text("OK") }
                },
                dismissButton = {
                    TextButton(onClick = { prompt.onResult(false) }) { Text("Cancel") }
                },
            )
        }
        is CbWebPromptRequest.TextInput -> CbWebTextPromptDialog(prompt)
        is CbWebPromptRequest.DateTime -> CbWebDateTimePromptDialog(prompt)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CbWebChoicePromptSheet(prompt: CbWebPromptRequest.Choice) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val maxListHeight = (LocalConfiguration.current.screenHeightDp * 0.62f).dp
    var selectedIds by remember(prompt) {
        mutableStateOf(
            prompt.choices
                .filter { it.selected && !it.isGroupHeader && !it.isSeparator && !it.disabled }
                .map { it.id }
                .toSet()
        )
    }

    ModalBottomSheet(
        onDismissRequest = prompt.onDismiss,
        sheetState = sheetState,
        modifier = Modifier.statusBarsPadding(),
        containerColor = cs.surface,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(cs.primary.copy(alpha = 0.45f)),
            )
            Spacer(Modifier.height(12.dp))

            val heading = prompt.title.ifBlank {
                if (prompt.isMultiple) "Select options" else "Choose an option"
            }
            Text(
                text = heading,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            if (prompt.message.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = prompt.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
            Spacer(Modifier.height(10.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxListHeight),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(
                    items = prompt.choices,
                    key = { item -> "${item.id}_${item.label}_${item.isGroupHeader}_${item.isSeparator}_${item.indentLevel}" },
                ) { item ->
                    when {
                        item.isSeparator -> {
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 6.dp),
                                color = cs.outlineVariant.copy(alpha = 0.55f),
                            )
                        }
                        item.isGroupHeader -> {
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = cs.primary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = (8 + item.indentLevel * 12).dp,
                                        end = 8.dp,
                                        top = 10.dp,
                                        bottom = 4.dp,
                                    ),
                            )
                        }
                        else -> {
                            val isSelected = if (prompt.isMultiple) {
                                item.id in selectedIds
                            } else {
                                item.selected
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        if (isSelected) cs.primaryContainer.copy(alpha = 0.55f)
                                        else cs.surface
                                    )
                                    .clickable(enabled = !item.disabled) {
                                        if (prompt.isMultiple) {
                                            selectedIds = if (item.id in selectedIds) {
                                                selectedIds - item.id
                                            } else {
                                                selectedIds + item.id
                                            }
                                        } else {
                                            prompt.onConfirmSingle(item.id)
                                        }
                                    }
                                    .padding(
                                        start = (8 + item.indentLevel * 14).dp,
                                        end = 12.dp,
                                        top = 10.dp,
                                        bottom = 10.dp,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (prompt.isMultiple) {
                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = null,
                                        enabled = !item.disabled,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                } else if (!prompt.isMenu) {
                                    RadioButton(
                                        selected = isSelected,
                                        onClick = null,
                                        enabled = !item.disabled,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                }
                                Text(
                                    text = item.label.ifBlank { item.id },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = when {
                                        item.disabled -> cs.onSurface.copy(alpha = 0.38f)
                                        isSelected -> cs.onPrimaryContainer
                                        else -> cs.onSurface
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                if (prompt.isMenu && isSelected) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_check),
                                        contentDescription = null,
                                        tint = cs.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = prompt.onDismiss) {
                    Text("Cancel")
                }
                if (prompt.isMultiple) {
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { prompt.onConfirmMultiple(selectedIds.toList()) },
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Done")
                    }
                }
            }
        }
    }
}

@Composable
private fun CbWebTextPromptDialog(prompt: CbWebPromptRequest.TextInput) {
    var value by remember(prompt) { mutableStateOf(prompt.defaultValue) }
    AlertDialog(
        onDismissRequest = prompt.onDismiss,
        title = { Text(prompt.title.ifBlank { "Input required" }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (prompt.message.isNotBlank()) {
                    Text(prompt.message)
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { prompt.onConfirm(value) }) { Text("OK") }
        },
        dismissButton = {
            TextButton(onClick = prompt.onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun CbWebDateTimePromptDialog(prompt: CbWebPromptRequest.DateTime) {
    val context = LocalContext.current
    var value by remember(prompt) { mutableStateOf(prompt.defaultValue) }
    val formatHint = when (prompt.kind) {
        CbWebDateTimeKind.DATE -> "YYYY-MM-DD"
        CbWebDateTimeKind.TIME -> "HH:MM"
        CbWebDateTimeKind.DATETIME_LOCAL -> "YYYY-MM-DDTHH:MM"
        CbWebDateTimeKind.MONTH -> "YYYY-MM"
        CbWebDateTimeKind.WEEK -> "YYYY-Www"
    }
    val dialogTitle = prompt.title.ifBlank {
        when (prompt.kind) {
            CbWebDateTimeKind.DATE -> "Select date"
            CbWebDateTimeKind.TIME -> "Select time"
            CbWebDateTimeKind.DATETIME_LOCAL -> "Select date & time"
            CbWebDateTimeKind.MONTH -> "Select month"
            CbWebDateTimeKind.WEEK -> "Select week"
        }
    }

    AlertDialog(
        onDismissRequest = prompt.onDismiss,
        title = { Text(dialogTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    label = { Text(formatHint) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (prompt.kind == CbWebDateTimeKind.DATE ||
                    prompt.kind == CbWebDateTimeKind.TIME ||
                    prompt.kind == CbWebDateTimeKind.DATETIME_LOCAL
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (prompt.kind == CbWebDateTimeKind.DATE || prompt.kind == CbWebDateTimeKind.DATETIME_LOCAL) {
                            OutlinedButton(
                                onClick = {
                                    val cal = Calendar.getInstance()
                                    val datePart = value.substringBefore('T')
                                    val parts = datePart.split('-')
                                    val y = parts.getOrNull(0)?.toIntOrNull() ?: cal.get(Calendar.YEAR)
                                    val m = (parts.getOrNull(1)?.toIntOrNull()?.minus(1) ?: cal.get(Calendar.MONTH)).coerceIn(0, 11)
                                    val d = (parts.getOrNull(2)?.toIntOrNull() ?: cal.get(Calendar.DAY_OF_MONTH)).coerceIn(1, 31)
                                    DatePickerDialog(
                                        context,
                                        { _, py, pm, pd ->
                                            val formattedDate = String.format(Locale.US, "%04d-%02d-%02d", py, pm + 1, pd)
                                            value = if (prompt.kind == CbWebDateTimeKind.DATETIME_LOCAL) {
                                                val timePart = value.substringAfter('T', "00:00").ifBlank { "00:00" }
                                                "${formattedDate}T$timePart"
                                            } else {
                                                formattedDate
                                            }
                                        },
                                        y,
                                        m,
                                        d,
                                    ).show()
                                },
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text("Pick date")
                            }
                        }
                        if (prompt.kind == CbWebDateTimeKind.TIME || prompt.kind == CbWebDateTimeKind.DATETIME_LOCAL) {
                            OutlinedButton(
                                onClick = {
                                    val cal = Calendar.getInstance()
                                    val timePart = if (prompt.kind == CbWebDateTimeKind.DATETIME_LOCAL) {
                                        value.substringAfter('T', "")
                                    } else {
                                        value
                                    }
                                    val parts = timePart.split(':')
                                    val h = (parts.getOrNull(0)?.toIntOrNull() ?: cal.get(Calendar.HOUR_OF_DAY)).coerceIn(0, 23)
                                    val min = (parts.getOrNull(1)?.toIntOrNull() ?: cal.get(Calendar.MINUTE)).coerceIn(0, 59)
                                    TimePickerDialog(
                                        context,
                                        { _, ph, pmin ->
                                            val formattedTime = String.format(Locale.US, "%02d:%02d", ph, pmin)
                                            value = if (prompt.kind == CbWebDateTimeKind.DATETIME_LOCAL) {
                                                val datePart = value.substringBefore('T').ifBlank {
                                                    String.format(
                                                        Locale.US,
                                                        "%04d-%02d-%02d",
                                                        cal.get(Calendar.YEAR),
                                                        cal.get(Calendar.MONTH) + 1,
                                                        cal.get(Calendar.DAY_OF_MONTH),
                                                    )
                                                }
                                                "${datePart}T$formattedTime"
                                            } else {
                                                formattedTime
                                            }
                                        },
                                        h,
                                        min,
                                        true,
                                    ).show()
                                },
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text("Pick time")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { prompt.onConfirm(value.trim()) }) { Text("Set") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { prompt.onConfirm("") }) { Text("Clear") }
                TextButton(onClick = prompt.onDismiss) { Text("Cancel") }
            }
        },
    )
}
