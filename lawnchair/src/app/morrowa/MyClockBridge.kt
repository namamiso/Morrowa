package app.morrowa

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.room.InvalidationTracker
import app.morrowa.data.AlarmEntity
import app.morrowa.data.AlarmRepository
import app.morrowa.data.MorrowaDatabase
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Hands the Habit / ToDo alarms to MyClock (the Fossify Clock fork, `app.morrowa.clock`) when it
 * is installed, so that they ring through a real alarm clock instead of a morrowa notification.
 *
 * morrowa's own `alarms` table stays the source of truth. [syncAll] makes MyClock's alarms with
 * source "morrowa" match it: one MyClock alarm per enabled item alarm, addressed by an external id
 * ("HABIT:12", "TODO:7"). Only fields that differ are written, so that things the user changed
 * inside MyClock (ringing style, a manual skip) are left alone.
 *
 * MyClock guards its provider with a `signature` permission: this only works while both apps are
 * signed with the same key.
 */
object MyClockBridge {
    private const val TAG = "MyClockBridge"
    private const val SOURCE = "morrowa"

    // Release build first, then the debug build (which carries the ".debug" suffix).
    private val PACKAGES = listOf("app.morrowa.clock", "app.morrowa.clock.debug")

    // Field names of MyClock's provider (ExternalAlarms.kt in MyClock).
    private const val ID = "id"
    private const val EXTERNAL_ID = "external_id"
    private const val TIME_IN_MINUTES = "time_in_minutes"
    private const val DAYS = "days"
    private const val MONTH_DAYS = "month_days"
    private const val DATE = "date"
    private const val START_DATE = "start_date"
    private const val END_DATE = "end_date"
    private const val IS_ENABLED = "is_enabled"
    private const val LABEL = "label"
    private const val RING_MODE = "ring_mode"
    private const val SKIP_TODAY = "skip_today"

    private const val RING_MODE_NOTIFICATION = "1"
    private const val EVERY_DAY = 0b1111111

    private const val PREFS = "morrowa_myclock_bridge"
    private const val KEY_SKIPPED_DAY = "skipped_day"
    private const val KEY_SKIPPED_IDS = "skipped_ids"

    private const val SYNC_DELAY_MILLIS = 500L
    private val ZONE: ZoneId = ZoneId.of("Asia/Tokyo")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private var pendingSync: Job? = null
    private var isObserving = false

    /** The provider of the installed MyClock, or null when MyClock is missing or not reachable. */
    private fun alarmsUri(context: Context): Uri? {
        val pm = context.packageManager
        return PACKAGES.firstNotNullOfOrNull { pkg ->
            val authority = "$pkg.alarms"
            if (pm.resolveContentProvider(authority, 0) != null) Uri.parse("content://$authority/alarms") else null
        }
    }

    fun isAvailable(context: Context): Boolean = alarmsUri(context) != null

    /**
     * Starts following changes to habits, rules, completions, ToDos and alarms; each change is
     * passed on to MyClock shortly afterwards. Safe to call more than once.
     */
    @Synchronized
    fun startObserving(context: Context) {
        if (isObserving) return
        isObserving = true
        val appContext = context.applicationContext
        val db = MorrowaDatabase.INSTANCE.get(appContext)
        db.invalidationTracker.addObserver(
            object : InvalidationTracker.Observer("habits", "habit_rules", "habit_completions", "todos", "alarms") {
                override fun onInvalidated(tables: Set<String>) {
                    requestSync(appContext)
                }
            },
        )
    }

    /** Syncs soon; several requests in quick succession become one sync. */
    @Synchronized
    fun requestSync(context: Context) {
        val appContext = context.applicationContext
        pendingSync?.cancel()
        pendingSync = scope.launch {
            delay(SYNC_DELAY_MILLIS)
            MorrowaAlarmRescheduler.rescheduleAll(appContext)
        }
    }

    /**
     * Makes MyClock's morrowa alarms match morrowa's enabled item alarms.
     * @return false when MyClock could not be used; the caller then falls back to morrowa's own notifications.
     */
    suspend fun syncAll(context: Context): Boolean = syncMutex.withLock {
        val appContext = context.applicationContext
        val uri = alarmsUri(appContext) ?: return false
        try {
            val wanted = buildWantedAlarms(appContext)
            val existing = queryExisting(appContext, uri) ?: return false
            val resolver = appContext.contentResolver

            wanted.forEach { (externalId, alarm) ->
                val current = existing[externalId]
                if (current == null) {
                    val values = ContentValues().apply {
                        put("source", SOURCE)
                        put(EXTERNAL_ID, externalId)
                        // Until now these were plain notifications, so that is how they start out.
                        put(RING_MODE, RING_MODE_NOTIFICATION)
                        alarm.fields.forEach { (key, value) -> put(key, value) }
                    }
                    resolver.insert(uri, values)
                } else {
                    val changed = alarm.fields.filter { (key, value) -> current[key] != value }.toMutableMap()
                    if (alarm.isOneTime) {
                        // MyClock switches a one-time alarm off once it has rung. Leave it off,
                        // unless the ToDo was moved to another day or time.
                        if (DATE in changed || TIME_IN_MINUTES in changed) {
                            changed[IS_ENABLED] = "1"
                        } else {
                            changed.remove(IS_ENABLED)
                        }
                    }
                    if (changed.isNotEmpty()) {
                        val values = ContentValues().apply {
                            changed.forEach { (key, value) -> put(key, value) }
                        }
                        resolver.update(itemUri(uri, current.getValue(ID)), values, null, null)
                    }
                }
            }

            existing.filterKeys { it !in wanted }.values.forEach { stale ->
                resolver.delete(itemUri(uri, stale.getValue(ID)), null, null)
            }

            syncSkips(appContext, uri, wanted)
            true
        } catch (e: SecurityException) {
            // Signed with a different key than MyClock: the provider refuses us.
            Log.w(TAG, "MyClock refused access; falling back to morrowa notifications", e)
            false
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "MyClock did not accept an alarm; falling back to morrowa notifications", e)
            false
        }
    }

    private class WantedAlarm(val fields: Map<String, String>, val isDoneToday: Boolean) {
        val isOneTime get() = fields[DATE].orEmpty().isNotEmpty()
    }

    private suspend fun buildWantedAlarms(context: Context): Map<String, WantedAlarm> {
        val db = MorrowaDatabase.INSTANCE.get(context)
        val habitDao = db.habitDao()
        val todoDao = db.todoDao()
        val habitDay = HabitDay.today()
        val doneToday = habitDao.getCompletionsByDayOnce(habitDay).map { it.habitId }.toSet()
        val today = LocalDate.now(ZONE)

        val wanted = LinkedHashMap<String, WantedAlarm>()
        db.alarmDao().getEnabledAlarms().forEach { alarm ->
            val fields = when (alarm.targetType) {
                AlarmRepository.TYPE_HABIT -> habitFields(habitDao, alarm)
                AlarmRepository.TYPE_TODO -> todoFields(todoDao, alarm, today)
                else -> null
            } ?: return@forEach
            wanted[externalId(alarm)] = WantedAlarm(
                fields = fields,
                isDoneToday = alarm.targetType == AlarmRepository.TYPE_HABIT && alarm.targetId in doneToday,
            )
        }
        return wanted
    }

    /** null = this habit should have no alarm in MyClock (trashed, archived, or without a current rule). */
    private suspend fun habitFields(habitDao: app.morrowa.data.HabitDao, alarm: AlarmEntity): Map<String, String>? {
        val habit = habitDao.getHabit(alarm.targetId) ?: return null
        if (habit.deletedAt != null || habit.isArchived) return null
        val rule = habitDao.getCurrentRuleOnce(habit.id) ?: return null

        var days = 0
        var monthDays = 0
        when (rule.ruleType) {
            HabitFrequency.RULE_DAILY -> days = EVERY_DAY
            // morrowa: 1 = Monday ... 7 = Sunday (0 also means Sunday). MyClock: Monday is bit 0.
            HabitFrequency.RULE_WEEKLY -> days = HabitFrequency.parseIntList(rule.weekdays)
                .map { if (it == 0) 7 else it }
                .filter { it in 1..7 }
                .fold(0) { bits, day -> bits or (1 shl (day - 1)) }
            HabitFrequency.RULE_MONTHLY -> monthDays = HabitFrequency.parseIntList(rule.monthDays)
                .filter { it in 1..31 }
                .fold(0) { bits, day -> bits or (1 shl (day - 1)) }
            else -> return null
        }
        if (days == 0 && monthDays == 0) return null

        return baseFields(alarm, habit.name) + mapOf(
            DAYS to days.toString(),
            MONTH_DAYS to monthDays.toString(),
            DATE to "",
            START_DATE to rule.startDate,
            END_DATE to rule.endDate.orEmpty(),
        )
    }

    /** null = this ToDo should have no alarm in MyClock (trashed, or its day has passed). */
    private suspend fun todoFields(
        todoDao: app.morrowa.data.ToDoDao,
        alarm: AlarmEntity,
        today: LocalDate,
    ): Map<String, String>? {
        val todo = todoDao.getTodo(alarm.targetId) ?: return null
        if (todo.deletedAt != null) return null
        val date = todo.scheduledDate?.let { Instant.ofEpochMilli(it).atZone(ZONE).toLocalDate() }
        if (date != null && date.isBefore(today)) return null

        return baseFields(alarm, todo.title) + mapOf(
            // Without a scheduled date a ToDo reminds every day, as before.
            DAYS to (if (date == null) EVERY_DAY else 0).toString(),
            MONTH_DAYS to "0",
            DATE to date?.toString().orEmpty(),
            START_DATE to "",
            END_DATE to "",
        )
    }

    private fun baseFields(alarm: AlarmEntity, label: String) = mapOf(
        TIME_IN_MINUTES to (alarm.hour * 60 + alarm.minute).toString(),
        IS_ENABLED to "1",
        LABEL to label,
    )

    private fun externalId(alarm: AlarmEntity) = "${alarm.targetType}:${alarm.targetId}"

    private fun itemUri(alarmsUri: Uri, id: String): Uri = Uri.withAppendedPath(alarmsUri, id)

    /** external id -> column values as text, for every alarm MyClock holds for morrowa. */
    private fun queryExisting(context: Context, uri: Uri): Map<String, Map<String, String>>? {
        val query = uri.buildUpon().appendQueryParameter("source", SOURCE).build()
        val cursor = context.contentResolver.query(query, null, null, null, null) ?: return null
        return cursor.use {
            val rows = HashMap<String, Map<String, String>>()
            while (it.moveToNext()) {
                val row = HashMap<String, String>()
                for (index in 0 until it.columnCount) {
                    row[it.getColumnName(index)] = it.getString(index).orEmpty()
                }
                rows[row[EXTERNAL_ID].orEmpty()] = row
            }
            rows
        }
    }

    /**
     * A habit checked off today should not ring today any more, and should ring again if the
     * check is taken back. We remember which alarms *we* silenced, so that a skip the user set
     * inside MyClock is never undone from here.
     */
    private fun syncSkips(context: Context, uri: Uri, wanted: Map<String, WantedAlarm>) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val today = LocalDate.now(ZONE).toString()
        val skipped = if (prefs.getString(KEY_SKIPPED_DAY, null) == today) {
            prefs.getStringSet(KEY_SKIPPED_IDS, emptySet()).orEmpty().toMutableSet()
        } else {
            // Yesterday's skips have run out on their own in MyClock.
            mutableSetOf()
        }

        val resolver = context.contentResolver
        wanted.forEach { (externalId, alarm) ->
            val wasSkipped = externalId in skipped
            if (alarm.isDoneToday == wasSkipped) return@forEach
            val values = ContentValues().apply { put(SKIP_TODAY, if (alarm.isDoneToday) "1" else "0") }
            val itemUri = uri.buildUpon().appendPath("external").appendPath(SOURCE).appendPath(externalId).build()
            resolver.update(itemUri, values, null, null)
            if (alarm.isDoneToday) skipped.add(externalId) else skipped.remove(externalId)
        }
        skipped.retainAll(wanted.keys)

        prefs.edit()
            .putString(KEY_SKIPPED_DAY, today)
            .putStringSet(KEY_SKIPPED_IDS, skipped)
            .apply()
    }
}
