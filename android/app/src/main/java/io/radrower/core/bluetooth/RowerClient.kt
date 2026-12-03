package io.radrower.core.bluetooth

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

internal enum class ConnectionState { DISCONNECTED, SCANNING, CONNECTING, INITIALIZING, STREAMING }

internal data class Reading(
    val value: Any?,
    val receivedAt: Long,
)

internal data class RowerUiState(
    val connection: ConnectionState = ConnectionState.DISCONNECTED,
    val readings: Map<String, Reading> = emptyMap(),
    val message: String? = null,
    val controlling: Boolean = false,
    val workoutActive: Boolean = false,
    val maxResistanceLevel: Int? = null,
) {
    fun sessionState(now: Long): SessionState? =
        (readings["sessionState"]?.takeIf { now - it.receivedAt <= 5_000 }?.value as? Int)
            ?.let(SessionState::fromCode)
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
}

/**
 * A physical rower connection used by the tracking service. Unlike a [RowerClient]
 * proxy, a device exposes its resistance limit and can wait for a stop confirmation.
 *
 * Metric callbacks contain partial updates. An omitted key leaves the previous reading
 * unchanged; a key with a null value marks that reading as unavailable. Every update
 * includes a numeric `resistanceLevel` between 1 and [maxResistanceLevel]. Session state
 * values use [SessionState] codes. The remaining metric keys and units are:
 *
 * - `powerW`, `averageWatts`: watts.
 * - `distanceM`: meters.
 * - `elapsedS`, `paused`: seconds.
 * - `paceSPer500M`, `averagePace`: seconds per 500 meters.
 * - `speedKmh`: kilometers per hour.
 * - `caloriesKcal`, `caloriesPerHour`: kilocalories and kilocalories per hour.
 * - `cadenceSpm`, `strokesCount`: strokes per minute and total strokes.
 * - `heartRateBpm`, `averageHeartRateBpm`: beats per minute.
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
    onMetrics: (Map<String, Any?>) -> Unit,
    onDisconnect: () -> Unit,
): RowerDevice = ProFormSportRlConnection(context, scope, onMetrics, onDisconnect)
