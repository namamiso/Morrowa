package app.morrowa

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import app.morrowa.data.AlarmRepository
import app.morrowa.data.HabitRepository
import app.morrowa.data.ToDoRepository
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MorrowaAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AlarmScheduler.ACTION_ALARM -> handleItemAlarm(context, intent)
            AlarmScheduler.ACTION_INCOMPLETE_HABIT -> handleIncompleteHabit(context)
        }
    }

    private fun handleItemAlarm(context: Context, intent: Intent) {
        val targetType = intent.getStringExtra(AlarmScheduler.EXTRA_TARGET_TYPE) ?: return
        val targetId = intent.getLongExtra(AlarmScheduler.EXTRA_TARGET_ID, -1L)
        if (targetId == -1L) return

        val result = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val alarm = AlarmRepository(context).getAlarm(targetType, targetId)
                if (alarm == null || !alarm.isEnabled) return@launch
                // The title is read now, not taken from the intent, so a rename is picked up.
                val title = titleIfDueToday(context, targetType, targetId)
                if (
                    title != null &&
                    NotificationManagerCompat.from(context).areNotificationsEnabled()
                ) {
                    NotificationHelper.createChannels(context)
                    val notifId = AlarmScheduler.alarmRequestCode(targetType, targetId)
                    NotificationHelper.showAlarmNotification(context, notifId, title, targetType)
                }
                // Re-arm for tomorrow even when today was skipped.
                AlarmScheduler.scheduleAlarm(
                    context = context,
                    alarmId = AlarmScheduler.alarmRequestCode(targetType, targetId),
                    targetType = targetType,
                    targetId = targetId,
                    title = title ?: intent.getStringExtra(AlarmScheduler.EXTRA_TITLE).orEmpty(),
                    hour = alarm.hour,
                    minute = alarm.minute,
                )
            } finally {
                result.finish()
            }
        }
    }

    /**
     * The item's title when its alarm should ring today, else null.
     * Habit: only on a day its rule targets, and not once it is checked off.
     * ToDo: every day without a scheduled date, otherwise on that date only.
     */
    private suspend fun titleIfDueToday(context: Context, targetType: String, targetId: Long): String? =
        when (targetType) {
            AlarmRepository.TYPE_HABIT -> {
                val repo = HabitRepository(context)
                val habit = repo.getHabit(targetId)
                val today = HabitDay.today()
                if (
                    habit != null &&
                    habit.deletedAt == null &&
                    !habit.isArchived &&
                    targetId in repo.getTargetHabitIds(today) &&
                    !repo.isCompleted(targetId, today)
                ) {
                    habit.name
                } else {
                    null
                }
            }
            AlarmRepository.TYPE_TODO -> {
                val todo = ToDoRepository(context).getTodo(targetId)
                val scheduledDate = todo?.scheduledDate
                if (
                    todo != null &&
                    todo.deletedAt == null &&
                    (scheduledDate == null || scheduledDate.isTodayInJst())
                ) {
                    todo.title
                } else {
                    null
                }
            }
            else -> null
        }

    private fun Long.isTodayInJst(): Boolean {
        val zone = ZoneId.of("Asia/Tokyo")
        return Instant.ofEpochMilli(this).atZone(zone).toLocalDate() == LocalDate.now(zone)
    }

    private fun handleIncompleteHabit(context: Context) {
        val result = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val today = HabitDay.today()
                val repo = HabitRepository(context)
                val activeHabits = repo.getActiveHabitsOnce()
                val completions = repo.getCompletionsByDayOnce(today)
                val completedIds = completions.map { it.habitId }.toSet()
                val targetIds = repo.getTargetHabitIds(today)
                val incompleteCount = activeHabits.count {
                    it.id in targetIds && it.id !in completedIds
                }

                if (
                    incompleteCount > 0 &&
                    NotificationManagerCompat.from(context).areNotificationsEnabled()
                ) {
                    NotificationHelper.createChannels(context)
                    NotificationHelper.showIncompleteHabitNotification(context, incompleteCount)
                }

                AlarmScheduler.scheduleIncompleteHabitNotification(context)
            } finally {
                result.finish()
            }
        }
    }
}
