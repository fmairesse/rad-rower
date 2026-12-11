package io.radrower.workout

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.radrower.RadRowerApplication
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.RowerClient
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.bluetooth.WorkoutAction
import io.radrower.core.bluetooth.WorkoutCommandRequest
import io.radrower.core.bluetooth.WorkoutCommandResult
import io.radrower.core.bluetooth.workoutActionStillValid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

internal data class BluetoothAvailability(
    val permissionGranted: Boolean = false,
    val enabled: Boolean = false,
    val available: Boolean = false,
)

internal data class WorkoutControlState(
    val pending: WorkoutAction? = null,
    val requestId: UUID? = null,
    val error: String? = null,
)

internal fun completeWorkoutControl(
    current: WorkoutControlState,
    requestId: UUID,
    result: WorkoutCommandResult,
): WorkoutControlState {
    if (current.requestId != requestId) return current
    return when (result) {
        WorkoutCommandResult.Confirmed -> WorkoutControlState()
        is WorkoutCommandResult.Failed -> WorkoutControlState(error = result.message)
    }
}

internal data class WorkoutScreenState(
    val rower: RowerUiState,
    val availability: BluetoothAvailability,
    val now: Long,
    val sessionState: SessionState?,
    val connected: Boolean,
    val ready: Boolean,
    val showOverlay: Boolean,
    val canPause: Boolean,
    val control: WorkoutControlState,
    val regularityGraph: RegularityGraphState,
)

internal fun workoutScreenState(
    rower: RowerUiState,
    availability: BluetoothAvailability,
    now: Long,
    control: WorkoutControlState = WorkoutControlState(),
    regularityGraph: RegularityGraphState = RegularityGraphState(),
): WorkoutScreenState {
    val session = rower.sessionState(now)
    val connected =
        rower.connection == ConnectionState.STREAMING &&
            availability.permissionGranted && availability.enabled && availability.available
    val ready = connected && !rower.controlling && control.pending == null
    return WorkoutScreenState(
        rower = rower,
        availability = availability,
        now = now,
        sessionState = session,
        connected = connected,
        ready = ready,
        showOverlay =
            session == SessionState.PAUSED ||
                (rower.workoutActive && (!connected || session == null || session == SessionState.UNKNOWN)) ||
                control.pending != null,
        canPause = ready && session == SessionState.IN_PROGRESS,
        control = control,
        regularityGraph = regularityGraph,
    )
}

internal class RowerViewModel(
    private val now: () -> Long = SystemClock::elapsedRealtime,
    createRower: (CoroutineScope) -> RowerClient,
) : ViewModel() {
    private val rower = createRower(viewModelScope)
    val rowerState = rower.state
    private val availability = MutableStateFlow(BluetoothAvailability())
    private val control = MutableStateFlow(WorkoutControlState())
    private val regularityGraph = RegularityGraphViewModel(rowerState, viewModelScope, now)
    val strokesGraphState by lazy {
        StrokesGraphViewModel(rowerState, viewModelScope, now, STROKES_GRAPH_TIME_AXIS_SECONDS).state
    }
    private val ticks =
        flow {
            while (true) {
                emit(now())
                delay(1_000.milliseconds)
            }
        }
    val workoutState =
        combine(rowerState, availability, control, ticks, regularityGraph.state) { rower, available, command, time, graph ->
            workoutScreenState(rower, available, time, command, graph)
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            workoutScreenState(rowerState.value, availability.value, now(), control.value, regularityGraph.state.value),
        )

    fun updateBluetoothAvailability(
        permissionGranted: Boolean,
        enabled: Boolean,
        available: Boolean,
    ) {
        availability.value = BluetoothAvailability(permissionGranted, enabled, available)
    }

    fun pauseWorkout() = requestWorkoutAction(WorkoutAction.PAUSE)

    fun resumeWorkout() = requestWorkoutAction(WorkoutAction.RESUME)

    private fun requestWorkoutAction(action: WorkoutAction) {
        if (control.value.pending != null) {
            control.value = control.value.copy(error = "A rower command is already in progress.")
            return
        }
        val current = workoutScreenState(rowerState.value, availability.value, now(), control.value)
        val rejection =
            when {
                !current.availability.available -> {
                    "Bluetooth is not available on this device."
                }

                !current.availability.permissionGranted -> {
                    "Bluetooth permission is required."
                }

                !current.availability.enabled -> {
                    "Bluetooth is off."
                }

                current.rower.controlling -> {
                    "A rower command is already in progress."
                }

                !workoutActionStillValid(action, current.rower, current.now) -> {
                    "The rower state changed or is unavailable. Try again."
                }

                else -> {
                    null
                }
            }
        if (rejection != null) {
            control.value = WorkoutControlState(error = rejection)
            return
        }
        when (val request = rower.requestWorkoutAction(action)) {
            is WorkoutCommandRequest.Rejected -> {
                control.value = WorkoutControlState(error = request.message)
            }

            is WorkoutCommandRequest.Accepted -> {
                control.value = WorkoutControlState(pending = action, requestId = request.id)
                viewModelScope.launch {
                    val result =
                        try {
                            request.result.await()
                        } catch (_: CancellationException) {
                            currentCoroutineContext().ensureActive()
                            WorkoutCommandResult.Failed("The rower command was interrupted.")
                        }
                    control.value = completeWorkoutControl(control.value, request.id, result)
                }
            }
        }
    }

    fun bluetoothAvailable() = rower.bluetoothAvailable()

    fun bluetoothEnabled() = rower.bluetoothEnabled()

    fun connect() = rower.connect()

    fun disconnect() = rower.disconnect()

    fun toggleSession() = rower.control(false)

    fun stopSession() = rower.control(true)

    companion object {
        fun factory(app: RadRowerApplication) =
            viewModelFactory {
                initializer {
                    RowerViewModel { app.rowerService }
                }
            }
    }
}
