package io.radrower

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

internal class WorkoutHistoryViewModel(
    workoutsSource: Flow<List<Workout>>,
    val storageError: StateFlow<String?>,
) : ViewModel() {
    private val mutableWorkouts = MutableStateFlow<List<Workout>?>(null)
    val workouts = mutableWorkouts.asStateFlow()
    private val mutableReadError = MutableStateFlow<String?>(null)
    val readError = mutableReadError.asStateFlow()

    init {
        viewModelScope.launch {
            workoutsSource
                .catch { mutableReadError.value = "Unable to read workouts: ${it.message ?: "database error"}" }
                .collect { mutableWorkouts.value = it }
        }
    }

    companion object {
        fun factory(app: RadrowerApplication) = viewModelFactory {
            initializer {
                WorkoutHistoryViewModel(
                    workoutsSource = app.database.workouts().observeWorkouts(),
                    storageError = app.recorder.error,
                )
            }
        }
    }
}
