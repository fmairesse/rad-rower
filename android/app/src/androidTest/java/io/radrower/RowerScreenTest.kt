package io.radrower

import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.workout.RowerScreen
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RowerScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun sessionReadings(code: Int, receivedAt: Long) =
        RowerReadings(sessionState = MetricReading(SessionState.fromCode(code), receivedAt))

    private fun RowerReadings.withSession(code: Int, receivedAt: Long) =
        copy(sessionState = MetricReading(SessionState.fromCode(code), receivedAt))

    @Test fun permissionIsRequestedFromScreen() {
        var requests = 0
        compose.setContent {
            RowerScreen(
                RowerUiState(),
                permissionGranted = false,
                bluetoothEnabled = false,
                bluetoothAvailable = true,
                { requests++ },
                {},
                {},
                {},
                {},
            )
        }
        compose.onNodeWithText("Bluetooth permission is required.").assertIsDisplayed()
        compose.onAllNodesWithText("Session").assertCountEquals(0)
        compose.onNodeWithText("Allow Bluetooth").performClick()
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test fun tapPausesAndOverlayCanResumeOrConfirmStop() {
        var toggles = 0
        var stops = 0
        val now = SystemClock.elapsedRealtime()
        var state by mutableStateOf(
            RowerUiState(
                ConnectionState.STREAMING,
                RowerReadings(
                    sessionState = MetricReading(SessionState.IN_PROGRESS, now),
                    powerW = MetricReading(300.0, now),
                ),
                workoutActive = true,
            ),
        )
        compose.setContent {
            RowerScreen(
                state,
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = {
                    toggles++
                    state = state.copy(controlling = true)
                },
                onStop = { stops++ },
            )
        }
        compose.onAllNodesWithText("Connected to I_RW").assertCountEquals(0)
        compose.onAllNodesWithText("Session").assertCountEquals(0)
        compose.onNodeWithText("300 W").assertIsDisplayed()
        compose.onNodeWithTag("dashboardGrid").performTouchInput { click(center) }
        compose.onNodeWithText("Restart").assertIsNotEnabled()
        compose.onNodeWithText("Stop").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1, toggles)
            state = state.copy(
                readings = state.readings.withSession(3, SystemClock.elapsedRealtime()),
                controlling = false,
            )
        }
        compose.onNodeWithText("300 W").assertExists()
        compose.onNodeWithText("Stop").assertIsEnabled().performClick()
        compose.onNodeWithText("Confirm stop").assertIsEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Restart").assertIsEnabled().performClick()
        compose.onNodeWithText("Restart").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(2, toggles)
            state = state.copy(
                readings = state.readings.withSession(2, SystemClock.elapsedRealtime()),
                controlling = false,
            )
        }
        compose.onNodeWithTag("pauseOverlay").assertDoesNotExist()
        compose.onNodeWithTag("dashboardGrid").performTouchInput { click(center) }
        compose.runOnIdle {
            state = state.copy(
                readings = state.readings.withSession(3, SystemClock.elapsedRealtime()),
                controlling = false,
            )
        }
        compose.onNodeWithText("Stop").performClick()
        compose.onNodeWithText("Confirm stop").performClick()
        compose.runOnIdle {
            assertEquals(3, toggles)
            assertEquals(1, stops)
        }
    }

    @Test fun automaticPauseAndDisconnectedWorkoutKeepStopAvailable() {
        var stops = 0
        var state by mutableStateOf(
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings = sessionReadings(3, SystemClock.elapsedRealtime()),
                workoutActive = true,
            ),
        )
        compose.setContent {
            RowerScreen(
                state,
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = {},
                onStop = { stops++ },
            )
        }
        compose.onNodeWithText("Restart").assertIsEnabled()
        compose.runOnIdle {
            state = state.copy(connection = ConnectionState.SCANNING, message = "Connection lost.")
        }
        compose.onNodeWithText("Searching for I_RW…").assertIsDisplayed()
        compose.onNodeWithText("Connection lost.").assertIsDisplayed()
        compose.onNodeWithText("Restart").assertIsNotEnabled()
        compose.onNodeWithText("Stop").assertIsEnabled().performClick()
        compose.onNodeWithText("Confirm stop").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, stops) }
    }

    @Test fun unknownStateKeepsStopAvailableWithoutEnablingRestart() {
        val now = SystemClock.elapsedRealtime()
        compose.setContent {
            RowerScreen(
                RowerUiState(
                    connection = ConnectionState.STREAMING,
                    readings = RowerReadings(sessionState = MetricReading(SessionState.UNKNOWN, now)),
                    workoutActive = true,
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
        compose.onNodeWithText("Restart").assertIsNotEnabled()
        compose.onNodeWithText("Stop").assertIsEnabled()
    }

    @Test fun ignoredPauseRequestShowsErrorAndAllowsRetry() {
        var requests = 0
        val now = SystemClock.elapsedRealtime()
        compose.setContent {
            RowerScreen(
                RowerUiState(
                    connection = ConnectionState.STREAMING,
                    readings = sessionReadings(2, now),
                    workoutActive = true,
                ),
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = { requests++ },
                onStop = {},
            )
        }
        compose.onNodeWithTag("dashboardGrid").performTouchInput { click(center) }
        compose.onNodeWithText("Waiting for the rower to confirm…").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(10_100)
        compose.onNodeWithText("The rower did not start the command. Check its connection and try again.")
            .assertIsDisplayed()
        compose.onNodeWithTag("dashboardGrid").performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(2, requests) }
    }

    @Test fun metricsGridAdaptsToAvailableWidth() {
        var width by mutableStateOf(320.dp)
        val now = SystemClock.elapsedRealtime()
        compose.setContent {
            Box(Modifier.requiredWidth(width)) {
                RowerScreen(
                    RowerUiState(
                        ConnectionState.STREAMING,
                        sessionReadings(2, now),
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

        fun bounds(label: String) = compose.onNodeWithText(label).fetchSemanticsNode().boundsInRoot

        val power = bounds("Power")
        val elapsedS = bounds("Elapsed time")
        val distance = bounds("Distance")
        assertEquals(power.top, elapsedS.top, 0.5f)
        assertTrue(elapsedS.left > power.left)
        assertTrue(distance.top > power.top)

        compose.runOnIdle { width = 700.dp }
        compose.onNodeWithTag("dashboardGrid").performScrollToNode(hasText("Cadence"))
        val widePower = bounds("Power")
        val wideDistance = bounds("Distance")
        val wideHeartRate = bounds("Heart rate")
        val widePace = bounds("Pace")
        val wideCadence = bounds("Cadence")
        assertEquals(widePower.top, wideDistance.top, 0.5f)
        assertTrue(wideDistance.left > widePower.left)
        assertTrue(wideHeartRate.top > widePower.top)
        assertEquals(wideHeartRate.top, wideCadence.top, 0.5f)
        assertEquals(wideCadence.top, widePace.top, 0.5f)
        assertTrue(wideCadence.top > widePower.top)
    }

    @Test fun displaysSelectedMetricsAndTheirAvailability() {
        val now = SystemClock.elapsedRealtime()
        var state by mutableStateOf(
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings = RowerReadings(
                    sessionState = MetricReading(SessionState.IN_PROGRESS, now),
                    powerW = MetricReading(300.0, now - 6_000),
                    elapsedS = MetricReading(null, now),
                    distanceM = MetricReading(500.0, now),
                    cadenceSpm = MetricReading(26.0, now),
                    paceSPer500M = MetricReading(132.0, now),
                    resistanceLevel = MetricReading(32, now),
                ),
                workoutActive = true,
            ),
        )
        compose.setContent {
            RowerScreen(
                state,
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
        compose.onNodeWithText("300 W").assertIsDisplayed()
        compose.onNodeWithText("Last value · not up to date").assertIsDisplayed()
        compose.onNodeWithText("Value unavailable").assertIsDisplayed()
        compose.onNodeWithTag("dashboardGrid").performScrollToNode(hasText("Heart rate"))
        compose.onNodeWithText("500 m").assertIsDisplayed()
        compose.onNodeWithText("Waiting for data").assertIsDisplayed()
        compose.onNodeWithTag("dashboardGrid").performScrollToNode(hasText("Pace"))
        compose.onNodeWithText("26 str/min").assertIsDisplayed()
        compose.onNodeWithText("2:12 / 500 m").assertIsDisplayed()
        compose.onAllNodesWithText("Resistance").assertCountEquals(0)

        compose.runOnIdle {
            state = state.copy(
                readings = state.readings.copy(
                    paceSPer500M = MetricReading(125.0, SystemClock.elapsedRealtime()),
                ),
            )
        }
        compose.onNodeWithText("2:05 / 500 m").assertIsDisplayed()
    }

    @Test fun errorsAndConnectionRecoveryRemainVisibleWithoutConnectionCard() {
        val now = SystemClock.elapsedRealtime()
        var state by mutableStateOf(
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings = sessionReadings(1, now),
            ),
        )
        compose.setContent {
            RowerScreen(
                state,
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

        compose.onAllNodesWithText("Connected to I_RW").assertCountEquals(0)
        compose.onAllNodesWithText("The rower must be on and disconnected from other apps.").assertCountEquals(0)
        compose.runOnIdle {
            state = state.copy(
                readings = sessionReadings(2, SystemClock.elapsedRealtime()),
                message = "Session command failed.",
            )
        }
        compose.onAllNodesWithText("Connected to I_RW").assertCountEquals(0)
        compose.onNodeWithText("Session command failed.").assertIsDisplayed()

        compose.runOnIdle {
            state = state.copy(readings = sessionReadings(3, SystemClock.elapsedRealtime()))
        }
        compose.onAllNodesWithText("Connected to I_RW").assertCountEquals(0)
        compose.onAllNodesWithText("Session command failed.").assertCountEquals(1)

        compose.runOnIdle {
            state = state.copy(
                connection = ConnectionState.DISCONNECTED,
                readings = sessionReadings(2, SystemClock.elapsedRealtime()),
            )
        }
        compose.onNodeWithText("Disconnected").assertIsDisplayed()
        compose.onNodeWithText("Retry connection").assertIsDisplayed()
    }

    @Test fun staleSessionCannotBeResumedButActiveWorkoutCanBeStopped() {
        compose.setContent {
            RowerScreen(
                RowerUiState(
                    ConnectionState.STREAMING,
                    sessionReadings(2, SystemClock.elapsedRealtime() - 6_000),
                    workoutActive = true,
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
        compose.onAllNodesWithText("Connected to I_RW").assertCountEquals(0)
        compose.onAllNodesWithText("State unavailable").assertCountEquals(0)
        compose.onNodeWithText("Restart").assertIsNotEnabled()
        compose.onNodeWithText("Stop").assertIsEnabled()
    }
}
