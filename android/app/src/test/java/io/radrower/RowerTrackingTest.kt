package io.radrower

import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.RowerDevice
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.WorkoutAction
import io.radrower.core.bluetooth.WorkoutCommandRequest
import io.radrower.workout.TrackingEnd
import io.radrower.workout.runRowerTracking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RowerTrackingTest {
    private class FakeRower : RowerDevice {
        override val maxResistanceLevel = 32
        override val state = MutableStateFlow(RowerUiState())
        var attempts = 0
        var initialFailure = false
        override fun connect() {
            attempts++
            state.value = RowerUiState(
                connection = if (initialFailure) ConnectionState.DISCONNECTED else ConnectionState.SCANNING,
            )
        }
        override fun bluetoothAvailable() = true
        override fun bluetoothEnabled() = true
        override fun disconnect() = Unit
        override fun control(stop: Boolean) = Unit
        override fun requestWorkoutAction(action: WorkoutAction) =
            WorkoutCommandRequest.Rejected("Not supported by this fake.")
        override suspend fun stopAndConfirm() = true
    }

    @Test fun initialFailureDoesNotRetry() = runTest {
        val rower = FakeRower().apply { initialFailure = true }
        assertEquals(TrackingEnd.INITIAL_FAILURE, runRowerTracking(rower, {}, { testScheduler.currentTime }))
        assertEquals(1, rower.attempts)
    }

    @Test fun reconnectsImmediatelyAndStopsAfterThirtySeconds() = runTest {
        val rower = FakeRower()
        var connections = 0
        val result = async { runRowerTracking(rower, { connections++ }, { testScheduler.currentTime }) }
        runCurrent()
        rower.state.value = RowerUiState(connection = ConnectionState.STREAMING)
        runCurrent()
        assertEquals(1, connections)
        rower.state.value = RowerUiState(connection = ConnectionState.DISCONNECTED)
        runCurrent()
        assertEquals(2, rower.attempts)
        rower.state.value = RowerUiState(connection = ConnectionState.DISCONNECTED)
        runCurrent()
        assertEquals(3, rower.attempts)
        advanceTimeBy(29_999)
        runCurrent()
        assertFalse(result.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(TrackingEnd.RECONNECTION_TIMEOUT, result.await())
    }

    @Test fun successfulReconnectionStartsANewDeadlineAfterTheNextLoss() = runTest {
        val rower = FakeRower()
        var connections = 0
        val result = async { runRowerTracking(rower, { connections++ }, { testScheduler.currentTime }) }
        runCurrent()
        rower.state.value = RowerUiState(connection = ConnectionState.STREAMING)
        runCurrent()
        rower.state.value = RowerUiState(connection = ConnectionState.DISCONNECTED)
        runCurrent()
        advanceTimeBy(10_000)
        rower.state.value = RowerUiState(connection = ConnectionState.STREAMING)
        runCurrent()
        assertEquals(2, connections)
        rower.state.value = RowerUiState(connection = ConnectionState.DISCONNECTED)
        runCurrent()
        advanceTimeBy(29_999)
        runCurrent()
        assertFalse(result.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(TrackingEnd.RECONNECTION_TIMEOUT, result.await())
    }
}
