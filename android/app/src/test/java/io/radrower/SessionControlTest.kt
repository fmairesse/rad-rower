package io.radrower

import io.radrower.core.bluetooth.CommandStep
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.MetricUpdate
import io.radrower.core.bluetooth.ProFormSportRlProtocol
import io.radrower.core.bluetooth.RowerMetricUpdate
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.bluetooth.WorkoutAction
import io.radrower.core.bluetooth.commandSteps
import io.radrower.core.bluetooth.normalizeRowerMetrics
import io.radrower.core.bluetooth.runCommandSteps
import io.radrower.core.bluetooth.workoutActionStillValid
import io.radrower.ui.formatMetric
import io.radrower.workout.DistanceDisplay
import io.radrower.workout.formatDistance
import io.radrower.workout.isMetricStale
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class SessionControlTest {
    @Test fun stateMustBeRecentAndAvailable() {
        val state = RowerUiState(
            readings = RowerReadings(sessionState = MetricReading(SessionState.IN_PROGRESS, 1_000)),
        )
        assertEquals(SessionState.IN_PROGRESS, state.sessionState(6_000))
        assertNull(state.sessionState(6_001))
        assertNull(RowerUiState().sessionState(1_000))
        assertNull(RowerUiState(
            readings = RowerReadings(sessionState = MetricReading(null, 1_000)),
        ).sessionState(1_000))
        assertEquals(SessionState.UNKNOWN, SessionState.fromCode(10))
        assertEquals(SessionState.UNKNOWN, RowerUiState(
            readings = RowerReadings(sessionState = MetricReading(SessionState.UNKNOWN, 1_000)),
        ).sessionState(1_000))
    }

    @Test fun explicitWorkoutActionRequiresTheSameFreshStreamingStateAtExecution() {
        val action = WorkoutAction.PAUSE
        val fresh = RowerUiState(
            connection = ConnectionState.STREAMING,
            readings = RowerReadings(sessionState = MetricReading(SessionState.IN_PROGRESS, 1_000)),
        )
        assertEquals(true, workoutActionStillValid(action, fresh, 6_000))
        assertEquals(false, workoutActionStillValid(action, fresh, 6_001))
        assertEquals(
            false,
            workoutActionStillValid(
                action,
                fresh.copy(readings = RowerReadings(sessionState = MetricReading(SessionState.PAUSED, 1_001))),
                1_001,
            ),
        )
        assertEquals(false, workoutActionStillValid(action, fresh.copy(connection = ConnectionState.DISCONNECTED), 1_000))
    }

    @Test fun bluetoothNormalizationAlwaysProvidesResistanceAndPreservesTypedState() {
        val normalized = normalizeRowerMetrics(
            update = RowerMetricUpdate(
                sessionState = MetricUpdate(SessionState.IDLE),
                resistanceLevel = MetricUpdate(null),
            ),
            previousResistanceLevel = 12,
            maxResistanceLevel = 24,
        )
        assertEquals(12, normalized.resistanceLevel)
        assertEquals(MetricUpdate(12), normalized.update.resistanceLevel)
        assertEquals(SessionState.IDLE, normalized.update.sessionState?.value)

        val initial = normalizeRowerMetrics(RowerMetricUpdate(), previousResistanceLevel = 1, maxResistanceLevel = 24)
        assertEquals(1, initial.update.resistanceLevel?.value)
    }

    @Test fun bluetoothNormalizationUsesTheDeviceMaximum() {
        val valid = normalizeRowerMetrics(
            RowerMetricUpdate(resistanceLevel = MetricUpdate(32)),
            previousResistanceLevel = 1, maxResistanceLevel = 32,
        )
        assertEquals(32, valid.resistanceLevel)
        val invalid = normalizeRowerMetrics(
            RowerMetricUpdate(resistanceLevel = MetricUpdate(9)),
            previousResistanceLevel = 5, maxResistanceLevel = 8,
        )
        assertEquals(5, invalid.resistanceLevel)
    }

    @Test fun commandsOnlyExistForValidStates() {
        for (state in listOf(null, SessionState.FINISHED, SessionState.UNKNOWN)) {
            assertNull(commandSteps(state, stop = false))
            assertNull(commandSteps(state, stop = true))
        }
        assertNull(commandSteps(SessionState.IDLE, stop = true))
        assertEquals(ProFormSportRlProtocol.start, requireNotNull(commandSteps(SessionState.IDLE, false)).single().messages)
        assertEquals(ProFormSportRlProtocol.start, requireNotNull(commandSteps(SessionState.PAUSED, false)).single().messages)
        assertEquals(ProFormSportRlProtocol.pause, requireNotNull(commandSteps(SessionState.IN_PROGRESS, false)).single().messages)
    }

    @Test fun stopSequencesPauseEndAndIdle() =
        runBlocking {
            for ((state, expected) in listOf(
                SessionState.IN_PROGRESS to listOf(SessionState.PAUSED, SessionState.FINISHED, SessionState.IDLE),
                SessionState.PAUSED to listOf(SessionState.FINISHED, SessionState.IDLE),
            )) {
                val sent = mutableListOf<CommandStep>()
                runCommandSteps(requireNotNull(commandSteps(state, true))) { sent += it }
                assertEquals(expected, sent.map { it.expectedState })
                assertEquals(false, sent.first { it.expectedState == SessionState.FINISHED }.required)
                assertEquals(ProFormSportRlProtocol.idle, sent.last().messages)
            }
        }

    @Test fun failedPausePreventsEndAndIdle() =
        runBlocking {
            val sent = mutableListOf<SessionState>()
            try {
                runCommandSteps(requireNotNull(commandSteps(SessionState.IN_PROGRESS, true))) {
                    sent += it.expectedState
                    error("No confirmation")
                }
                fail("Expected the command failure")
            } catch (error: IllegalStateException) {
                assertEquals("No confirmation", error.message)
            }
            assertEquals(listOf(SessionState.PAUSED), sent)
        }

    @Test fun formatsTimeAndUnavailableValues() {
        assertEquals("5:03", formatMetric("paceSPer500M", 303))
        assertEquals("—", formatMetric("powerW", null))
        assertEquals("1", formatMetric("resistanceLevel", 1))
        assertEquals("25", formatMetric("cadenceSpm", 24.6))
    }

    @Test fun distanceFormattingSwitchesUnitsAndRoundsKilometers() {
        assertEquals(DistanceDisplay("—", null, "m"), formatDistance(null, Locale.US))
        assertEquals(DistanceDisplay("999", null, "m"), formatDistance(999.0, Locale.US))
        assertEquals(DistanceDisplay("1", ".00", "km"), formatDistance(1_000.0, Locale.US))
        assertEquals(DistanceDisplay("1", ".26", "km"), formatDistance(1_255.0, Locale.US))
        assertEquals(DistanceDisplay("2", ".00", "km"), formatDistance(1_999.0, Locale.US))
        assertEquals(DistanceDisplay("1", ",25", "km"), formatDistance(1_250.0, Locale.FRANCE))
    }

    @Test fun metricStaleStateRespectsTheFreshnessBoundaryAndConnection() {
        val reading = MetricReading(142.0, 1_000)
        assertEquals(false, isMetricStale(reading, ConnectionState.STREAMING, 6_000))
        assertEquals(true, isMetricStale(reading, ConnectionState.STREAMING, 6_001))
        assertEquals(true, isMetricStale(reading, ConnectionState.DISCONNECTED, 1_000))
    }

    @Test fun metricStaleStateDistinguishesMissingAndUnavailableReadings() {
        assertEquals(false, isMetricStale(null, ConnectionState.DISCONNECTED, 10_000))
        val unavailable = MetricReading<Int>(null, 1_000)
        assertEquals(false, isMetricStale(unavailable, ConnectionState.STREAMING, 6_000))
        assertEquals(true, isMetricStale(unavailable, ConnectionState.STREAMING, 6_001))
        assertEquals(true, isMetricStale(unavailable, ConnectionState.DISCONNECTED, 1_000))
    }
}
