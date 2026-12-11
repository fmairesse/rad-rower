package io.radrower.workout

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.tooling.preview.AndroidUiModes
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.radrower.R
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.ui.theme.RadRowerTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun RowerScreen(
    screenState: WorkoutScreenState,
    strokesGraphState: Flow<StrokesGraphState>,
    onPermission: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onRetry: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    val state = screenState.rower
    val sessionState = screenState.sessionState
    val regularityGraphState = screenState.regularityGraph
    val connected = screenState.connected
    val ready = screenState.ready
    val showOverlay = screenState.showOverlay
    val canPause = screenState.canPause
    val controlError = screenState.control.error
    val permissionGranted = screenState.availability.permissionGranted
    val bluetoothEnabled = screenState.availability.enabled
    val bluetoothAvailable = screenState.availability.available
    var confirmingStop by rememberSaveable { mutableStateOf(false) }
    var showStrokesGraph by rememberSaveable { mutableStateOf(false) }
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
            canPause -> onPause()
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
    val errorMessage =
        listOfNotNull(state.message, controlError).distinct()
            .joinToString("\n")
            .takeIf { it.isNotEmpty() }
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(errorMessage, showOverlay) {
        if (!showOverlay) {
            errorMessage?.let { snackbarHostState.showSnackbar(it) }
        }
    }
    Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val dashboardInteraction = remember { MutableInteractionSource() }
            Box(
                Modifier.matchParentSize().clickable(
                    interactionSource = dashboardInteraction,
                    indication = null,
                    enabled = canPause,
                    onClick = onPause,
                ),
            )

                        Column(modifier = Modifier.fillMaxSize()) {
                RowerMetrics(
                    state = state,
                    now = screenState.now,
                    modifier = Modifier.fillMaxWidth().testTag("dashboardGrid"),
                )
                WorkoutGraphs(
                    regularityGraphState = regularityGraphState,
                    strokesGraphState = strokesGraphState,
                    showStrokesGraph = showStrokesGraph,
                    onSwitchGraph = { showStrokesGraph = !showStrokesGraph },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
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
                    controlPending = screenState.control.pending != null,
                    controlError = controlError,
                    confirmingStop = confirmingStop,
                    onConfirmingStopChange = { confirmingStop = it },
                    onPermission = onPermission,
                    onEnableBluetooth = onEnableBluetooth,
                    onRetry = onRetry,
                    onRestart = onResume,
                    onStop = onStop,
                )
            }
        }
    }
}

@Composable
private fun WorkoutGraphs(
    regularityGraphState: RegularityGraphState,
    strokesGraphState: Flow<StrokesGraphState>,
    showStrokesGraph: Boolean,
    onSwitchGraph: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        if (showStrokesGraph) {
            val state by strokesGraphState.collectAsStateWithLifecycle(initialValue = null)
            if (state == null) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else {
                StrokesGraph(
                    timeAxisSeconds = STROKES_GRAPH_TIME_AXIS_SECONDS,
                    initialMaxPowerWatts = STROKES_GRAPH_INITIAL_MAX_POWER_WATTS,
                    state = requireNotNull(state),
                    modifier = Modifier.matchParentSize().testTag("strokesGraph"),
                )
            }
        } else {
            RegularityGraph(
                value = regularityGraphState.value,
                labelX = "+50% spm",
                labelY = "+50% W",
                modifier = Modifier.matchParentSize().testTag("regularityGraph"),
            )
        }
        FilledTonalIconButton(
            onClick = onSwitchGraph,
            shape = CircleShape,
            modifier = Modifier.align(Alignment.TopEnd).size(56.dp).testTag("switchGraph"),
        ) {
            Icon(
                painter = painterResource(
                    if (showStrokesGraph) R.drawable.ic_regularity_graph else R.drawable.ic_strokes_graph,
                ),
                contentDescription = if (showStrokesGraph) "Show regularity graph" else "Show stroke graph",
            )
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
    regularityGraph: RegularityGraphState = RegularityGraphState(),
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
            screenState = workoutScreenState(
                state(now),
                BluetoothAvailability(permissionGranted, bluetoothEnabled, bluetoothAvailable),
                now,
                regularityGraph = regularityGraph,
            ),
            strokesGraphState = remember { flowOf(StrokesGraphState(STROKES_GRAPH_TIME_AXIS_SECONDS)) },
            onPermission = {},
            onEnableBluetooth = {},
            onRetry = {},
            onPause = {},
            onResume = {},
            onStop = {},
        )
    }

}

@Preview(name = "Stroke graph selector")
@Composable
private fun WorkoutStrokesGraphPreview() {
    val state = remember {
        flowOf(StrokesGraphState(STROKES_GRAPH_TIME_AXIS_SECONDS).apply { updateAveragePower(200f) })
    }
    RadRowerTheme {
        WorkoutGraphs(
            regularityGraphState = RegularityGraphState(),
            strokesGraphState = state,
            showStrokesGraph = true,
            onSwitchGraph = {},
            modifier = Modifier.size(width = 320.dp, height = 180.dp),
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
@Preview(name = "In progress - compact", group = "Session", widthDp = 360, heightDp = 640)
@Composable
private fun RowerInProgressPreview() {
    RowerScreenPreview(regularityGraph = RegularityGraphState(Offset(0.35f, -0.5f))) { now ->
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

@Preview(name = "Regularity graph without data", group = "Metrics")
@Composable
private fun RowerGraphWithoutDataPreview() {
    RowerScreenPreview { now -> previewSession(now, SessionState.IN_PROGRESS) }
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

@Preview(name = "Metric availability", group = "Metrics")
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
