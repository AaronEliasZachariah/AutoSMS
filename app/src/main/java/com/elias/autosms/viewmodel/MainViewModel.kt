package com.elias.autosms.viewmodel

import android.app.Application
import android.text.format.DateFormat
import java.text.SimpleDateFormat
import java.util.Locale
import com.elias.autosms.R
import com.elias.autosms.utils.NextSend
import com.elias.autosms.utils.ScheduleRow
import com.elias.autosms.utils.SmsScheduleManager
import com.elias.autosms.utils.AppPrefs
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.repository.SmsScheduleRepository
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = SmsScheduleRepository(application)
    private val sourceSchedules = repository.getAllSchedules()

    // Sort state
    private val alarms = SmsScheduleManager(application)

    enum class SortField {
        NEXT,
        CREATED,
        TIME,
        START_DATE,
        ENABLED
    }
    enum class SortDirection {
        ASC,
        DESC
    }

    private val _sortField = MutableLiveData(SortField.entries.find { it.name == AppPrefs.sortField(application) } ?: SortField.NEXT)
    private val _sortDirection = MutableLiveData(SortDirection.entries.find { it.name == AppPrefs.sortDirection(application) } ?: SortDirection.ASC)

    val allSchedules =
            MediatorLiveData<List<ScheduleRow>>().apply {
                addSource(sourceSchedules) { updateSortedList() }
                addSource(_sortField) { updateSortedList() }
                addSource(_sortDirection) { updateSortedList() }
            }

    fun setSortOption(field: SortField, direction: SortDirection) {
        AppPrefs.saveSort(getApplication(), field.name, direction.name)
        _sortField.value = field
        _sortDirection.value = direction
    }

    fun getSortField(): SortField = _sortField.value ?: SortField.NEXT
    fun getSortDirection(): SortDirection = _sortDirection.value ?: SortDirection.ASC

    fun updateSortedList() {
        val list = sourceSchedules.value ?: emptyList()
        val field = _sortField.value ?: SortField.NEXT
        val direction = _sortDirection.value ?: SortDirection.ASC

        val now = System.currentTimeMillis()
        val times = list.associate { s ->
            s.id to NextSend.time(s, now, alarms.getStoredAlarmTime(s.id), alarms.getLastSentTime(s.id))
        }
        val sortedList =
                list.sortedWith(
                        Comparator { o1, o2 ->
                            val res =
                                    when (field) {
                                        SortField.NEXT -> {
                                    val a = times[o1.id]
                                    val b = times[o2.id]
                                    if (a == null || b == null) return@Comparator compareValues(b, a)
                                    a.compareTo(b)
                                }
                                SortField.CREATED -> o1.id.compareTo(o2.id)
                                        SortField.TIME -> {
                                            // Normalize to time of day for "Time" sort, or just
                                            // next execution?
                                            // User said "Time" (likely time of day) and "Start
                                            // Date" (likely date).
                                            // Assuming timeInMillis is the full next trigger.
                                            // Let's use the time components for "Time" and full
                                            // millis for "Start Date".
                                            // Actually, simple next execution is best for both
                                            // usually, but let's be specific.
                                            // Normalize to time of day for "Time" sort
                                            val t1 = o1.hour * 60 + o1.minute
                                            val t2 = o2.hour * 60 + o2.minute
                                            t1.compareTo(t2)
                                        }
                                        SortField.START_DATE -> o1.localStartDate().compareTo(o2.localStartDate())
                                        SortField.ENABLED -> o1.isEnabled.compareTo(o2.isEnabled)
                                    }
                            if (direction == SortDirection.ASC) res else -res
                        }
                )

        val context = getApplication<Application>()
        val locale = Locale.getDefault()
        fun format(skeleton: String) = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
        val date = format("EMMMd")
        val month = format("MMMMy")
        val clock = DateFormat.getTimeFormat(context)
        allSchedules.value = sortedList.mapIndexed { i, schedule ->
            val next = times[schedule.id]
            val heading = if (field == SortField.NEXT)
                NextSend.monthHeading(next, sortedList.getOrNull(i - 1)?.let { times[it.id] }, month)
            else null
            val label = when {
                next != null -> context.getString(R.string.next_send_label, NextSend.label(next, date, clock))
                !schedule.isRecurring && alarms.wasConfirmed(schedule.id) -> context.getString(R.string.sent_state)
                else -> context.getString(R.string.paused_state)
            }
            ScheduleRow(schedule, label, heading)
        }
    }

    // Toggle a schedule's enabled state
    private val toggles = Mutex()

    fun toggleSchedule(id: Long, enabled: Boolean) {
        viewModelScope.launch { toggles.withLock { repository.updateEnabled(id, enabled) } }
    }

    // Delete a schedule
    fun deleteSchedule(id: Long) {
        viewModelScope.launch {
            repository.getScheduleById(id)?.let { schedule -> repository.delete(schedule) }
        }
    }
}
