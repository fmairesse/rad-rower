package io.radrower.workout

import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StrokesGraphViewModelTest {
    private class Fixture(private val scope: TestScope) {
        val rower = MutableStateFlow(RowerUiState())
        val viewModel = StrokesGraphViewModel(rower, scope.backgroundScope, { scope.testScheduler.currentTime }, 12f)
        var state: StrokesGraphState? = null

        fun subscribe() = scope.backgroundScope.launch {
            viewModel.state.collect { state = it }
        }.also { scope.runCurrent() }

        fun publish(
            connection: ConnectionState = ConnectionState.STREAMING,
            session: SessionState = SessionState.IN_PROGRESS,
            power: MetricReading<Double>? = rower.value.readings.powerW,
            average: MetricReading<Double>? = rower.value.readings.averageWatts,
        ) {
            val now = scope.testScheduler.currentTime
            rower.value = RowerUiState(
                connection = connection,
                readings = RowerReadings(
                    sessionState = MetricReading(session, now),
                    powerW = power,
                    averageWatts = average,
                ),
            )
            scope.runCurrent()
        }

        fun reading(value: Double?): MetricReading<Double> = MetricReading(value, scope.testScheduler.currentTime)

        fun advance(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }

        fun graph() = requireNotNull(state)
    }

    @Test fun startsOnlyWhenObservedAndContinuesAfterObserversLeave() = runTest {
        val fixture = Fixture(this)
        fixture.publish(power = fixture.reading(100.0))
        val initialState = fixture.viewModel.state.value
        assertEquals(0, fixture.rower.subscriptionCount.value)
        assertTrue(initialState.strokes.isEmpty())
        val first = fixture.subscribe()
        assertSame(initialState, fixture.graph())
        assertEquals(1, fixture.rower.subscriptionCount.value)
        assertEquals(listOf(100f), fixture.graph().strokes.map { it.powerWatts })
        val second = fixture.subscribe()
        assertEquals(1, fixture.rower.subscriptionCount.value)
        first.cancel()
        second.cancel()
        runCurrent()
        fixture.advance(100)
        fixture.publish(power = fixture.reading(200.0))
        assertEquals(1, fixture.rower.subscriptionCount.value)
        fixture.subscribe()
        assertEquals(listOf(100f, 200f), fixture.graph().strokes.map { it.powerWatts })
    }

    @Test fun createsBarsOnlyForNewNonzeroPowerChanges() = runTest {
        val fixture = Fixture(this)
        fixture.publish(power = fixture.reading(100.0))
        fixture.subscribe()
        fixture.advance(100)
        fixture.publish(power = fixture.reading(100.0))
        fixture.advance(100)
        fixture.publish(power = fixture.reading(150.0))
        fixture.advance(100)
        fixture.publish()
        fixture.advance(100)
        fixture.publish(power = fixture.reading(0.0))
        fixture.advance(100)
        fixture.publish(power = fixture.reading(150.0))
        assertEquals(listOf(100f, 150f, 150f), fixture.graph().strokes.map { it.powerWatts })
    }

    @Test fun handlesPauseReconnectAndNewSessionWithoutReusingOldMeasurements() = runTest {
        val fixture = Fixture(this)
        fixture.publish(power = fixture.reading(600.0), average = fixture.reading(300.0))
        fixture.subscribe()
        fixture.advance(100)
        fixture.publish(session = SessionState.PAUSED, power = fixture.reading(600.0))
        fixture.advance(100)
        fixture.publish()
        assertEquals(1, fixture.graph().strokes.size)
        fixture.advance(100)
        fixture.publish(power = fixture.reading(600.0))
        assertEquals(2, fixture.graph().strokes.size)
        fixture.advance(100)
        fixture.publish(connection = ConnectionState.DISCONNECTED)
        assertNull(fixture.graph().averagePowerWatts)
        fixture.advance(100)
        fixture.publish()
        assertEquals(2, fixture.graph().strokes.size)
        fixture.advance(100)
        fixture.publish(power = fixture.reading(600.0))
        assertEquals(3, fixture.graph().strokes.size)
        assertEquals(600f, fixture.graph().peakPowerWatts)
        fixture.advance(100)
        fixture.publish(session = SessionState.FINISHED)
        fixture.advance(100)
        fixture.publish()
        assertTrue(fixture.graph().strokes.isEmpty())
        assertNull(fixture.graph().averagePowerWatts)
        assertEquals(0f, fixture.graph().peakPowerWatts)
        fixture.advance(100)
        fixture.publish(power = fixture.reading(120.0), average = fixture.reading(90.0))
        assertEquals(listOf(120f), fixture.graph().strokes.map { it.powerWatts })
        assertEquals(90f, fixture.graph().averagePowerWatts)
    }

    @Test fun averageUpdatesIndependentlyAndExpiresWithoutNewData() = runTest {
        val fixture = Fixture(this)
        fixture.publish(power = fixture.reading(100.0), average = fixture.reading(200.0))
        fixture.subscribe()
        fixture.advance(1_000)
        fixture.publish(average = fixture.reading(600.0))
        assertEquals(600f, fixture.graph().averagePowerWatts)
        assertEquals(600f, fixture.graph().peakPowerWatts)
        assertEquals(1, fixture.graph().strokes.size)
        fixture.advance(5_000)
        assertEquals(600f, fixture.graph().averagePowerWatts)
        fixture.advance(1)
        assertNull(fixture.graph().averagePowerWatts)
        assertEquals(600f, fixture.graph().peakPowerWatts)
        fixture.advance(6_000)
        assertTrue(fixture.graph().strokes.isEmpty())
        assertEquals(600f, fixture.graph().peakPowerWatts)
    }

    @Test fun ignoresInvalidAndFutureValuesWithoutFailingCollection() = runTest {
        val fixture = Fixture(this)
        fixture.subscribe()
        fixture.advance(1_000)
        fixture.publish(power = fixture.reading(Double.NaN), average = fixture.reading(-1.0))
        assertTrue(fixture.graph().strokes.isEmpty())
        assertNull(fixture.graph().averagePowerWatts)
        fixture.advance(100)
        fixture.publish(power = fixture.reading(Double.MAX_VALUE), average = fixture.reading(Double.POSITIVE_INFINITY))
        fixture.advance(100)
        fixture.publish(power = fixture.reading(Double.MIN_VALUE), average = fixture.reading(Double.MIN_VALUE))
        assertTrue(fixture.graph().strokes.isEmpty())
        assertNull(fixture.graph().averagePowerWatts)
        fixture.advance(100)
        fixture.publish(power = MetricReading(300.0, testScheduler.currentTime + 1))
        assertTrue(fixture.graph().strokes.isEmpty())
        fixture.advance(2)
        fixture.publish()
        assertTrue(fixture.graph().strokes.isEmpty())
        fixture.advance(100)
        fixture.publish(power = fixture.reading(300.0), average = fixture.reading(0.0))
        assertEquals(listOf(300f), fixture.graph().strokes.map { it.powerWatts })
        assertEquals(0f, fixture.graph().averagePowerWatts)
    }

    @Test fun stalePowerResetsTheChangeBaselineWhileTheSessionRemainsFresh() = runTest {
        val fixture = Fixture(this)
        fixture.publish(power = fixture.reading(100.0))
        fixture.subscribe()
        fixture.advance(4_000)
        fixture.publish()
        fixture.advance(1_001)
        fixture.publish(power = fixture.reading(100.0))
        assertEquals(listOf(100f, 100f), fixture.graph().strokes.map { it.powerWatts })
    }

    @Test fun rejectsOutOfOrderPowerAndAcceptsLaterReadings() = runTest {
        val fixture = Fixture(this)
        fixture.advance(1_000)
        fixture.publish(power = fixture.reading(100.0))
        fixture.subscribe()
        fixture.advance(1_000)
        fixture.publish(power = fixture.reading(200.0))
        fixture.advance(1_000)
        fixture.publish(power = MetricReading(250.0, 1_500L))
        assertEquals(listOf(100f, 200f), fixture.graph().strokes.map { it.powerWatts })
        fixture.advance(100)
        fixture.publish(power = fixture.reading(300.0))
        assertEquals(listOf(100f, 200f, 300f), fixture.graph().strokes.map { it.powerWatts })
    }

    @Test fun cancelsTheSourceCollectorWithItsOwningScope() = runTest {
        val rower = MutableStateFlow(RowerUiState())
        val job = Job()
        val owner = CoroutineScope(backgroundScope.coroutineContext + job)
        val graph = StrokesGraphViewModel(rower, owner, { testScheduler.currentTime }, 12f)
        backgroundScope.launch { graph.state.collect {} }
        runCurrent()
        assertEquals(1, rower.subscriptionCount.value)
        job.cancel()
        runCurrent()
        assertEquals(0, rower.subscriptionCount.value)
    }
}
