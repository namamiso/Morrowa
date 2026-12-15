package app.morrowa

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.morrowa.data.AlarmEntity
import app.morrowa.data.AlarmRepository
import app.morrowa.data.ToDoEntity
import app.morrowa.ui.AlarmDraft
import app.morrowa.data.ToDoRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ToDoViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = ToDoRepository(application)
    private val alarmRepository = AlarmRepository(application)

    val activeTodos: StateFlow<List<ToDoEntity>> = repository.getActiveTodos()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList(),
        )

    val deletedTodos: StateFlow<List<ToDoEntity>> = repository.getDeletedTodos()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList(),
        )

    fun addTodo(context: Context, title: String, memo: String, scheduledDate: Long?, alarm: AlarmDraft) {
        viewModelScope.launch {
            val todoId = repository.addTodo(title = title, memo = memo, scheduledDate = scheduledDate)
            applyAlarm(context, todoId, title, alarm)
        }
    }

    fun updateTodo(todo: ToDoEntity) {
        viewModelScope.launch {
            repository.updateTodo(todo)
        }
    }

    fun reorder(orderedIds: List<Long>) {
        viewModelScope.launch {
            repository.reorderTodos(orderedIds)
        }
    }

    fun getAlarmFlow(todoId: Long): Flow<AlarmEntity?> =
        alarmRepository.getAlarmFlow(AlarmRepository.TYPE_TODO, todoId)

    /** Applies the alarm part of the edit modal: store it, then arm or cancel the schedule. */
    fun saveAlarm(context: Context, todoId: Long, todoTitle: String, alarm: AlarmDraft) {
        viewModelScope.launch { applyAlarm(context, todoId, todoTitle, alarm) }
    }

    private suspend fun applyAlarm(context: Context, todoId: Long, todoTitle: String, alarm: AlarmDraft) {
        val appContext = context.applicationContext
        alarmRepository.saveAlarm(
            AlarmRepository.TYPE_TODO,
            todoId,
            alarm.hour,
            alarm.minute,
            alarm.enabled,
        )
        val requestCode = AlarmScheduler.alarmRequestCode(AlarmRepository.TYPE_TODO, todoId)
        if (alarm.enabled) {
            AlarmScheduler.scheduleAlarm(
                context = appContext,
                alarmId = requestCode,
                targetType = AlarmRepository.TYPE_TODO,
                targetId = todoId,
                title = todoTitle,
                hour = alarm.hour,
                minute = alarm.minute,
            )
        } else {
            AlarmScheduler.cancelAlarm(appContext, requestCode)
        }
    }

    fun moveToTrash(todoId: Long) {
        viewModelScope.launch {
            repository.moveToTrash(todoId)
        }
    }

    fun restoreTodo(todoId: Long) {
        viewModelScope.launch {
            repository.restoreTodo(todoId)
        }
    }

    fun deleteTodoPermanently(todoId: Long) {
        viewModelScope.launch {
            repository.deleteTodoPermanently(todoId)
        }
    }
}
