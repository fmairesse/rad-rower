package io.radrower

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.bluetooth.WorkoutAction
import io.radrower.core.data.Workout
import io.radrower.core.data.WorkoutSummary
import io.radrower.history.list.HistoryListScreen
import io.radrower.history.list.HistoryReadState
import io.radrower.home.HomeScreen
import io.radrower.ui.formatMetric
import io.radrower.workout.BluetoothAvailability
import io.radrower.workout.StrokesGraphState
import io.radrower.workout.WorkoutControlState
import io.radrower.workout.workoutScreenState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import java.text.DateFormat
import java.time.Instant
import java.util.Date
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import io.radrower.navigation.RadRowerScreens as AppRadRowerScreens

class HistoryListScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun sessionReadings(
        code: Int,
        receivedAt: Long,
    ) = RowerReadings(sessionState = MetricReading(SessionState.fromCode(code), receivedAt))

    private fun workout(
        id: String,
        timestamp: Long = 1_700_000_000_000,
    ) = Workout(
        localId =
            when (id) {
                "one" -> 1L
                "two" -> 2L
                "active" -> 3L
                else -> id.hashCode().toLong()
            },
        remoteId = id,
        startedAt = Instant.ofEpochMilli(timestamp),
        endedAt = Instant.ofEpochMilli(timestamp + 3_723_000),
        status = "completed",
        partial = false,
        elapsedS = 3723.0,
        distanceM = 1234.0,
        caloriesKcal = 42.0,
    )

    @Test fun historyShowsDetailsAndUnavailableValues() {
        compose.setContent {
            HistoryListScreen(
                listOf(
                    workout("one"),
                    workout("two", 1_600_000_000_000).copy(
                        elapsedS = null,
                        distanceM = null,
                        caloriesKcal = null,
                        status = "interrupted",
                        partial = true,
                    ),
                ),
                null,
                onDeleteWorkout = {},
            )
        }

        val date =
            DateFormat
                .getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date.from(Instant.ofEpochMilli(1_700_000_000_000)))
        compose.onNodeWithText(date).assertExists()
        compose.onNodeWithText("Duration: 1:02:03").assertIsDisplayed()
        compose.onNodeWithText("Distance: ${formatMetric("distanceM", 1234.0)} m").assertIsDisplayed()
        compose.onNodeWithText("Calories: 42 kcal").assertIsDisplayed()
        compose.onNodeWithText("Interrupted · partial").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Duration: —").assertIsDisplayed()
        compose.onNodeWithText("Distance: —").assertIsDisplayed()
        compose.onNodeWithText("Calories: —").assertIsDisplayed()
    }

    @Composable
    private fun RadRowerScreens(
        state: RowerUiState,
        permissionGranted: Boolean,
        bluetoothEnabled: Boolean,
        bluetoothAvailable: Boolean,
        onPermission: () -> Unit,
        onEnableBluetooth: () -> Unit,
        onRetry: () -> Unit,
        onToggle: () -> Unit,
        onStop: () -> Unit,
        summary: WorkoutSummary?,
        history: kotlinx.coroutines.flow.StateFlow<HistoryReadState>,
        storageError: String?,
        summaryError: String? = null,
        exportMessage: String? = null,
        exportEnabled: Boolean = true,
        onExportEnabledChange: (Boolean) -> Unit = {},
        onDeleteWorkout: (Long) -> Unit,
        deleteError: String? = null,
    ) {
        val now = SystemClock.elapsedRealtime()
        AppRadRowerScreens(
            state = state,
            workoutState =
                workoutScreenState(
                    state,
                    BluetoothAvailability(permissionGranted, bluetoothEnabled, bluetoothAvailable),
                    now,
                    control =
                        if (state.controlling && state.sessionState(now) == SessionState.IN_PROGRESS) {
                            WorkoutControlState(pending = WorkoutAction.PAUSE)
                        } else {
                            WorkoutControlState()
                        },
                ),
            strokesGraphState = remember { MutableStateFlow(StrokesGraphState(12f)) },
            permissionGranted = permissionGranted,
            bluetoothEnabled = bluetoothEnabled,
            bluetoothAvailable = bluetoothAvailable,
            onPermission = onPermission,
            onEnableBluetooth = onEnableBluetooth,
            onRetry = onRetry,
            onToggle = onToggle,
            onPause = onToggle,
            onResume = onToggle,
            onStop = onStop,
            summary = summary,
            history = history,
            storageError = storageError,
            summaryError = summaryError,
            exportMessage = exportMessage,
            exportEnabled = exportEnabled,
            onExportEnabledChange = onExportEnabledChange,
            onDeleteWorkout = onDeleteWorkout,
            deleteError = deleteError,
        )
    }

    @Test fun historyContainsAllWorkoutsNotOnlyTheFirstFive() {
        val workouts = (0..9).map { workout("workout-$it", 1_700_000_000_000L - it * 86_400_000L) }
        val oldest =
            DateFormat
                .getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date.from(workouts.last().startedAt))
        compose.setContent { HistoryListScreen(workouts, null, onDeleteWorkout = {}) }
        compose.onNodeWithTag("workoutHistory").performScrollToNode(hasText(oldest))
        compose.onNodeWithText(oldest).assertIsDisplayed()
    }

    @Test fun historyDisplaysWorkoutTimeInTheLocalTimeZone() {
        val previousTimeZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("GMT+02:00"))
            val instant = Instant.parse("2023-11-14T23:30:00Z")
            compose.setContent {
                HistoryListScreen(
                    listOf(workout("local").copy(startedAt = instant)),
                    null,
                    onDeleteWorkout = {},
                )
            }

            val localDate =
                DateFormat
                    .getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date.from(instant))
            val utcDate =
                DateFormat
                    .getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }.format(Date.from(instant))
            assertNotEquals(localDate, utcDate)
            compose.onNodeWithText(localDate).assertIsDisplayed()
            compose.onNodeWithText(utcDate).assertDoesNotExist()
        } finally {
            TimeZone.setDefault(previousTimeZone)
        }
    }

    @Test fun showsExportStatusWithoutExportButton() {
        compose.setContent {
            HistoryListScreen(
                listOf(
                    workout("complete"),
                    workout("exported").copy(exported = true),
                    workout("partial").copy(partial = true),
                ),
                null,
                onDeleteWorkout = {},
            )
        }
        compose.onNodeWithText("Health Connect: pending export").assertIsDisplayed()
        compose.onNodeWithText("Health Connect: exported").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Health Connect: not eligible").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("healthConnectExportSwitch").assertIsOn()
    }

    @Test fun exportSwitchReflectsAndChangesSetting() {
        var enabled by mutableStateOf(false)
        compose.setContent {
            HistoryListScreen(emptyList(), null, exportEnabled = enabled, onExportEnabledChange = { enabled = it }, onDeleteWorkout = {})
        }
        compose
            .onNodeWithTag("healthConnectExportSwitch")
            .assertIsOff()
            .performClick()
            .assertIsOn()
        compose.onNodeWithTag("healthConnectExportSwitch").performClick().assertIsOff()
    }

    @Test fun emptyAndErrorStatesAreDistinct() {
        var error by mutableStateOf<String?>(null)
        compose.setContent {
            HistoryListScreen(emptyList(), error, onDeleteWorkout = {}, deleteError = "Unable to delete workout.")
        }
        compose.onNodeWithText("No workouts saved yet.").assertIsDisplayed()
        compose.runOnIdle { error = "Unable to read workouts." }
        compose.onNodeWithText("Unable to read workouts.").assertIsDisplayed()
        compose.onNodeWithText("Unable to delete workout.").assertIsDisplayed()
        compose.onNodeWithText("No workouts saved yet.").assertDoesNotExist()
    }

    @Test fun homeShowsAggregatesAndBluetoothConnection() {
        compose.setContent {
            HomeScreen(
                state = RowerUiState(connection = ConnectionState.STREAMING),
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                summary = WorkoutSummary(2, 3_134.0, 3_846.0, Instant.ofEpochMilli(1_600_000_000_000)),
                storageError = null,
                onStartWorkout = {},
                onHistory = {},
            )
        }

        compose.onNodeWithText("3", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("km", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("1 h 04 min", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("workouts", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("History", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Bluetooth connected").performScrollTo().assertIsDisplayed()
    }

    @Test fun homeDistinguishesLoadingEmptyAndSummaryErrors() {
        var summary by mutableStateOf<WorkoutSummary?>(null)
        var error by mutableStateOf<String?>(null)
        compose.setContent {
            HomeScreen(
                state = RowerUiState(),
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                summary = summary,
                storageError = error,
                onStartWorkout = {},
                onHistory = {},
            )
        }
        compose.onNodeWithText("Loading workout history…").assertIsDisplayed()
        compose.runOnIdle { error = "Unable to read workout summary" }
        compose.onNodeWithText("Workout summary unavailable").assertIsDisplayed()
        compose.onNodeWithText("Unable to read workout summary").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            error = null
            summary = WorkoutSummary(0, 0.0, 0.0, null)
        }
        compose.onNodeWithText("No completed workouts yet").assertIsDisplayed()
        compose.onAllNodesWithText("0", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithText("km", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("workouts", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("History", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun navigationAndSystemBackReturnToHome() {
        compose.setContent {
            RadRowerScreens(
                state = RowerUiState(),
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = {},
                onStop = {},
                summary = WorkoutSummary(1, 1_234.0, 3_723.0, Instant.ofEpochMilli(1_700_000_000_000)),
                history = MutableStateFlow(HistoryReadState(workouts = listOf(workout("one")))),
                storageError = null,
                onDeleteWorkout = {},
            )
        }
        compose.onNodeWithText("History").performClick()
        compose.onNodeWithText("Workout history").assertIsDisplayed()
        compose.onNodeWithText("Back to home").assertDoesNotExist()
        compose.onNodeWithText("Back to workout").assertDoesNotExist()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("startWorkoutButton").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("RAD ROWER").assertIsDisplayed()
    }

    @Test fun systemBackPausesAndOverlayConfirmsStopBeforeReturningHome() {
        var stops = 0
        var pauses = 0
        var state by mutableStateOf(
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings = sessionReadings(2, SystemClock.elapsedRealtime()),
                workoutActive = true,
            ),
        )
        compose.setContent {
            RadRowerScreens(
                state = state,
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = {
                    pauses++
                    state = state.copy(controlling = true)
                },
                onStop = { stops++ },
                summary = WorkoutSummary(0, 0.0, 0.0, null),
                history = MutableStateFlow(HistoryReadState(workouts = emptyList())),
                storageError = null,
                onDeleteWorkout = {},
            )
        }
        compose.onNodeWithTag("startWorkoutButton").performClick()
        compose.onNodeWithTag("dashboardGrid").assertIsDisplayed()
        compose.onNodeWithText("Home").assertDoesNotExist()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
        }
        compose.onNodeWithText("Restart").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1, pauses)
            state =
                state.copy(
                    controlling = false,
                    readings = sessionReadings(3, SystemClock.elapsedRealtime()),
                )
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
        }
        compose.onNodeWithText("Restart").assertIsEnabled()
        compose.runOnIdle { assertEquals(1, pauses) }
        compose.onNodeWithText("Stop").performClick()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
        }
        compose.onNodeWithText("Restart").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, stops) }
        compose.onNodeWithText("Stop").performClick()
        compose.onNodeWithText("Confirm stop").performClick()
        compose.onNodeWithText("Stopping workout…").assertIsDisplayed()
        compose.onNodeWithTag("startWorkoutButton").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, stops)
            state = RowerUiState(message = "Workout saved, but the rower did not confirm stopping.")
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("startWorkoutButton").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Workout saved, but the rower did not confirm stopping.").assertIsDisplayed()
    }

    @Test fun systemBackFromPausedWorkoutDuringCommandStaysPaused() {
        var state by mutableStateOf(
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings = sessionReadings(3, SystemClock.elapsedRealtime()),
                workoutActive = true,
            ),
        )
        var stops = 0
        compose.setContent {
            RadRowerScreens(
                state = state,
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = {},
                onStop = { stops++ },
                summary = WorkoutSummary(0, 0.0, 0.0, null),
                history = MutableStateFlow(HistoryReadState(workouts = emptyList())),
                storageError = null,
                onDeleteWorkout = {},
            )
        }
        compose.onNodeWithTag("startWorkoutButton").performClick()
        compose.runOnIdle { state = state.copy(controlling = true) }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
        }
        compose.onNodeWithText("Stop").assertIsNotEnabled()
        compose.onNodeWithText("Restart").assertIsNotEnabled()
        compose.runOnIdle { state = state.copy(controlling = false) }
        compose.onNodeWithText("Stop").assertIsEnabled().performClick()
        compose.onNodeWithText("Confirm stop").performClick()
        compose.runOnIdle { assertEquals(1, stops) }
    }

    @Test fun systemBackFromHistoryAlsoConfirmsActiveWorkoutStop() {
        var stops = 0
        compose.setContent {
            RadRowerScreens(
                state =
                    RowerUiState(
                        connection = ConnectionState.SCANNING,
                        workoutActive = true,
                    ),
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = {},
                onStop = { stops++ },
                summary = WorkoutSummary(0, 0.0, 0.0, null),
                history = MutableStateFlow(HistoryReadState(workouts = emptyList())),
                storageError = null,
                onDeleteWorkout = {},
            )
        }
        compose.onNodeWithText("History").performClick()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
        }
        compose.onNodeWithText("Stop workout?").assertIsDisplayed()
        compose.onNodeWithText("Stop workout").performClick()
        compose.onNodeWithText("Stopping workout…").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, stops) }
    }

    @Test fun systemBackDuringStartCommandDoesNotLeaveWorkout() {
        var state by mutableStateOf(
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings = sessionReadings(1, SystemClock.elapsedRealtime()),
            ),
        )
        compose.setContent {
            RadRowerScreens(
                state = state,
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = { state = state.copy(controlling = true) },
                onStop = {},
                summary = WorkoutSummary(0, 0.0, 0.0, null),
                history = MutableStateFlow(HistoryReadState(workouts = emptyList())),
                storageError = null,
                onDeleteWorkout = {},
            )
        }
        compose.onNodeWithTag("startWorkoutButton").performClick()
        compose.onNodeWithText("Starting workout…").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
        }
        compose.onNodeWithText("Command in progress").assertIsDisplayed()
        compose.onNodeWithTag("startWorkoutButton").assertIsNotEnabled()
        compose.onNodeWithText("Session").assertDoesNotExist()
    }

    @Test fun systemBackCancelsPendingAutomaticStart() {
        var state by mutableStateOf(RowerUiState(connection = ConnectionState.STREAMING))
        var starts = 0
        compose.setContent {
            RadRowerScreens(
                state = state,
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = { starts++ },
                onStop = {},
                summary = WorkoutSummary(0, 0.0, 0.0, null),
                history = MutableStateFlow(HistoryReadState(workouts = emptyList())),
                storageError = null,
                onDeleteWorkout = {},
            )
        }
        compose.onNodeWithTag("startWorkoutButton").performClick()
        compose.onNodeWithText("Starting workout…").assertIsDisplayed()
        compose.onNodeWithText("Session").assertDoesNotExist()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Starting workout…").fetchSemanticsNodes().isEmpty()
        }
        compose.runOnIdle {
            state = state.copy(readings = sessionReadings(1, SystemClock.elapsedRealtime()))
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0, starts) }
    }

    @Test fun startActionConnectsThenStartsOnlyFromConfirmedIdleState() {
        var state by mutableStateOf(RowerUiState())
        var attempts = 0
        val starts = AtomicInteger()
        compose.setContent {
            RadRowerScreens(
                state = state,
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {
                    attempts++
                    state = state.copy(connection = ConnectionState.SCANNING)
                },
                onToggle = { starts.incrementAndGet() },
                onStop = {},
                summary = WorkoutSummary(0, 0.0, 0.0, null),
                history = MutableStateFlow(HistoryReadState(workouts = emptyList())),
                storageError = null,
                onDeleteWorkout = {},
            )
        }

        compose.onNodeWithTag("startWorkoutButton").assertIsEnabled().performClick()
        compose.onNodeWithTag("startWorkoutButton").assertIsNotEnabled()
        compose.onNodeWithText("Connecting…").assertIsDisplayed()
        compose.onAllNodesWithText("Bluetooth not connected").assertCountEquals(0)
        compose.runOnIdle {
            assertEquals(1, attempts)
            state =
                RowerUiState(
                    connection = ConnectionState.STREAMING,
                )
        }
        compose.onNodeWithText("Starting workout…").assertIsDisplayed()
        compose.onNodeWithText("Session").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, starts.get()) }
        compose.runOnIdle {
            state =
                state.copy(
                    readings = sessionReadings(1, SystemClock.elapsedRealtime()),
                )
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            starts.get() == 1
        }
        compose.onNodeWithText("Session").assertDoesNotExist()
        compose.runOnIdle {
            state =
                state.copy(
                    readings = sessionReadings(2, SystemClock.elapsedRealtime()),
                    workoutActive = true,
                )
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("dashboardGrid").fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertEquals(1, starts.get()) }
    }

    @Test fun failedStartStaysOnHomeAndShowsError() {
        var state by mutableStateOf(
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings = sessionReadings(1, SystemClock.elapsedRealtime()),
            ),
        )
        val starts = AtomicInteger()
        compose.setContent {
            RadRowerScreens(
                state = state,
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = { starts.incrementAndGet() },
                onStop = {},
                summary = WorkoutSummary(0, 0.0, 0.0, null),
                history = MutableStateFlow(HistoryReadState(workouts = emptyList())),
                storageError = null,
                onDeleteWorkout = {},
            )
        }
        compose.onNodeWithTag("startWorkoutButton").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { starts.get() == 1 }
        compose.runOnIdle { state = RowerUiState(message = "Session command failed.") }
        compose.onNodeWithText("Session").assertDoesNotExist()
        compose.onNodeWithText("Session command failed.").assertIsDisplayed()
        compose.onNodeWithTag("startWorkoutButton").assertIsEnabled()
    }

    @Test fun startActionEnablesBluetoothAndDoesNotToggleAnActiveWorkout() {
        var enableRequests = 0
        var starts = 0
        var state by mutableStateOf(RowerUiState())
        var bluetoothEnabled by mutableStateOf(false)
        compose.setContent {
            RadRowerScreens(
                state = state,
                permissionGranted = true,
                bluetoothEnabled = bluetoothEnabled,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = { enableRequests++ },
                onRetry = {},
                onToggle = { starts++ },
                onStop = {},
                summary = WorkoutSummary(0, 0.0, 0.0, null),
                history = MutableStateFlow(HistoryReadState(workouts = emptyList())),
                storageError = null,
                onDeleteWorkout = {},
            )
        }

        compose.onNodeWithTag("startWorkoutButton").performClick()
        compose.runOnIdle { assertEquals(1, enableRequests) }
        compose.runOnIdle {
            bluetoothEnabled = true
            state =
                RowerUiState(
                    connection = ConnectionState.STREAMING,
                    readings = sessionReadings(2, SystemClock.elapsedRealtime()),
                    workoutActive = true,
                )
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("dashboardGrid").fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { assertEquals(0, starts) }
    }

    @Test fun deletionRequiresConfirmationAndTargetsSelectedWorkout() {
        var workouts by mutableStateOf(listOf(workout("one"), workout("two", 1_600_000_000_000)))
        val deleted = mutableListOf<Long>()
        compose.setContent {
            HistoryListScreen(workouts, null, onDeleteWorkout = { id ->
                deleted += id
                workouts = workouts.filterNot { it.localId == id }
            })
        }
        compose.onNodeWithTag("deleteWorkout:2").performScrollTo().performClick()
        compose.onNodeWithText("Delete workout?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { org.junit.Assert.assertTrue(deleted.isEmpty()) }
        compose.onNodeWithTag("deleteWorkout:2").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(listOf(2L), deleted) }
        compose.onNodeWithTag("deleteWorkout:2").assertDoesNotExist()
        compose.onNodeWithTag("deleteWorkout:1").assertExists()
    }

    @Test fun recordingWorkoutsAreHiddenFromHistory() {
        var workouts by mutableStateOf(listOf(workout("active").copy(status = "recording")))
        compose.setContent { HistoryListScreen(workouts, null, onDeleteWorkout = {}) }
        compose.onNodeWithText("No workouts saved yet.").assertIsDisplayed()
        compose.onNodeWithTag("deleteWorkout:3").assertDoesNotExist()
        compose.runOnIdle { workouts = listOf(workout("active")) }
        compose.onNodeWithTag("deleteWorkout:3").assertIsDisplayed()
    }
}
