package app.morrowa.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.morrowa.data.AlarmEntity

/** The alarm part of an edit modal. Nothing is stored until the modal's save button. */
data class AlarmDraft(
    val enabled: Boolean = false,
    val hour: Int = 8,
    val minute: Int = 0,
)

fun AlarmEntity?.toDraft(): AlarmDraft =
    if (this == null) AlarmDraft() else AlarmDraft(enabled = isEnabled, hour = hour, minute = minute)

private val HourLabels = (0..23).map { "%02d".format(it) }
private val MinuteLabels = (0..59).map { "%02d".format(it) }

/** "アラーム" + on/off switch, and hour/minute scroll wheels while it is on. */
@Composable
fun AlarmSection(
    draft: AlarmDraft,
    onChange: (AlarmDraft) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "アラーム",
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = draft.enabled,
                onCheckedChange = { onChange(draft.copy(enabled = it)) },
            )
        }
        if (draft.enabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WheelPicker(
                    labels = HourLabels,
                    selectedIndex = draft.hour,
                    onSelectedIndexChange = { onChange(draft.copy(hour = it)) },
                    modifier = Modifier.weight(1f),
                )
                Text(text = ":", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                WheelPicker(
                    labels = MinuteLabels,
                    selectedIndex = draft.minute,
                    onSelectedIndexChange = { onChange(draft.copy(minute = it)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
