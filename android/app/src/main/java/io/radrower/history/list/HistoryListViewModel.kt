package io.radrower.history.list

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.radrower.RadRowerApplication
import io.radrower.core.data.Workout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class HistoryListViewModel(
    workoutsSource: Flow<List<Workout>>,
    val storageError: StateFlow<String?>,
    private val deleteHistoryWorkout: suspend (String) -> Int,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logError: (String, Exception) -> Unit = { message, error ->
        Log.e("HistoryListViewModel", message, error)
    },
) : ViewModel() {
    private val mutableWorkouts = MutableStateFlow<List<Workout>?>(null)
    val workouts = mutableWorkouts.asStateFlow()
    private val mutableReadError = MutableStateFlow<String?>(null)
    val readError = mutableReadError.asStateFlow()
    private val mutableDeleteError = MutableStateFlow<String?>(null)
    val deleteError = mutableDeleteError.asStateFlow()

    init {
        viewModelScope.launch {
            workoutsSource
                .catch { mutableReadError.value = "Unable to read workouts: ${it.message ?: "database error"}" }
                .collect { mutableWorkouts.value = it }
        }
    }

    fun deleteWorkout(id: String) {
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) {
                    check(deleteHistoryWorkout(id) == 1) { "Workout is unavailable or still recording." }
                }
                mutableDeleteError.value = null
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                logError("Unable to delete workout", error)
                mutableDeleteError.value = "Unable to delete workout: ${error.message ?: "database error"}"
            }
        }
    }

    companion object {
        fun factory(app: RadRowerApplication) = viewModelFactory {
            initializer {
                HistoryListViewModel(
                    workoutsSource = app.database.workouts().observeWorkouts(),
                    storageError = app.recorder.error,
                    deleteHistoryWorkout = app.database.workouts()::deleteHistoryWorkout,
                )
            }
        }
    }
}
