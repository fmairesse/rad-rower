package io.radrower

import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.Reading
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.history.list.formatWorkoutDuration
import io.radrower.home.canAutomaticallyStartWorkout
import io.radrower.home.formatHistorySpan
import io.radrower.home.formatTotalWorkoutTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class WorkoutHistoryTest {
    @Test fun formatsDurations() {
        assertEquals("—", formatWorkoutDuration(null))
        assertEquals("0:00", formatWorkoutDuration(0.0))
        assertEquals("5:03", formatWorkoutDuration(303.0))
        assertEquals("1:02:03", formatWorkoutDuration(3723.0))
        assertEquals("27:00:00", formatWorkoutDuration(97200.0))
    }

    @Test fun totalTimeFormatterHandlesZeroAndPartialMinutes() {
        assertEquals("0 h 00 min", formatTotalWorkoutTime(0.0))
        assertEquals("1 h 03 min", formatTotalWorkoutTime(3_783.0))
    }

    @Test fun historySpanUsesYearsMonthsAndDays() {
        val zone = ZoneId.systemDefault()
        val start = LocalDate.of(2020, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = LocalDate.of(2022, 3, 1).atStartOfDay(zone).toInstant().toEpochMilli()

        assertEquals("in the last 2 years, 2 months", formatHistorySpan(start, end))
        assertEquals("today", formatHistorySpan(end, start))
    }

    @Test fun automaticStartRequiresARecentIdleConnection() {
        val now = 10_000L
        val idle = RowerUiState(
            connection = ConnectionState.STREAMING,
            readings = mapOf("sessionState" to Reading(SessionState.IDLE.code, now)),
        )

        assertTrue(canAutomaticallyStartWorkout(idle, now))
        assertFalse(canAutomaticallyStartWorkout(idle.copy(workoutActive = true), now))
        assertFalse(canAutomaticallyStartWorkout(idle.copy(controlling = true), now))
        assertFalse(canAutomaticallyStartWorkout(idle.copy(connection = ConnectionState.DISCONNECTED), now))
        assertFalse(canAutomaticallyStartWorkout(idle.copy(
            readings = mapOf("sessionState" to Reading(SessionState.IN_PROGRESS.code, now)),
        ), now))
        assertFalse(canAutomaticallyStartWorkout(idle.copy(
            readings = mapOf("sessionState" to Reading(SessionState.PAUSED.code, now)),
        ), now))
        assertFalse(canAutomaticallyStartWorkout(idle.copy(
            readings = mapOf("sessionState" to Reading(SessionState.IDLE.code, now - 5_001)),
        ), now))
    }
}
