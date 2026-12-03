package io.radrower.navigation

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.data.WorkoutSummary
import io.radrower.history.list.HistoryReadState
import io.radrower.history.list.HistoryListScreen
import io.radrower.home.HomeScreen
import io.radrower.workout.RowerScreen
import io.radrower.home.canAutomaticallyStartWorkout
import kotlinx.coroutines.flow.StateFlow

private enum class RadRowerScreen { HOME, WORKOUT, HISTORY }
private enum class StartRequestStage { NONE, PERMISSION, BLUETOOTH, CONNECTING, WAITING_FOR_STATE }

@Composable
internal fun RadRowerScreens(
    state: RowerUiState,
    permissionGranted: Boolean,
    bluetoothEnabled: Boolean,
    bluetoothAvailable: Boolean,
    onPermission: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onRetry: () -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
    summary: WorkoutSummary?,
    history: StateFlow<HistoryReadState>,
    storageError: String?,
    summaryError: String? = null,
    exportMessage: String? = null,
    exportEnabled: Boolean = true,
    onExportEnabledChange: (Boolean) -> Unit = {},
    onDeleteWorkout: (String) -> Unit,
    deleteError: String? = null,
) {
    var screen by rememberSaveable { mutableStateOf(RadRowerScreen.HOME) }
    var startRequestStage by rememberSaveable { mutableStateOf(StartRequestStage.NONE) }
    var showStopConfirmation by rememberSaveable { mutableStateOf(false) }
    var stoppingForHome by rememberSaveable { mutableStateOf(false) }
    var showControlInProgress by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = screen != RadRowerScreen.HOME) {
        when {
            stoppingForHome -> Unit
            state.workoutActive -> showStopConfirmation = true
            state.controlling -> showControlInProgress = true
            else -> {
                screen = RadRowerScreen.HOME
                startRequestStage = StartRequestStage.NONE
            }
        }
    }

    LaunchedEffect(stoppingForHome, state.workoutActive, state.connection) {
        if (stoppingForHome && !state.workoutActive && state.connection == ConnectionState.DISCONNECTED) {
            stoppingForHome = false
            startRequestStage = StartRequestStage.NONE
            screen = RadRowerScreen.HOME
        }
    }

    if (showStopConfirmation) {
        AlertDialog(
            onDismissRequest = { showStopConfirmation = false },
            title = { Text("Stop workout?") },
            text = {
                Text(
                    if (state.controlling) "Wait for the rower to finish the current command."
                    else "Stop the workout and return to the home screen?",
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !state.controlling,
                    onClick = {
                        showStopConfirmation = false
                        if (state.workoutActive) {
                            stoppingForHome = true
                            onStop()
                        } else {
                            startRequestStage = StartRequestStage.NONE
                            screen = RadRowerScreen.HOME
                        }
                    },
                ) { Text("Stop workout") }
            },
            dismissButton = {
                TextButton(onClick = { showStopConfirmation = false }) { Text("Cancel") }
            },
        )
    }
    if (showControlInProgress) {
        AlertDialog(
            onDismissRequest = { showControlInProgress = false },
            title = { Text("Command in progress") },
            text = { Text("Wait for the rower to finish the current command before leaving.") },
            confirmButton = {
                TextButton(onClick = { showControlInProgress = false }) { Text("OK") }
            },
        )
    }
    if (stoppingForHome) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Stopping workout…") },
            text = { Text("Waiting for the workout to be saved.") },
            confirmButton = {},
        )
    }

    fun openWorkoutAndStartWhenSafe() {
        screen = RadRowerScreen.WORKOUT
        val now = SystemClock.elapsedRealtime()
        if (state.sessionState(now) == null && !state.controlling && !state.workoutActive) {
            startRequestStage = StartRequestStage.WAITING_FOR_STATE
        } else {
            startRequestStage = StartRequestStage.NONE
            if (canAutomaticallyStartWorkout(state, now)) onToggle()
        }
    }

    LaunchedEffect(
        screen,
        startRequestStage,
        permissionGranted,
        bluetoothEnabled,
        state.connection,
        state.controlling,
        state.readings["sessionState"],
        state.workoutActive,
        state.message,
    ) {
        when (startRequestStage) {
            StartRequestStage.PERMISSION -> if (permissionGranted) {
                if (bluetoothEnabled) {
                    startRequestStage = StartRequestStage.CONNECTING
                    onRetry()
                } else {
                    startRequestStage = StartRequestStage.BLUETOOTH
                    onEnableBluetooth()
                }
            }
            StartRequestStage.BLUETOOTH -> if (bluetoothEnabled) {
                startRequestStage = StartRequestStage.CONNECTING
                onRetry()
            }
            StartRequestStage.CONNECTING -> when (state.connection) {
                ConnectionState.STREAMING -> openWorkoutAndStartWhenSafe()
                ConnectionState.DISCONNECTED -> startRequestStage = StartRequestStage.NONE
                else -> Unit
            }
            StartRequestStage.WAITING_FOR_STATE -> {
                if (state.connection == ConnectionState.DISCONNECTED) {
                    startRequestStage = StartRequestStage.NONE
                } else if (state.connection == ConnectionState.STREAMING &&
                    (state.controlling || state.workoutActive ||
                        state.sessionState(SystemClock.elapsedRealtime()) != null)
                ) {
                    val shouldStart = canAutomaticallyStartWorkout(state, SystemClock.elapsedRealtime())
                    startRequestStage = StartRequestStage.NONE
                    if (shouldStart) onToggle()
                }
            }
            StartRequestStage.NONE -> Unit
        }
    }

    when (screen) {
        RadRowerScreen.HISTORY -> {
            val historyState by history.collectAsStateWithLifecycle()
            HistoryListScreen(
                historyState.workouts, storageError ?: historyState.error,
                exportMessage, exportEnabled, onExportEnabledChange, onDeleteWorkout, deleteError,
            )
        }
        RadRowerScreen.WORKOUT -> RowerScreen(
            state, permissionGranted, bluetoothEnabled, bluetoothAvailable,
            onPermission, onEnableBluetooth, onRetry, onToggle, onStop,
        )
        RadRowerScreen.HOME -> HomeScreen(
            state = state,
            permissionGranted = permissionGranted,
            bluetoothEnabled = bluetoothEnabled,
            bluetoothAvailable = bluetoothAvailable,
            summary = summary,
            storageError = storageError ?: summaryError,
            onStartWorkout = {
                when {
                    !bluetoothAvailable -> Unit
                    !permissionGranted -> {
                        startRequestStage = StartRequestStage.PERMISSION
                        onPermission()
                    }
                    !bluetoothEnabled -> {
                        startRequestStage = StartRequestStage.BLUETOOTH
                        onEnableBluetooth()
                    }
                    state.connection == ConnectionState.DISCONNECTED -> {
                        startRequestStage = StartRequestStage.CONNECTING
                        onRetry()
                    }
                    state.connection == ConnectionState.STREAMING -> {
                        openWorkoutAndStartWhenSafe()
                    }
                }
            },
            onHistory = {
                screen = RadRowerScreen.HISTORY
            },
        )
    }
}
