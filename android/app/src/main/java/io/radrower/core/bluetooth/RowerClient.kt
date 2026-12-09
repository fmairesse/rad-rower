package io.radrower.core.bluetooth

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

internal enum class ConnectionState { DISCONNECTED, SCANNING, CONNECTING, INITIALIZING, STREAMING }

internal enum class WorkoutAction(val expectedState: SessionState) {
    PAUSE(SessionState.IN_PROGRESS),
    RESUME(SessionState.PAUSED),
}

internal sealed interface WorkoutCommandResult {
    data object Confirmed : WorkoutCommandResult
    data class Failed(val message: String) : WorkoutCommandResult
}

internal sealed interface WorkoutCommandRequest {
    data class Accepted(val id: UUID, val result: Deferred<WorkoutCommandResult>) : WorkoutCommandRequest
    data class Rejected(val message: String) : WorkoutCommandRequest
}

internal fun workoutActionStillValid(action: WorkoutAction, state: RowerUiState, now: Long): Boolean =
    state.connection == ConnectionState.STREAMING && state.sessionState(now) == action.expectedState

internal data class RowerUiState(
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val readings: RowerReadings = RowerReadings(),
    val message: String? = null,
    val controlling: Boolean = false,
    val workoutActive: Boolean = false,
    val maxResistanceLevel: Int? = null,
) {
    fun sessionState(now: Long): SessionState? =
        readings.sessionState
            ?.takeIf { now - it.receivedAt <= 5_000 }
            ?.value
}

internal fun bluetoothPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

internal fun hasBluetoothPermissions(context: Context): Boolean =
    bluetoothPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

/**
 * The operations used by the app to follow and control a rowing session.
 *
 * A client may be the device connection itself or a proxy for the tracking service.
 * Connection and control requests are asynchronous: observe [state] for their progress
 * and any messages. Bluetooth availability and permissions are separate checks.
 */
internal interface RowerClient {
    val state: StateFlow<RowerUiState>

    fun bluetoothEnabled(): Boolean

    fun bluetoothAvailable(): Boolean

    fun connect()

    fun disconnect()

    /**
     * Requests a workout stop when [stop] is true; otherwise requests a start, pause,
     * or resume according to the current session state.
     */
    fun control(stop: Boolean)

    /** Requests an explicit pause or resume against the current device state. */
    fun requestWorkoutAction(action: WorkoutAction): WorkoutCommandRequest
}

/**
 * A physical rower connection used by the tracking service. Unlike a [RowerClient]
 * proxy, a device exposes its resistance limit and can wait for a stop confirmation.
 *
 * Metric callbacks use [RowerMetricUpdate]. A null update field means that metric was
 * omitted; a present [MetricUpdate] with a null value means it was explicitly unavailable.
 * Every update includes a normalized resistance level between 1 and [maxResistanceLevel].
 * Session state is represented by [SessionState]; other fields use their documented units
 * in [RowerMetricUpdate].
 *
 * The disconnect callback signals the end of an active device session, including a
 * failed connection attempt after a session has been created.
 */
internal interface RowerDevice : RowerClient {
    /** The highest supported resistance level; levels start at 1. */
    val maxResistanceLevel: Int

    /** Requests a stop and returns true only when the device confirms it. */
    suspend fun stopAndConfirm(): Boolean
}

internal fun createRowerDevice(
    context: Context,
    scope: CoroutineScope,
    onMetrics: (RowerMetricUpdate) -> Unit,
    onDisconnect: () -> Unit,
): RowerDevice = ProFormSportRlConnection(context, scope, onMetrics, onDisconnect)
