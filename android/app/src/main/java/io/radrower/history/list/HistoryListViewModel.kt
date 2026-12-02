package io.radrower.history.list

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.radrower.RadRowerApplication
import io.radrower.core.data.Workout
import io.radrower.core.data.WorkoutSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class HistoryReadState(
    val workouts: List<Workout>? = null,
    val error: String? = null,
)

internal class HistoryListViewModel(
    workoutsSource: Flow<List<Workout>>,
    summarySource: Flow<WorkoutSummary>,
    val storageError: StateFlow<String?>,
    private val deleteHistoryWorkout: suspend (String) -> Int,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logError: (String, Exception) -> Unit = { message, error ->
        Log.e("HistoryListViewModel", message, error)
    },
) : ViewModel() {
    val history = workoutsSource
        .map { HistoryReadState(workouts = it) }
        .catch { emit(HistoryReadState(error = "Unable to read workouts: ${it.message ?: "database error"}")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 0, replayExpirationMillis = 0), HistoryReadState())
    private val mutableSummary = MutableStateFlow<WorkoutSummary?>(null)
    val summary = mutableSummary.asStateFlow()
    private val mutableSummaryError = MutableStateFlow<String?>(null)
    val summaryError = mutableSummaryError.asStateFlow()
    private val mutableDeleteError = MutableStateFlow<String?>(null)
    val deleteError = mutableDeleteError.asStateFlow()

    init {
        viewModelScope.launch {
            summarySource
                .catch { mutableSummaryError.value = "Unable to read workout summary: ${it.message ?: "database error"}" }
                .collect { mutableSummary.value = it }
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
                    summarySource = app.database.workouts().observeSummary(),
                    storageError = app.recorder.error,
                    deleteHistoryWorkout = app.database.workouts()::deleteHistoryWorkout,
                )
            }
        }
    }
}
