package com.elias.autosms.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.elias.autosms.data.SmsSchedule
import com.elias.autosms.repository.SmsScheduleRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// tells the UI whether save actually worked, so we don't show "Schedule saved" and close when the DB failed.
sealed class SaveResult {
    data class Success(val isEdit: Boolean) : SaveResult()
    data class Error(val message: String) : SaveResult()
}

class AddEditScheduleViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = SmsScheduleRepository(application)

    // activity observes this and only finishes on Success; on Error we show a toast and stay put.
    private val _saveResult = MutableLiveData<SaveResult?>(null)
    val saveResult: LiveData<SaveResult?> = _saveResult

    private val _saving = MutableLiveData(false)
    val saving: LiveData<Boolean> = _saving

    fun save(schedule: SmsSchedule, editing: Boolean) {
        if (_saving.value == true) return
        _saving.value = true
        viewModelScope.launch {
            try {
                if (editing) repository.update(schedule) else repository.insert(schedule)
                _saveResult.value = SaveResult.Success(editing)
                // Keep the gate shut until the activity finishes.
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _saving.value = false
                _saveResult.value = SaveResult.Error(e.message.orEmpty())
            }
        }
    }

    fun clearSaveResult() {
        _saveResult.value = null
    }
}