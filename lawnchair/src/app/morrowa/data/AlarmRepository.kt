package app.morrowa.data

import android.content.Context
import kotlinx.coroutines.flow.Flow

class AlarmRepository(context: Context) {
    private val db = MorrowaDatabase.INSTANCE.get(context.applicationContext)
    private val dao = db.alarmDao()

    fun getAlarmFlow(targetType: String, targetId: Long): Flow<AlarmEntity?> =
        dao.getAlarmFlow(targetType, targetId)

    suspend fun getAlarm(targetType: String, targetId: Long): AlarmEntity? =
        dao.getAlarm(targetType, targetId)

    suspend fun getEnabledAlarms(): List<AlarmEntity> = dao.getEnabledAlarms()

    suspend fun getAllAlarms(): List<AlarmEntity> = dao.getAllAlarms()

    /**
     * Stores the alarm of one ToDo / Habit. A switched-off alarm keeps its row so the
     * time is remembered; nothing is stored for an item whose alarm was never switched on.
     */
    suspend fun saveAlarm(
        targetType: String,
        targetId: Long,
        hour: Int,
        minute: Int,
        enabled: Boolean,
    ) {
        val existing = dao.getAlarm(targetType, targetId)
        if (existing == null) {
            if (!enabled) return
            dao.insert(
                AlarmEntity(
                    targetType = targetType,
                    targetId = targetId,
                    hour = hour,
                    minute = minute,
                    isEnabled = true,
                ),
            )
        } else if (existing.hour != hour || existing.minute != minute || existing.isEnabled != enabled) {
            dao.update(
                existing.copy(
                    hour = hour,
                    minute = minute,
                    isEnabled = enabled,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun deleteAlarm(targetType: String, targetId: Long) {
        dao.delete(targetType, targetId)
    }

    companion object {
        const val TYPE_HABIT = "HABIT"
        const val TYPE_TODO = "TODO"
    }
}
