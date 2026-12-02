package io.radrower.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.AndroidUiModes
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.data.WorkoutSummary
import io.radrower.ui.MetricWithTextLegend
import io.radrower.ui.MetricWithTextLegendStyles
import io.radrower.ui.RadRowerCard
import io.radrower.ui.theme.RadRowerTheme
import io.radrower.ui.theme.Typography
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.time.Instant
import java.time.Period
import java.time.ZoneId
import java.util.Locale
import kotlin.time.Duration.Companion.minutes

internal fun canAutomaticallyStartWorkout(
    state: RowerUiState,
    nowElapsedMs: Long,
): Boolean =
    state.connection == ConnectionState.STREAMING &&
            !state.controlling &&
            !state.workoutActive &&
            state.sessionState(nowElapsedMs) == SessionState.IDLE

private fun formatFirstWorkoutDate(startedAtEpochMs: Long): String {
    val zone = ZoneId.systemDefault()
    return Instant
        .ofEpochMilli(startedAtEpochMs)
        .atZone(zone)
        .toLocalDate()
        .toString()
}

internal fun formatHistorySpan(
    startedAtEpochMs: Long,
    nowEpochMs: Long,
): String {
    val zone = ZoneId.systemDefault()
    val startDate = Instant.ofEpochMilli(startedAtEpochMs).atZone(zone).toLocalDate()
    val endDate =
        Instant.ofEpochMilli(maxOf(startedAtEpochMs, nowEpochMs)).atZone(zone).toLocalDate()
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreen(
    state: RowerUiState,
    permissionGranted: Boolean,
    bluetoothEnabled: Boolean,
    bluetoothAvailable: Boolean,
    summary: WorkoutSummary?,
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

    Scaffold(
        bottomBar = {
            Row(modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 20.dp)) {
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    summary?.firstWorkoutAtEpochMs?.let { "Since ${formatFirstWorkoutDate(it)}" }
                        ?: when {
                            summary != null -> "No completed workouts yet"
                            storageError != null -> "Workout summary unavailable"
                            else -> "Loading workout history…"
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(
                "RAD ROWER",
                style = Typography.displayLarge,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
            RadRowerCard(modifier = Modifier.fillMaxWidth()) {
                MetricWithTextLegend(
                    value =
                        summary?.let {
                            NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }
                                .format(
                                    (it.distanceM / 1_000.0).toLong(),
                                )
                        }
                            ?: "—",
                    unit = "km",
                    legend = "ODO",
                    styles = MetricWithTextLegendStyles.heading1,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                RadRowerCard(modifier = Modifier.weight(1f)) {
                    MetricWithTextLegend(
                        value = summary?.let { formatTotalWorkoutTime(it.workoutDurationS) } ?: "—",
                        unit = "",
                        legend = "Total time",
                        styles = MetricWithTextLegendStyles.normal,
                    )
                }
                RadRowerCard(modifier = Modifier.weight(1f), onClick = onHistory) {
                    MetricWithTextLegend(
                        value = summary?.workoutCount?.toString() ?: "0",
                        unit = "workouts",
                        legend = "History",
                        styles = MetricWithTextLegendStyles.normal,
                    )
                }
            }
            Button(
                onClick = onStartWorkout,
                enabled = bluetoothAvailable && !connectionInProgress,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("startWorkoutButton"),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(vertical = 28.dp),
                ) {
                    Text(
                        "START",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    if (connectionInProgress) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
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

@Preview(uiMode = AndroidUiModes.UI_MODE_NIGHT_YES)
@Composable
private fun HomeScreenPreviewDark() {
    HomeScreenPreview()
}

@Preview(uiMode = AndroidUiModes.UI_MODE_NIGHT_UNDEFINED)
@Composable
private fun HomeScreenPreviewLight() {
    HomeScreenPreview()
}

@Composable
private fun HomeScreenPreview() {
    val nowEpochMs = System.currentTimeMillis()
    RadRowerTheme {
        HomeScreen(
            state = RowerUiState(connection = ConnectionState.DISCONNECTED),
            permissionGranted = true,
            bluetoothEnabled = true,
            bluetoothAvailable = true,
            summary =
                WorkoutSummary(
                    workoutCount = 1,
                    distanceM = 12_500.0,
                    workoutDurationS = 3_600.0,
                    firstWorkoutAtEpochMs = nowEpochMs - 7L * 24 * 60 * 60 * 1_000,
                ),
            storageError = null,
            onStartWorkout = {},
            onHistory = {},
        )
    }
}
