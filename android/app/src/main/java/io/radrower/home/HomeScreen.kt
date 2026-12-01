package io.radrower.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.data.Workout
import io.radrower.ui.theme.RadRowerTheme
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.Period
import java.time.ZoneId
import java.util.Locale
import kotlin.time.Duration.Companion.minutes

internal data class HomeSummary(
    val workoutCount: Int,
    val distanceKm: Long,
    val workoutDurationS: Double,
    val firstWorkoutAtEpochMs: Long?,
)

internal fun summarizeWorkouts(workouts: List<Workout>): HomeSummary {
    val history = workouts.filter { it.status != "recording" }
    val distanceM =
        history.sumOf { workout ->
            workout.distanceM?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        }
    val durationS =
        history.sumOf { workout ->
            workout.elapsedS?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        }
    return HomeSummary(
        workoutCount = history.size,
        distanceKm = (distanceM / 1_000.0).toLong(),
        workoutDurationS = durationS,
        firstWorkoutAtEpochMs = history.minOfOrNull { it.startedAtEpochMs },
    )
}

internal fun canAutomaticallyStartWorkout(
    state: RowerUiState,
    nowElapsedMs: Long,
): Boolean =
    state.connection == ConnectionState.STREAMING &&
        !state.controlling &&
        !state.workoutActive &&
        state.sessionState(nowElapsedMs) == SessionState.IDLE

internal fun formatHistorySpan(
    startedAtEpochMs: Long,
    nowEpochMs: Long,
): String {
    val zone = ZoneId.systemDefault()
    val startDate = Instant.ofEpochMilli(startedAtEpochMs).atZone(zone).toLocalDate()
    val endDate = Instant.ofEpochMilli(maxOf(startedAtEpochMs, nowEpochMs)).atZone(zone).toLocalDate()
    val period = Period.between(startDate, endDate)
    if (period.isZero) return "today"
    val parts =
        when {
            period.years > 0 -> {
                listOfNotNull(
                    "${period.years} ${plural(period.years, "year")}",
                    period.months.takeIf { it > 0 }?.let { "$it ${plural(it, "month")}" },
                )
            }

            period.months > 0 -> {
                listOfNotNull(
                    "${period.months} ${plural(period.months, "month")}",
                    period.days.takeIf { it > 0 }?.let { "$it ${plural(it, "day")}" },
                )
            }

            period.days > 0 -> {
                listOf("${period.days} ${plural(period.days, "day")}")
            }

            else -> {
                listOf("less than a day")
            }
        }
    return "in the last ${parts.joinToString(", ")}"
}

private fun plural(
    value: Int,
    unit: String,
) = if (value == 1) unit else "${unit}s"

internal fun formatTotalWorkoutTime(seconds: Double): String {
    val totalMinutes = (seconds / 60.0).toLong()
    return String.format(Locale.getDefault(), "%d h %02d min", totalMinutes / 60, totalMinutes % 60)
}

@Composable
internal fun HomeScreen(
    state: RowerUiState,
    permissionGranted: Boolean,
    bluetoothEnabled: Boolean,
    bluetoothAvailable: Boolean,
    workouts: List<Workout>?,
    storageError: String?,
    onStartWorkout: () -> Unit,
    onHistory: () -> Unit,
) {
    var nowEpochMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1.minutes)
            nowEpochMs = System.currentTimeMillis()
        }
    }
    val summary = workouts?.let(::summarizeWorkouts)
    val connectionInProgress =
        state.connection != ConnectionState.DISCONNECTED &&
            state.connection != ConnectionState.STREAMING
    val bluetoothStatus =
        when {
            state.connection == ConnectionState.STREAMING -> "Bluetooth connected"
            !bluetoothAvailable -> "Bluetooth unavailable"
            !permissionGranted -> "Bluetooth permission required"
            !bluetoothEnabled -> "Bluetooth is off"
            else -> "Bluetooth not connected"
        }

    Scaffold { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text("RADROWER", style = MaterialTheme.typography.headlineMedium)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Total distance", style = MaterialTheme.typography.titleMedium)
                Text(
                    summary?.let { "${it.distanceKm} km" } ?: "— km",
                    style = MaterialTheme.typography.displayLarge,
                    modifier = Modifier.testTag("homeDistance"),
                )
                Text(
                    summary?.firstWorkoutAtEpochMs?.let { formatHistorySpan(it, nowEpochMs) }
                        ?: when {
                            summary != null -> "No workouts yet"
                            storageError != null -> "Workout summary unavailable"
                            else -> "Loading workout history…"
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Total workout time", style = MaterialTheme.typography.titleMedium)
                Text(
                    summary?.let { formatTotalWorkoutTime(it.workoutDurationS) } ?: "—",
                    style = MaterialTheme.typography.headlineMedium,
                )
            }
            OutlinedButton(onClick = onHistory, modifier = Modifier.fillMaxWidth()) {
                Text("Workout history (${summary?.workoutCount?.toString() ?: "—"})")
            }
            Button(
                onClick = onStartWorkout,
                enabled = bluetoothAvailable && !connectionInProgress,
                modifier = Modifier.fillMaxWidth().testTag("startWorkoutButton"),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Start workout")
                    if (connectionInProgress) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("Connecting…")
                        }
                    } else {
                        Text(bluetoothStatus, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            storageError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (!connectionInProgress) {
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Preview(name = "Home screen", showSystemUi = true)
@Composable
private fun HomeScreenPreview() {
    val nowEpochMs = System.currentTimeMillis()
    RadRowerTheme {
        HomeScreen(
            state = RowerUiState(connection = ConnectionState.DISCONNECTED),
            permissionGranted = true,
            bluetoothEnabled = true,
            bluetoothAvailable = true,
            workouts =
                listOf(
                    Workout(
                        id = "preview-workout",
                        startedAtEpochMs = nowEpochMs - 7L * 24 * 60 * 60 * 1_000,
                        startedOffsetS = 0,
                        lastSampleAtEpochMs = nowEpochMs,
                        lastSampleOffsetS = 3_600,
                        status = "completed",
                        partial = false,
                        distanceM = 12_500.0,
                        elapsedS = 3_600.0,
                    ),
                ),
            storageError = null,
            onStartWorkout = {},
            onHistory = {},
        )
    }
}
