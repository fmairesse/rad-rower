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
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.data.WorkoutSummary
import io.radrower.history.list.HistoryReadState
import io.radrower.history.list.HistoryListScreen
import io.radrower.home.HomeScreen
import io.radrower.workout.RowerScreen
import io.radrower.workout.StrokesGraphState
import io.radrower.workout.WorkoutScreenState
import io.radrower.home.canAutomaticallyStartWorkout
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration.Companion.milliseconds

private enum class RadRowerScreen { HOME, WORKOUT, HISTORY }

private enum class StartRequestStage { NONE, PERMISSION, BLUETOOTH, CONNECTING, WAITING_FOR_STATE, STARTING }

internal fun canOpenWorkout(
    state: RowerUiState,
    now: Long,
    starting: Boolean,
): Boolean {
    if (state.connection != ConnectionState.STREAMING) return false
    return when (state.sessionState(now)) {
        SessionState.IN_PROGRESS -> true
        SessionState.PAUSED -> !starting
        else -> false
    }
}

@Composable
internal fun RadRowerScreens(
    state: RowerUiState,
    workoutState: WorkoutScreenState,
    strokesGraphState: Flow<StrokesGraphState>,
    permissionGranted: Boolean,
    bluetoothEnabled: Boolean,
    bluetoothAvailable: Boolean,
    onPermission: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onRetry: () -> Unit,
    onToggle: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    summary: WorkoutSummary?,
    history: StateFlow<HistoryReadState>,
    storageError: String?,
    summaryError: String? = null,
    exportMessage: String? = null,
    exportEnabled: Boolean = true,
    onExportEnabledChange: (Boolean) -> Unit = {},
    onDeleteWorkout: (Long) -> Unit,
    deleteError: String? = null,
) {
    var screen by rememberSaveable { mutableStateOf(RadRowerScreen.HOME) }
    var startRequestStage by rememberSaveable { mutableStateOf(StartRequestStage.NONE) }
    var showStopConfirmation by rememberSaveable { mutableStateOf(false) }
    var stoppingForHome by rememberSaveable { mutableStateOf(false) }
    var showControlInProgress by rememberSaveable { mutableStateOf(false) }
    var startError by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(
        enabled =
            screen != RadRowerScreen.HOME ||
                startRequestStage == StartRequestStage.WAITING_FOR_STATE || startRequestStage == StartRequestStage.STARTING,
    ) {
        when {
            stoppingForHome -> {
                Unit
            }

            startRequestStage == StartRequestStage.STARTING -> {
                showControlInProgress = true
            }

            screen == RadRowerScreen.HOME -> {
                startRequestStage = StartRequestStage.NONE
            }

            state.workoutActive -> {
                showStopConfirmation = true
            }

            state.controlling -> {
                showControlInProgress = true
            }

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
                    if (state.controlling) {
                        "Wait for the rower to finish the current command."
                    } else {
                        "Stop the workout and return to the home screen?"
                    },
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

    LaunchedEffect(startRequestStage) {
        if (startRequestStage == StartRequestStage.WAITING_FOR_STATE ||
            startRequestStage == StartRequestStage.STARTING
        ) {
            delay(15_000.milliseconds)
            startRequestStage = StartRequestStage.NONE
            startError = "The rower did not confirm the workout state. Check its console before trying again."
        }
    }

    LaunchedEffect(
        screen,
        startRequestStage,
        permissionGranted,
        bluetoothEnabled,
        state.connection,
        state.controlling,
        state.readings.sessionState,
        state.workoutActive,
        state.message,
    ) {
        when (startRequestStage) {
            StartRequestStage.PERMISSION -> {
                if (permissionGranted) {
                    if (bluetoothEnabled) {
                        startRequestStage = StartRequestStage.CONNECTING
                        onRetry()
                    } else {
                        startRequestStage = StartRequestStage.BLUETOOTH
                        onEnableBluetooth()
                    }
                }
            }

            StartRequestStage.BLUETOOTH -> {
                if (bluetoothEnabled) {
                    startRequestStage = StartRequestStage.CONNECTING
                    onRetry()
                }
            }

            StartRequestStage.CONNECTING -> {
                when (state.connection) {
                    ConnectionState.STREAMING -> startRequestStage = StartRequestStage.WAITING_FOR_STATE
                    ConnectionState.DISCONNECTED -> startRequestStage = StartRequestStage.NONE
                    else -> Unit
                }
            }

            StartRequestStage.WAITING_FOR_STATE -> {
                if (state.connection == ConnectionState.DISCONNECTED) {
                    startRequestStage = StartRequestStage.NONE
                } else if (state.connection == ConnectionState.STREAMING && !state.controlling) {
                    val now = SystemClock.elapsedRealtime()
                    when {
                        canOpenWorkout(state, now, starting = false) -> {
                            startRequestStage = StartRequestStage.NONE
                            screen = RadRowerScreen.WORKOUT
                        }

                        canAutomaticallyStartWorkout(state, now) -> {
                            startRequestStage = StartRequestStage.STARTING
                            onToggle()
                        }

                        state.sessionState(now) == SessionState.FINISHED -> {
                            startRequestStage = StartRequestStage.NONE
                            startError = "The rower session is finished. Check its console before trying again."
                        }
                    }
                }
            }

            StartRequestStage.STARTING -> {
                when {
                    state.connection == ConnectionState.DISCONNECTED -> {
                        startRequestStage = StartRequestStage.NONE
                    }

                    canOpenWorkout(state, SystemClock.elapsedRealtime(), starting = true) -> {
                        startRequestStage = StartRequestStage.NONE
                        screen = RadRowerScreen.WORKOUT
                    }
                }
            }

            StartRequestStage.NONE -> {
                Unit
            }
        }
    }

    when (screen) {
        RadRowerScreen.HISTORY -> {
            val historyState by history.collectAsStateWithLifecycle()
            HistoryListScreen(
                historyState.workouts,
                storageError ?: historyState.error,
                exportMessage,
                exportEnabled,
                onExportEnabledChange,
                onDeleteWorkout,
                deleteError,
            )
        }

        RadRowerScreen.WORKOUT -> {
            RowerScreen(
                workoutState,
                strokesGraphState,
                onPermission,
                onEnableBluetooth,
                onRetry,
                onPause,
                onResume,
                onStop = {
                    if (state.workoutActive) {
                        stoppingForHome = true
                        onStop()
                    }
                },
            )
        }

        RadRowerScreen.HOME -> {
            HomeScreen(
                state = state,
                permissionGranted = permissionGranted,
                bluetoothEnabled = bluetoothEnabled,
                bluetoothAvailable = bluetoothAvailable,
                summary = summary,
                storageError = storageError ?: summaryError,
                startInProgress =
                    state.controlling || startRequestStage == StartRequestStage.WAITING_FOR_STATE ||
                        startRequestStage == StartRequestStage.STARTING,
                startError = startError,
                onStartWorkout = {
                    startError = null
                    when {
                        !bluetoothAvailable -> {
                            Unit
                        }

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
                            startRequestStage = StartRequestStage.WAITING_FOR_STATE
                        }
                    }
                },
                onHistory = {
                    if (startRequestStage == StartRequestStage.STARTING) {
                        showControlInProgress = true
                    } else {
                        startRequestStage = StartRequestStage.NONE
                        screen = RadRowerScreen.HISTORY
                    }
                },
            )
        }
    }
}
