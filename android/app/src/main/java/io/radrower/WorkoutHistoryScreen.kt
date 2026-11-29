package io.radrower

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun RadrowerScreens(
    state: RowerUiState,
    permissionGranted: Boolean,
    bluetoothEnabled: Boolean,
    bluetoothAvailable: Boolean,
    onPermission: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onRetry: () -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
    workouts: List<Workout>?,
    storageError: String?,
    exportMessage: String? = null,
    exportEnabled: Boolean = true,
    onExportEnabledChange: (Boolean) -> Unit = {},
    onDeleteWorkout: (String) -> Unit,
    deleteError: String? = null,
) {
    var showHistory by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showHistory) { showHistory = false }
    if (showHistory) {
        WorkoutHistoryScreen(
            workouts, storageError, { showHistory = false },
            exportMessage, exportEnabled, onExportEnabledChange, onDeleteWorkout, deleteError,
        )
    } else {
        RowerScreen(
            state, permissionGranted, bluetoothEnabled, bluetoothAvailable,
            onPermission, onEnableBluetooth, onRetry, onToggle, onStop,
            workouts, storageError, onHistory = { showHistory = true },
        )
    }
}

@Composable
internal fun WorkoutHistoryScreen(
    workouts: List<Workout>?,
    storageError: String?,
    onBack: () -> Unit,
    exportMessage: String? = null,
    exportEnabled: Boolean = true,
    onExportEnabledChange: (Boolean) -> Unit = {},
    onDeleteWorkout: (String) -> Unit,
    deleteError: String? = null,
) {
    val history = workouts?.filter { it.status != "recording" }
    var selectedWorkoutId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedWorkout = history?.find { it.id == selectedWorkoutId }
    if (selectedWorkout != null) {
        val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(selectedWorkout.startedAtEpochMs))
        AlertDialog(
            onDismissRequest = { selectedWorkoutId = null },
            title = { Text("Delete workout?") },
            text = { Text("Delete the workout from $date from this device? Data already sent to Health Connect will remain there.") },
            confirmButton = {
                TextButton(onClick = {
                    selectedWorkoutId = null
                    onDeleteWorkout(selectedWorkout.id)
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { selectedWorkoutId = null }) { Text("Cancel") }
            },
        )
    }
    Scaffold { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)
                .testTag("workoutHistory"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onBack) { Text("Back to dashboard") }
                    Text("Workout history", style = MaterialTheme.typography.headlineMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Export to Health Connect")
                        Switch(
                            checked = exportEnabled,
                            onCheckedChange = onExportEnabledChange,
                            modifier = Modifier.testTag("healthConnectExportSwitch").semantics {
                                contentDescription = "Export to Health Connect"
                            },
                        )
                    }
                    storageError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    deleteError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    exportMessage?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                    when {
                        history == null && storageError == null -> Text("Loading workouts…")
                        history != null && history.isEmpty() && storageError == null -> Text("No workouts saved yet.")
                    }
                }
            }
            if (history != null) {
                items(history, key = { it.id }) { workout ->
                    WorkoutHistoryItem(workout, onDelete = { selectedWorkoutId = workout.id })
                }
            }
        }
    }
}

@Composable
private fun WorkoutHistoryItem(workout: Workout, onDelete: () -> Unit) {
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(workout.startedAtEpochMs))
    val status = when (workout.status) {
        "recording" -> "In progress"
        "completed" -> "Completed"
        "interrupted" -> "Interrupted"
        else -> workout.status
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(date, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = onDelete, modifier = Modifier.testTag("deleteWorkout:${workout.id}")) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = "Delete workout")
                }
            }
            Text(if (workout.partial) "$status · partial" else status)
            Text("Duration: ${formatWorkoutDuration(workout.elapsedS)}")
            Text("Distance: ${workout.distanceM?.let { "${formatMetric("distanceM", it)} m" } ?: "—"}")
            Text("Calories: ${workout.caloriesKcal?.let { "${formatMetric("caloriesKcal", it)} kcal" } ?: "—"}")
            if (HealthConnectExport.isEligible(workout)) {
                Text(if (workout.exported) "Health Connect: exported" else "Health Connect: pending export")
            } else {
                Text("Health Connect: not eligible")
            }
        }
    }
}

internal fun formatWorkoutDuration(seconds: Double?): String {
    if (seconds == null) return "—"
    val total = seconds.toLong()
    return if (total >= 3600) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", total / 3600, total / 60 % 60, total % 60)
    } else {
        String.format(Locale.getDefault(), "%d:%02d", total / 60, total % 60)
    }
}
