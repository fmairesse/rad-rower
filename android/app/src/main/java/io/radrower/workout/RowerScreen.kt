package io.radrower.workout

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.Reading
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.data.Workout
import io.radrower.ui.formatMetric
import io.radrower.ui.theme.RadRowerTheme
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

private data class MetricDefinition(
    val key: String,
    val label: String,
    val unit: String,
    val note: String = "",
)

private val metrics =
    listOf(
        MetricDefinition("powerW", "Power", "W"),
        MetricDefinition("elapsedS", "Elapsed time", ""),
        MetricDefinition("distanceM", "Distance", "m"),
        MetricDefinition("paceSPer500M", "Pace", "/ 500 m"),
        MetricDefinition("averagePace", "Average pace", "/ 500 m", "Unvalidated metric"),
        MetricDefinition("heartRateBpm", "Heart rate", "bpm"),
        MetricDefinition("cadenceSpm", "Cadence", "str/min"),
        MetricDefinition("strokesCount", "Stroke count", "strokes"),
        MetricDefinition("speedKmh", "Speed", "km/h", "Calculated from pace"),
        MetricDefinition("resistanceLevel", "Resistance", "/ 24"),
        MetricDefinition("caloriesKcal", "Calories", "kcal"),
        MetricDefinition("paused", "Paused time", "", "Unvalidated metric"),
        MetricDefinition("caloriesPerHour", "Estimated burn", "kcal/h", "Unvalidated metric"),
        MetricDefinition("averageWatts", "Average power", "W", "Unvalidated metric"),
    )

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
    workouts: List<Workout>? = emptyList(),
    storageError: String? = null,
    onHistory: () -> Unit = {},
    onHome: () -> Unit = {},
) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1_000.milliseconds)
        }
    }
    val sessionState = state.sessionState(now)
    val ready = state.connection == ConnectionState.STREAMING && !state.controlling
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
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val spacing = 12.dp
            val availableWidth = maxWidth - 32.dp
            val columns = maxOf(2, ((availableWidth + spacing) / (160.dp + spacing)).toInt())
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                modifier = Modifier.fillMaxSize().testTag("dashboardGrid"),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OutlinedButton(onClick = onHome) { Text("Home") }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("RADROWER", style = MaterialTheme.typography.headlineMedium)
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("ProForm Sport RL", style = MaterialTheme.typography.titleMedium)
                }
                if (state.connection != ConnectionState.STREAMING || sessionState != SessionState.IN_PROGRESS) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(status, style = MaterialTheme.typography.titleMedium)
                                Text("The rower must be on and disconnected from other apps.")
                                if (!permissionGranted && bluetoothAvailable) {
                                    Button(onClick = onPermission) { Text("Allow Bluetooth") }
                                } else if (!bluetoothEnabled && bluetoothAvailable) {
                                    Button(onClick = onEnableBluetooth) { Text("Turn on Bluetooth") }
                                } else if (state.connection == ConnectionState.DISCONNECTED && bluetoothAvailable) {
                                    Button(onClick = onRetry) { Text("Retry connection") }
                                }
                                state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
                if (state.connection == ConnectionState.STREAMING || state.workoutActive) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Session", style = MaterialTheme.typography.titleLarge)
                                Text(
                                    when (sessionState) {
                                        SessionState.IDLE -> "Idle"
                                        SessionState.IN_PROGRESS -> "In progress"
                                        SessionState.PAUSED -> "Paused"
                                        SessionState.FINISHED -> "Finished"
                                        null -> "State unavailable"
                                    },
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = onToggle,
                                        enabled =
                                            ready &&
                                                sessionState in listOf(SessionState.IDLE, SessionState.IN_PROGRESS, SessionState.PAUSED),
                                    ) {
                                        Text(
                                            when (sessionState) {
                                                SessionState.IN_PROGRESS -> "Pause"
                                                SessionState.PAUSED -> "Resume"
                                                else -> "Start"
                                            },
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = onStop,
                                        enabled =
                                            !state.controlling && (state.workoutActive ||
                                                ready && sessionState in listOf(SessionState.IN_PROGRESS, SessionState.PAUSED)),
                                    ) {
                                        Text("Stop")
                                    }
                                }
                                if (state.controlling) Text("Waiting for the rower to confirm…")
                                if (sessionState == SessionState.IN_PROGRESS) {
                                    state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                }
                            }
                        }
                    }
                }
                if (sessionState != SessionState.IN_PROGRESS) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Workouts", style = MaterialTheme.typography.titleLarge)
                                storageError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                if (workouts != null) {
                                    Text("${workouts.size} saved on this device")
                                } else if (storageError == null) {
                                    Text("Loading workouts…")
                                }
                                OutlinedButton(onClick = onHistory) { Text("View workout history") }
                            }
                        }
                    }
                }
                if (sessionState == SessionState.IN_PROGRESS) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("Live metrics", style = MaterialTheme.typography.titleLarge)
                    }
                    items(metrics, key = { it.key }) { definition ->
                        val reading = state.readings[definition.key]
                        val stale =
                            reading != null &&
                                (state.connection != ConnectionState.STREAMING || now - reading.receivedAt > 5_000)
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                Text(definition.label, style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "${formatMetric(definition.key, reading?.value)} ${definition.unit}",
                                    style = MaterialTheme.typography.headlineSmall,
                                )
                                Text(
                                    when {
                                        reading == null -> "Waiting for data"
                                        stale -> "Last value · not up to date"
                                        reading.value == null && definition.key == "resistanceLevel" ->
                                            "Level not reported by the rower"
                                        reading.value == null -> "Value unavailable"
                                        definition.note.isNotEmpty() -> definition.note
                                        else -> "Data from the rower"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Preview(name = "Workout not started", showSystemUi = true)
@Composable
private fun RowerScreenIdlePreview() {
    val now = SystemClock.elapsedRealtime()
    RadRowerTheme {
        RowerScreen(
            state =
                RowerUiState(
                    connection = ConnectionState.STREAMING,
                    readings = mapOf("sessionState" to Reading(1, now)),
                ),
            permissionGranted = true,
            bluetoothEnabled = true,
            bluetoothAvailable = true,
            onPermission = {},
            onEnableBluetooth = {},
            onRetry = {},
            onToggle = {},
            onStop = {},
        )
    }
}

@Preview(name = "Workout in progress", showSystemUi = true)
@Composable
private fun RowerScreenActiveWorkoutPreview() {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1_000.milliseconds)
        }
    }
    RadRowerTheme {
        RowerScreen(
            state =
                RowerUiState(
                    connection = ConnectionState.STREAMING,
                    readings =
                        mapOf(
                            "sessionState" to Reading(2, now),
                            "powerW" to Reading(142, now),
                            "paceSPer500M" to Reading(132, now),
                            "averagePace" to Reading(145, now),
                            "heartRateBpm" to Reading(128, now),
                            "cadenceSpm" to Reading(26, now),
                            "distanceM" to Reading(1_250, now),
                            "strokesCount" to Reading(68, now),
                            "speedKmh" to Reading(13.6, now),
                            "resistanceLevel" to Reading(12, now),
                            "elapsedS" to Reading(310, now),
                            "caloriesKcal" to Reading(42, now),
                            "paused" to Reading(0, now),
                            "caloriesPerHour" to Reading(487, now),
                            "averageWatts" to Reading(136, now),
                        ),
                ),
            permissionGranted = true,
            bluetoothEnabled = true,
            bluetoothAvailable = true,
            onPermission = {},
            onEnableBluetooth = {},
            onRetry = {},
            onToggle = {},
            onStop = {},
        )
    }
}
