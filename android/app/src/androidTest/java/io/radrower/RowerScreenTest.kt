package io.radrower

import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.bluetooth.WorkoutAction
import io.radrower.workout.BluetoothAvailability
import io.radrower.workout.MinutesMetricCard
import io.radrower.workout.CadenceMetricCard
import io.radrower.workout.DistanceMetricCard
import io.radrower.workout.PowerMetricCard
import io.radrower.workout.ResistanceMetricCard
import io.radrower.workout.StrokesGraphState
import io.radrower.workout.WorkoutControlState
import io.radrower.workout.workoutScreenState
import io.radrower.workout.RowerScreen as WorkoutRowerScreen
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import io.radrower.ui.theme.RadRowerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.DecimalFormatSymbols
import java.text.NumberFormat

class RowerScreenTest {
    @get:Rule val compose = createComposeRule()
    private val strokesGraphState = MutableStateFlow(StrokesGraphState(12f))

    private fun sessionReadings(code: Int, receivedAt: Long) =
        RowerReadings(sessionState = MetricReading(SessionState.fromCode(code), receivedAt))

    private fun RowerReadings.withSession(code: Int, receivedAt: Long) =
        copy(sessionState = MetricReading(SessionState.fromCode(code), receivedAt))

    @Test fun permissionIsRequestedFromScreen() {
        var requests = 0
        compose.setContent {
            RowerScreen(
                RowerUiState(workoutActive = true),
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
        compose.onNodeWithText("300").assertIsDisplayed()
        compose.onNodeWithText("W").assertIsDisplayed()
        compose.onNodeWithTag("strokesGraph").performTouchInput { click(center) }
        compose.onNodeWithText("Restart").assertIsNotEnabled()
        compose.onNodeWithText("Stop").assertIsNotEnabled()
        compose.onNodeWithTag("pauseOverlay").performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(1, toggles)
            state = state.copy(
                readings = state.readings.withSession(3, SystemClock.elapsedRealtime()),
                controlling = false,
            )
        }
        compose.onNodeWithText("300").assertExists()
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

    @Test fun connectionLossWithoutAnActiveWorkoutDoesNotShowPauseOverlay() {
        var pauses = 0
        compose.setContent {
            RowerScreen(
                RowerUiState(
                    connection = ConnectionState.DISCONNECTED,
                    message = "Connection lost.",
                ),
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = { pauses++ },
                onStop = {},
            )
        }
        compose.onNodeWithTag("pauseOverlay").assertDoesNotExist()
        compose.onNodeWithText("Connection lost.").assertIsDisplayed()
        compose.onNodeWithTag("dashboardGrid").performTouchInput { click(center) }
        compose.onNodeWithTag("strokesGraph").performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(0, pauses) }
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

    @Test fun pauseIntentAndPersistentCommandErrorAreRenderedFromScreenState() {
        var requests = 0
        val now = SystemClock.elapsedRealtime()
        val screenState = workoutScreenState(
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings = sessionReadings(2, now),
                workoutActive = true,
            ),
            BluetoothAvailability(permissionGranted = true, enabled = true, available = true),
            now,
            WorkoutControlState(error = "The rower did not confirm the state change."),
        )
        compose.setContent {
            WorkoutRowerScreen(
                screenState = screenState,
                strokesGraphState = strokesGraphState,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onPause = { requests++ },
                onResume = {},
                onStop = {},
            )
        }
        compose.onNodeWithText("The rower did not confirm the state change.").assertIsDisplayed()
        compose.onNodeWithTag("dashboardGrid").performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test fun pendingCommandKeepsTheOverlayAndDisablesPauseAndStopControls() {
        val now = SystemClock.elapsedRealtime()
        val screenState = workoutScreenState(
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings = sessionReadings(2, now),
                workoutActive = true,
            ),
            BluetoothAvailability(permissionGranted = true, enabled = true, available = true),
            now,
            WorkoutControlState(pending = WorkoutAction.PAUSE),
        )
        compose.setContent {
            WorkoutRowerScreen(
                screenState = screenState,
                strokesGraphState = strokesGraphState,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onPause = {},
                onResume = {},
                onStop = {},
            )
        }
        compose.onNodeWithText("Waiting for the rower to confirm…").assertIsDisplayed()
        compose.onNodeWithText("Restart").assertIsNotEnabled()
        compose.onNodeWithText("Stop").assertIsNotEnabled()
    }

    @Test fun metricsGridAdaptsToAvailableWidth() {
        var width by mutableStateOf(320.dp)
        val now = SystemClock.elapsedRealtime()
        compose.setContent {
            Box(Modifier.requiredWidth(width)) {
                RowerScreen(
                    RowerUiState(
                        ConnectionState.STREAMING,
                        RowerReadings(
                            sessionState = MetricReading(SessionState.IN_PROGRESS, now),
                            powerW = MetricReading(142.0, now),
                            elapsedS = MetricReading(310.0, now),
                            distanceM = MetricReading(125.0, now),
                            heartRateBpm = MetricReading(128, now),
                            cadenceSpm = MetricReading(26.0, now),
                            paceSPer500M = MetricReading(132.0, now),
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

        val narrowWidth = compose.onNodeWithTag("dashboardGrid").fetchSemanticsNode().boundsInRoot.width
        assertTrue(narrowWidth > 0f)

        compose.runOnIdle { width = 700.dp }
        val wideWidth = compose.onNodeWithTag("dashboardGrid").fetchSemanticsNode().boundsInRoot.width
        assertTrue(wideWidth > narrowWidth)
    }

    @Composable
    private fun RowerScreen(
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
        val now = SystemClock.elapsedRealtime()
        WorkoutRowerScreen(
            screenState = workoutScreenState(
                state,
                BluetoothAvailability(permissionGranted, bluetoothEnabled, bluetoothAvailable),
                now,
                control = if (state.controlling && state.sessionState(now) == SessionState.IN_PROGRESS) {
                    WorkoutControlState(pending = WorkoutAction.PAUSE)
                } else {
                    WorkoutControlState()
                },
            ),
            strokesGraphState = strokesGraphState,
            onPermission = onPermission,
            onEnableBluetooth = onEnableBluetooth,
            onRetry = onRetry,
            onPause = onToggle,
            onResume = onToggle,
            onStop = onStop,
        )
    }

    @Test fun strokesGraphIsAlwaysDisplayed() {
        var pauses = 0
        val now = SystemClock.elapsedRealtime()
        val screenState = workoutScreenState(
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings = sessionReadings(2, now),
                workoutActive = true,
            ),
            BluetoothAvailability(permissionGranted = true, enabled = true, available = true),
            now,
        )
        compose.setContent {
            WorkoutRowerScreen(
                screenState = screenState,
                strokesGraphState = strokesGraphState,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onPause = { pauses++ },
                onResume = {},
                onStop = {},
            )
        }

        compose.onNodeWithTag("strokesGraph").assertIsDisplayed()
        compose.onNodeWithTag("switchGraph").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, strokesGraphState.subscriptionCount.value) }
        compose.onNodeWithTag("strokesGraph").performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, pauses) }
    }

    @Test fun workoutMetricValuesUseMonospaceButUnitsKeepThemeFontInAppAndPreviews() {
        var inspectionMode by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalInspectionMode provides inspectionMode) {
                RadRowerTheme {
                    Column {
                        PowerMetricCard(MetricReading(142.0, 0L), ConnectionState.STREAMING, 0L)
                        CadenceMetricCard(MetricReading(26.0, 0L), ConnectionState.STREAMING, 0L)
                        ResistanceMetricCard(MetricReading(15, 0L), ConnectionState.STREAMING, 0L)
                        DistanceMetricCard(MetricReading(999.0, 0L), ConnectionState.STREAMING, 0L)
                        DistanceMetricCard(MetricReading(1_256.0, 0L), ConnectionState.STREAMING, 0L)
                        MinutesMetricCard(MetricReading(123.0, 0L), ConnectionState.STREAMING, 0L, unit = "/ 500 m")
                    }
                }
            }
        }

        fun fontFamily(text: String): FontFamily? {
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                it(results)
            }
            return results.single().layoutInput.style.fontFamily
        }

        val numberFormat = NumberFormat.getIntegerInstance()
        val fraction = "${DecimalFormatSymbols.getInstance().decimalSeparator}${numberFormat.format(26)}"
        for (preview in listOf(false, true)) {
            compose.runOnIdle { inspectionMode = preview }
            for (text in listOf("142", "26", "15", "999", numberFormat.format(1), fraction, "2′03")) {
                assertEquals(FontFamily.Monospace, fontFamily(text))
            }
            for (text in listOf("W", "spm", "m", "km", "/ 500 m")) {
                assertEquals(FontFamily.Default, fontFamily(text))
            }
        }
    }

    @Test fun minutesCardFormatsSecondsWithThemeSeparatorAndOptionalUnit() {
        var reading by mutableStateOf<MetricReading<Double>?>(MetricReading(0.0, 0L))
        var unit by mutableStateOf<String?>(null)
        var now by mutableStateOf(0L)
        compose.setContent {
            RadRowerTheme {
                MinutesMetricCard(reading, ConnectionState.STREAMING, now, unit = unit)
            }
        }

        for ((seconds, expected) in listOf(0.0 to "0′00", 59.0 to "0′59", 60.0 to "1′00", 123.9 to "2′03", 3_723.0 to "62′03")) {
            compose.runOnIdle { reading = MetricReading(seconds, 0L) }
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(expected).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val input = results.single().layoutInput
            assertEquals(FontFamily.Monospace, input.style.fontFamily)
            val span = input.text.spanStyles.single()
            val separator = expected.indexOf('′')
            assertEquals(separator, span.start)
            assertEquals(separator + 1, span.end)
            assertEquals(FontFamily.Default, span.item.fontFamily)
        }

        compose.onNodeWithText("/500m").assertDoesNotExist()
        compose.runOnIdle {
            unit = "/500m"
            now = 6_000L
        }
        compose.onNodeWithText("/500m").assertIsDisplayed()
        val staleResults = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("62′03").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(staleResults) }
        assertEquals(FontStyle.Italic, staleResults.single().layoutInput.style.fontStyle)

        compose.runOnIdle { reading = MetricReading(null, 0L) }
        compose.onNodeWithText("—").assertIsDisplayed()
        compose.runOnIdle { reading = null }
        compose.onNodeWithText("—").assertIsDisplayed()
        compose.onNodeWithText("/500m").assertIsDisplayed()
    }

    @Test fun distanceCardSwitchesUnitsAndDisplaysSeparateFraction() {
        val now = SystemClock.elapsedRealtime()
        var reading by mutableStateOf<MetricReading<Double>?>(MetricReading(999.0, now))
        compose.setContent {
            DistanceMetricCard(reading, ConnectionState.STREAMING, now)
        }

        val integerFormat = NumberFormat.getIntegerInstance()
        val separator = DecimalFormatSymbols.getInstance().decimalSeparator
        compose.onNodeWithText(integerFormat.format(999)).assertIsDisplayed()
        compose.onNodeWithText("m").assertIsDisplayed()

        compose.runOnIdle { reading = MetricReading(1_256.0, now) }
        compose.onNodeWithText(integerFormat.format(1)).assertIsDisplayed()
        compose.onNodeWithText("$separator${integerFormat.format(26)}").assertIsDisplayed()
        compose.onNodeWithText("km").assertIsDisplayed()
        compose.onNodeWithText("m").assertDoesNotExist()

        compose.runOnIdle { reading = null }
        compose.onNodeWithText("—").assertIsDisplayed()
        compose.onNodeWithText("m").assertIsDisplayed()
        compose.onNodeWithText("km").assertDoesNotExist()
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
        compose.onNodeWithText("300").assertIsDisplayed()
        compose.onNodeWithText("W").assertIsDisplayed()
        compose.onAllNodesWithText("—").assertCountEquals(1)
        compose.onNodeWithText("500").assertIsDisplayed()
        compose.onNodeWithText("m").assertIsDisplayed()
        compose.onNodeWithText("26").assertIsDisplayed()
        compose.onNodeWithText("spm").assertIsDisplayed()
        compose.onNodeWithText("2′12").assertIsDisplayed()
        compose.onAllNodesWithText("Resistance").assertCountEquals(0)

        compose.runOnIdle {
            state = state.copy(
                readings = state.readings.copy(
                    paceSPer500M = MetricReading(125.0, SystemClock.elapsedRealtime()),
                ),
            )
        }
        compose.onNodeWithText("2′05").assertIsDisplayed()
    }

    @Test fun errorsAndConnectionRecoveryRemainVisibleWithoutConnectionCard() {
        val now = SystemClock.elapsedRealtime()
        var state by mutableStateOf(
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings = sessionReadings(1, now),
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
