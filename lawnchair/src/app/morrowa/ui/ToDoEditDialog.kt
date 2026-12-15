package app.morrowa.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.morrowa.data.AlarmEntity
import app.morrowa.data.ToDoEntity
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

private val ToDoEditZoneId = ZoneId.of("Asia/Tokyo")

@Composable
fun ToDoEditDialog(
    initial: ToDoEntity? = null,
    initialAlarm: AlarmEntity? = null,
    onSave: (title: String, memo: String, scheduledDate: Long?, alarm: AlarmDraft) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember(initial?.id) { mutableStateOf(initial?.title.orEmpty()) }
    var memo by remember(initial?.id) { mutableStateOf(initial?.memo.orEmpty()) }
    val initialDate = remember(initial?.id) { initial?.scheduledDate?.toLocalDate() }
    var hasDate by remember(initial?.id) { mutableStateOf(initialDate != null) }
    var date by remember(initial?.id) {
        mutableStateOf(initialDate ?: LocalDate.now(ToDoEditZoneId))
    }
    // Keyed on the stored row so the draft fills in once the alarm has loaded.
    var alarm by remember(initial?.id, initialAlarm?.id, initialAlarm?.updatedAt) {
        mutableStateOf(initialAlarm.toDraft())
    }

    val canSave = title.trim().isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = canSave,
                onClick = {
                    onSave(
                        title.trim(),
                        memo.trim(),
                        if (hasDate) date.toStartOfDayMillis() else null,
                        alarm,
                    )
                },
            ) {
                Text(text = "保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "キャンセル")
            }
        },
        title = {
            Text(text = if (initial == null) "ToDo を追加" else "ToDo を編集")
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(100) },
                    label = { Text(text = "タイトル") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = memo,
                    onValueChange = { memo = it.replace("\n", "").replace("\r", "").take(100) },
                    label = { Text(text = "メモ") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                ScheduledDateSection(
                    enabled = hasDate,
                    date = date,
                    onEnabledChange = { hasDate = it },
                    onDateChange = { date = it },
                )
                AlarmSection(draft = alarm, onChange = { alarm = it })
            }
        },
    )
}

/** "予定日" + on/off switch, and year/month/day scroll wheels while it is on. */
@Composable
private fun ScheduledDateSection(
    enabled: Boolean,
    date: LocalDate,
    onEnabledChange: (Boolean) -> Unit,
    onDateChange: (LocalDate) -> Unit,
) {
    val thisYear = remember { LocalDate.now(ToDoEditZoneId).year }
    val years = remember(thisYear, date.year) {
        (minOf(thisYear - 1, date.year)..maxOf(thisYear + 5, date.year)).toList()
    }
    val daysInMonth = YearMonth.of(date.year, date.monthValue).lengthOfMonth()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "予定日",
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = enabled, onCheckedChange = onEnabledChange)
        }
        if (enabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WheelPicker(
                    labels = years.map { "${it}年" },
                    selectedIndex = years.indexOf(date.year),
                    // withYear / withMonth clamp the day to the end of a shorter month.
                    onSelectedIndexChange = { onDateChange(date.withYear(years[it])) },
                    modifier = Modifier.weight(1.3f),
                )
                WheelPicker(
                    labels = (1..12).map { "${it}月" },
                    selectedIndex = date.monthValue - 1,
                    onSelectedIndexChange = { onDateChange(date.withMonth(it + 1)) },
                    modifier = Modifier.weight(1f),
                )
                WheelPicker(
                    labels = (1..daysInMonth).map { "${it}日" },
                    selectedIndex = date.dayOfMonth - 1,
                    onSelectedIndexChange = { onDateChange(date.withDayOfMonth(it + 1)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private fun Long.toLocalDate(): LocalDate =
    Instant.ofEpochMilli(this).atZone(ToDoEditZoneId).toLocalDate()

private fun LocalDate.toStartOfDayMillis(): Long =
    atStartOfDay(ToDoEditZoneId).toInstant().toEpochMilli()
