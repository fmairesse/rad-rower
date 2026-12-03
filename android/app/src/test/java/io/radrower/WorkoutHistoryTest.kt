package io.radrower

import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.Reading
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.history.list.formatWorkoutDuration
import io.radrower.home.canAutomaticallyStartWorkout
import io.radrower.home.formatTotalWorkoutTime
import io.radrower.navigation.canOpenWorkout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

    @Test fun workoutScreenRequiresARecentConfirmedSession() {
        val now = 10_000L
        val state = RowerUiState(connection = ConnectionState.STREAMING)
        fun withSession(session: SessionState, receivedAt: Long = now) =
            state.copy(readings = mapOf("sessionState" to Reading(session.code, receivedAt)))

        assertFalse(canOpenWorkout(state, now, starting = false))
        assertFalse(canOpenWorkout(withSession(SessionState.IDLE), now, starting = false))
        assertFalse(canOpenWorkout(withSession(SessionState.FINISHED), now, starting = false))
        assertFalse(canOpenWorkout(withSession(SessionState.IN_PROGRESS, now - 5_001), now, starting = false))
        assertFalse(canOpenWorkout(withSession(SessionState.IN_PROGRESS).copy(connection = ConnectionState.DISCONNECTED), now, starting = false))
        assertTrue(canOpenWorkout(withSession(SessionState.IN_PROGRESS), now, starting = true))
        assertTrue(canOpenWorkout(withSession(SessionState.PAUSED), now, starting = false))
        assertFalse(canOpenWorkout(withSession(SessionState.PAUSED), now, starting = true))
    }
}
