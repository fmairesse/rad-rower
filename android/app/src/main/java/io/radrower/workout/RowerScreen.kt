package io.radrower.workout

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.AndroidUiModes
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.ui.theme.RadRowerTheme
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

private enum class PendingControl { PAUSE, RESUME }

@Composable
internal fun RowerScreen(
    state: RowerUiState,
    permissionGranted: Boolean,
    bluetoothEnabled: Boolean,
    bluetoothAvailable: Boolean,
    onPermission: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onRetry: () -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1_000.milliseconds)
        }
    }
    val sessionState = state.sessionState(now)
    val connected =
        state.connection == ConnectionState.STREAMING &&
            permissionGranted && bluetoothEnabled && bluetoothAvailable
    val ready = connected && !state.controlling
    var pendingControl by remember { mutableStateOf<PendingControl?>(null) }
    var observedControl by remember { mutableStateOf(false) }
    var controlError by remember { mutableStateOf<String?>(null) }
    var confirmingStop by rememberSaveable { mutableStateOf(false) }
    val showOverlay =
        sessionState == SessionState.PAUSED ||
            (state.workoutActive && (!connected || sessionState == null || sessionState == SessionState.UNKNOWN)) ||
            pendingControl != null
    val canPause = ready && sessionState == SessionState.IN_PROGRESS && pendingControl == null

    fun requestToggle(control: PendingControl) {
        val currentTime = SystemClock.elapsedRealtime()
        now = currentTime
        val expectedState =
            when (control) {
                PendingControl.PAUSE -> SessionState.IN_PROGRESS
                PendingControl.RESUME -> SessionState.PAUSED
            }
        if (!ready || pendingControl != null || state.sessionState(currentTime) != expectedState) return
        controlError = null
        pendingControl = control
        observedControl = false
        onToggle()
    }

    LaunchedEffect(pendingControl) {
        if (pendingControl != null) {
            delay(10_000.milliseconds)
            if (!observedControl) {
                pendingControl = null
                controlError = "The rower did not start the command. Check its connection and try again."
            }
        }
    }
    LaunchedEffect(pendingControl, state.controlling, connected, sessionState) {
        val pending = pendingControl
        if (pending != null) {
            if (state.controlling) observedControl = true
            val confirmed =
                when (pending) {
                    PendingControl.PAUSE -> sessionState == SessionState.PAUSED
                    PendingControl.RESUME -> sessionState == SessionState.IN_PROGRESS
                }
            if (!state.controlling &&
                (confirmed || observedControl || !connected)
            ) {
                pendingControl = null
            }
        }
    }
    LaunchedEffect(showOverlay) {
        if (!showOverlay) confirmingStop = false
    }
    BackHandler(
        enabled =
            state.workoutActive || sessionState == SessionState.IN_PROGRESS ||
                sessionState == SessionState.PAUSED || state.controlling,
    ) {
        when {
            confirmingStop -> confirmingStop = false
            showOverlay -> Unit
            canPause -> requestToggle(PendingControl.PAUSE)
        }
    }
    val status =
        when {
            !bluetoothAvailable -> {
                "Bluetooth is not available on this device."
            }

            !permissionGranted -> {
                "Bluetooth permission is required."
            }

            !bluetoothEnabled -> {
                "Bluetooth is off."
            }

            else -> {
                when (state.connection) {
                    ConnectionState.DISCONNECTED -> "Disconnected"
                    ConnectionState.SCANNING -> "Searching for I_RW…"
                    ConnectionState.CONNECTING -> "Connecting…"
                    ConnectionState.INITIALIZING -> "Initializing the rower…"
                    ConnectionState.STREAMING -> "Connected to I_RW"
                }
            }
        }
    Scaffold { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val dashboardInteraction = remember { MutableInteractionSource() }
            RowerMetrics(
                state = state,
                now = now,
                showMetrics =
                    sessionState == SessionState.IN_PROGRESS || sessionState == SessionState.PAUSED ||
                        (state.workoutActive && !state.readings.isEmpty),
                showHeader =
                    !showOverlay && (
                        state.connection != ConnectionState.STREAMING || !permissionGranted ||
                            !bluetoothEnabled || !bluetoothAvailable || state.message != null || controlError != null
                    ),
                modifier =
                    Modifier.fillMaxSize().testTag("dashboardGrid").clickable(
                        interactionSource = dashboardInteraction,
                        indication = null,
                        enabled = canPause,
                        onClick = { requestToggle(PendingControl.PAUSE) },
                    ),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.connection != ConnectionState.STREAMING || !permissionGranted ||
                        !bluetoothEnabled || !bluetoothAvailable
                    ) {
                        Text(status, style = MaterialTheme.typography.titleMedium)
                        if (!permissionGranted && bluetoothAvailable) {
                            Button(onClick = onPermission) { Text("Allow Bluetooth") }
                        } else if (!bluetoothEnabled && bluetoothAvailable) {
                            Button(onClick = onEnableBluetooth) { Text("Turn on Bluetooth") }
                        } else if (state.connection == ConnectionState.DISCONNECTED && bluetoothAvailable) {
                            Button(onClick = onRetry) { Text("Retry connection") }
                        }
                    }
                    state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    controlError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            if (showOverlay) {
                PauseOverlay(
                    state = state,
                    sessionState = sessionState,
                    status = status,
                    connected = connected,
                    ready = ready,
                    permissionGranted = permissionGranted,
                    bluetoothEnabled = bluetoothEnabled,
                    bluetoothAvailable = bluetoothAvailable,
                    controlPending = pendingControl != null,
                    controlError = controlError,
                    confirmingStop = confirmingStop,
                    onConfirmingStopChange = { confirmingStop = it },
                    onPermission = onPermission,
                    onEnableBluetooth = onEnableBluetooth,
                    onRetry = onRetry,
                    onRestart = { requestToggle(PendingControl.RESUME) },
                    onStop = onStop,
                )
            }
        }
    }
}

private fun previewSession(
    now: Long,
    session: SessionState,
): RowerUiState =
    RowerUiState(
        connection = ConnectionState.STREAMING,
        readings = RowerReadings(sessionState = MetricReading(session, now)),
        workoutActive = session == SessionState.IN_PROGRESS || session == SessionState.PAUSED,
    )

@Composable
private fun RowerScreenPreview(
    permissionGranted: Boolean = true,
    bluetoothEnabled: Boolean = true,
    bluetoothAvailable: Boolean = true,
    state: (Long) -> RowerUiState,
) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1_000.milliseconds)
        }
    }
    RadRowerTheme {
        RowerScreen(
            state = state(now),
            permissionGranted = permissionGranted,
            bluetoothEnabled = bluetoothEnabled,
            bluetoothAvailable = bluetoothAvailable,
            onPermission = {},
            onEnableBluetooth = {},
            onRetry = {},
            onToggle = {},
            onStop = {},
        )
    }
}

@Preview(name = "Bluetooth unavailable", group = "Connection", showSystemUi = true)
@Composable
private fun RowerBluetoothUnavailablePreview() {
    RowerScreenPreview(bluetoothAvailable = false) { RowerUiState(workoutActive = true) }
}

@Preview(name = "Bluetooth permission required", group = "Connection", showSystemUi = true)
@Composable
private fun RowerPermissionPreview() {
    RowerScreenPreview(permissionGranted = false) { RowerUiState(workoutActive = true) }
}

@Preview(name = "Bluetooth off", group = "Connection", showSystemUi = true)
@Composable
private fun RowerBluetoothOffPreview() {
    RowerScreenPreview(bluetoothEnabled = false) { RowerUiState(workoutActive = true) }
}

@Preview(name = "Disconnected", group = "Connection", showSystemUi = true)
@Composable
private fun RowerDisconnectedPreview() {
    RowerScreenPreview { now ->
        previewSession(now, SessionState.IN_PROGRESS).copy(
            connection = ConnectionState.DISCONNECTED,
            readings =
                RowerReadings(
                    sessionState = MetricReading(SessionState.IN_PROGRESS, now),
                    powerW = MetricReading(142.0, now),
                ),
            message = "Connection lost.",
        )
    }
}

@Preview(name = "Disconnected without workout", group = "Connection", showSystemUi = true)
@Composable
private fun RowerDisconnectedNoWorkoutPreview() {
    RowerScreenPreview { RowerUiState() }
}

@Preview(name = "Scanning", group = "Connection", showSystemUi = true)
@Composable
private fun RowerScanningPreview() {
    RowerScreenPreview { RowerUiState(connection = ConnectionState.SCANNING, workoutActive = true) }
}

@Preview(name = "Connecting", group = "Connection", showSystemUi = true)
@Composable
private fun RowerConnectingPreview() {
    RowerScreenPreview { RowerUiState(connection = ConnectionState.CONNECTING, workoutActive = true) }
}

@Preview(name = "Initializing", group = "Connection", showSystemUi = true)
@Composable
private fun RowerInitializingPreview() {
    RowerScreenPreview { RowerUiState(connection = ConnectionState.INITIALIZING, workoutActive = true) }
}

@Preview(name = "Idle", group = "Session", showSystemUi = true)
@Composable
private fun RowerIdlePreview() {
    RowerScreenPreview { now -> previewSession(now, SessionState.IDLE) }
}

@Preview(name = "In progress - light", group = "Session", uiMode = AndroidUiModes.UI_MODE_NIGHT_UNDEFINED)
@Preview(name = "In progress - dark", group = "Session", uiMode = AndroidUiModes.UI_MODE_NIGHT_YES)
@Composable
private fun RowerInProgressPreview() {
    RowerScreenPreview { now ->
        previewSession(now, SessionState.IN_PROGRESS).copy(
            readings =
                RowerReadings(
                    sessionState = MetricReading(SessionState.IN_PROGRESS, now),
                    powerW = MetricReading(142.0, now),
                    elapsedS = MetricReading(310.0, now),
                    distanceM = MetricReading(1_250.0, now),
                    paceSPer500M = MetricReading(132.0, now),
                    averagePace = MetricReading(145.0, now),
                    heartRateBpm = MetricReading(128, now),
                    cadenceSpm = MetricReading(26.0, now),
                    strokesCount = MetricReading(68.0, now),
                    speedKmh = MetricReading(13.6, now),
                    resistanceLevel = MetricReading(12, now),
                    caloriesKcal = MetricReading(42.0, now),
                    paused = MetricReading(0.0, now),
                    caloriesPerHour = MetricReading(487.0, now),
                    averageWatts = MetricReading(136.0, now),
                ),
        )
    }
}

@Preview(name = "Paused - light", group = "Session", uiMode = AndroidUiModes.UI_MODE_NIGHT_UNDEFINED)
@Preview(name = "Paused - dark", group = "Session", uiMode = AndroidUiModes.UI_MODE_NIGHT_YES)
@Composable
private fun RowerPausedPreview() {
    RowerScreenPreview { now -> previewSession(now, SessionState.PAUSED) }
}

@Preview(name = "Finished", group = "Session", showSystemUi = true)
@Composable
private fun RowerFinishedPreview() {
    RowerScreenPreview { now -> previewSession(now, SessionState.FINISHED) }
}

@Preview(name = "State unavailable", group = "Session", showSystemUi = true)
@Composable
private fun RowerSessionUnavailablePreview() {
    RowerScreenPreview { now ->
        previewSession(now - 6_000, SessionState.IN_PROGRESS)
    }
}

@Preview(name = "Command in progress", group = "Session", showSystemUi = true)
@Composable
private fun RowerControllingPreview() {
    RowerScreenPreview { now -> previewSession(now, SessionState.PAUSED).copy(controlling = true) }
}

@Preview(name = "Command error", group = "Session", showSystemUi = true)
@Composable
private fun RowerCommandErrorPreview() {
    RowerScreenPreview { now ->
        previewSession(now, SessionState.PAUSED).copy(message = "Session command failed.")
    }
}

@Preview(name = "Metric availability", group = "Metrics", widthDp = 400, heightDp = 1600)
@Composable
private fun RowerMetricAvailabilityPreview() {
    RowerScreenPreview { now ->
        previewSession(now, SessionState.IN_PROGRESS).copy(
            readings =
                RowerReadings(
                    sessionState = MetricReading(SessionState.IN_PROGRESS, now),
                    powerW = MetricReading(142.0, now - 6_000),
                    elapsedS = MetricReading(null, now),
                    cadenceSpm = MetricReading(26.0, now),
                    speedKmh = MetricReading(13.6, now),
                    resistanceLevel = MetricReading(null, now),
                ),
        )
    }
}
