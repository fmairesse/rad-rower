package io.radrower.workout

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState

@Composable
internal fun PauseOverlay(
    state: RowerUiState,
    sessionState: SessionState?,
    status: String,
    connected: Boolean,
    ready: Boolean,
    permissionGranted: Boolean,
    bluetoothEnabled: Boolean,
    bluetoothAvailable: Boolean,
    controlPending: Boolean,
    controlError: String?,
    confirmingStop: Boolean,
    onConfirmingStopChange: (Boolean) -> Unit,
    onPermission: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onRetry: () -> Unit,
    onRestart: () -> Unit,
    onStop: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.85f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ).testTag("pauseOverlay"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!connected) {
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
            if (state.controlling || controlPending) {
                Text("Waiting for the rower to confirm…")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirmingStop) {
                    Button(
                        onClick = onStop,
                        enabled = !state.controlling && !controlPending && state.workoutActive,
                    ) { Text("Confirm stop") }
                    OutlinedButton(onClick = { onConfirmingStopChange(false) }) { Text("Cancel") }
                } else {
                    Button(
                        onClick = onRestart,
                        enabled = ready && !controlPending && sessionState == SessionState.PAUSED,
                    ) { Text("Restart") }
                    OutlinedButton(
                        onClick = { onConfirmingStopChange(true) },
                        enabled = !state.controlling && !controlPending && state.workoutActive,
                    ) { Text("Stop") }
                }
            }
        }
    }
}
