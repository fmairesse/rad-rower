package io.radrower

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import java.text.DateFormat
import java.util.Date

class WorkoutHistoryScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun workout(
        id: String,
        timestamp: Long = 1_700_000_000_000,
    ) = Workout(
        id = id,
        startedAtEpochMs = timestamp,
        startedOffsetS = 0,
        endedAtEpochMs = timestamp + 3_723_000,
        endedOffsetS = 0,
        lastSampleAtEpochMs = timestamp,
        lastSampleOffsetS = 0,
        status = "completed",
        partial = false,
        elapsedS = 3723.0,
        distanceM = 1234.0,
        caloriesKcal = 42.0,
    )

    @Test fun historyShowsDetailsAndUnavailableValues() {
        compose.setContent {
            WorkoutHistoryScreen(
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
                {},
                onDeleteWorkout = {},
            )
        }
        val date =
            DateFormat
                .getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date(1_700_000_000_000))
        compose.onNodeWithText(date).assertExists()
        compose.onNodeWithText("Duration: 1:02:03").assertIsDisplayed()
        compose.onNodeWithText("Distance: ${formatMetric("distanceM", 1234.0)} m").assertIsDisplayed()
        compose.onNodeWithText("Calories: 42 kcal").assertIsDisplayed()
        compose.onNodeWithText("Interrupted · partial").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Duration: —").assertIsDisplayed()
        compose.onNodeWithText("Distance: —").assertIsDisplayed()
        compose.onNodeWithText("Calories: —").assertIsDisplayed()
    }

    @Test fun historyContainsAllWorkoutsNotOnlyTheFirstFive() {
        val workouts = (0..9).map { workout("workout-$it", 1_700_000_000_000L - it * 86_400_000L) }
        val oldest =
            DateFormat
                .getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date(workouts.last().startedAtEpochMs))
        compose.setContent { WorkoutHistoryScreen(workouts, null, {}, onDeleteWorkout = {}) }
        compose.onNodeWithTag("workoutHistory").performScrollToNode(hasText(oldest))
        compose.onNodeWithText(oldest).assertIsDisplayed()
    }

    @Test fun showsExportStatusWithoutExportButton() {
        compose.setContent {
            WorkoutHistoryScreen(
                listOf(
                    workout("complete"),
                    workout("exported").copy(exported = true),
                    workout("partial").copy(partial = true),
                ),
                null,
                {},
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
            WorkoutHistoryScreen(emptyList(), null, {}, exportEnabled = enabled, onExportEnabledChange = { enabled = it }, onDeleteWorkout = {})
        }
        compose.onNodeWithTag("healthConnectExportSwitch").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithTag("healthConnectExportSwitch").performClick().assertIsOff()
    }

    @Test fun emptyAndErrorStatesAreDistinct() {
        var error by mutableStateOf<String?>(null)
        compose.setContent {
            WorkoutHistoryScreen(emptyList(), error, {}, onDeleteWorkout = {}, deleteError = "Unable to delete workout.")
        }
        compose.onNodeWithText("No workouts saved yet.").assertIsDisplayed()
        compose.runOnIdle { error = "Unable to read workouts." }
        compose.onNodeWithText("Unable to read workouts.").assertIsDisplayed()
        compose.onNodeWithText("Unable to delete workout.").assertIsDisplayed()
        compose.onNodeWithText("No workouts saved yet.").assertDoesNotExist()
    }

    @Test fun navigationAndSystemBackReturnToDashboard() {
        compose.setContent {
            RadrowerScreens(
                state = RowerUiState(),
                permissionGranted = true,
                bluetoothEnabled = true,
                bluetoothAvailable = true,
                onPermission = {},
                onEnableBluetooth = {},
                onRetry = {},
                onToggle = {},
                onStop = {},
                workouts = listOf(workout("one")),
                storageError = null,
                onDeleteWorkout = {},
            )
        }
        compose.onNodeWithText("View workout history").performScrollTo().performClick()
        compose.onNodeWithText("Workout history").assertIsDisplayed()
        compose.onNodeWithText("Back to dashboard").performClick()
        compose.onNodeWithTag("dashboardGrid").performScrollToNode(hasText("RADROWER"))
        compose.onNodeWithText("RADROWER").assertIsDisplayed()
        compose.onNodeWithText("View workout history").performScrollTo().performClick()
        compose.onNodeWithText("Workout history").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
            )
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("dashboardGrid").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("dashboardGrid").performScrollToNode(hasText("RADROWER"))
        compose.onNodeWithText("RADROWER").assertIsDisplayed()
    }

    @Test fun deletionRequiresConfirmationAndTargetsSelectedWorkout() {
        var workouts by mutableStateOf(listOf(workout("one"), workout("two", 1_600_000_000_000)))
        val deleted = mutableListOf<String>()
        compose.setContent {
            WorkoutHistoryScreen(workouts, null, {}, onDeleteWorkout = { id ->
                deleted += id
                workouts = workouts.filterNot { it.id == id }
            })
        }
        compose.onNodeWithTag("deleteWorkout:two").performScrollTo().performClick()
        compose.onNodeWithText("Delete workout?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { org.junit.Assert.assertTrue(deleted.isEmpty()) }
        compose.onNodeWithTag("deleteWorkout:two").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(listOf("two"), deleted) }
        compose.onNodeWithTag("deleteWorkout:two").assertDoesNotExist()
        compose.onNodeWithTag("deleteWorkout:one").assertExists()
    }

    @Test fun recordingWorkoutsAreHiddenFromHistory() {
        var workouts by mutableStateOf(listOf(workout("active").copy(status = "recording")))
        compose.setContent { WorkoutHistoryScreen(workouts, null, {}, onDeleteWorkout = {}) }
        compose.onNodeWithText("No workouts saved yet.").assertIsDisplayed()
        compose.onNodeWithTag("deleteWorkout:active").assertDoesNotExist()
        compose.runOnIdle { workouts = listOf(workout("active")) }
        compose.onNodeWithTag("deleteWorkout:active").assertIsDisplayed()
    }
}
