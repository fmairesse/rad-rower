package io.radrower.workout

import androidx.compose.ui.geometry.Offset
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RegularityGraphViewModelTest {
    private class Fixture(private val scope: TestScope) {
        val rower = MutableStateFlow(RowerUiState())
        val graph = RegularityGraphViewModel(rower, scope.backgroundScope) { scope.testScheduler.currentTime }

        fun publish(
            count: Double,
            cadence: Double? = 20.0,
            power: Double? = 100.0,
            session: SessionState = SessionState.IN_PROGRESS,
            connection: ConnectionState = ConnectionState.STREAMING,
        ) {
            val now = scope.testScheduler.currentTime
            rower.value = RowerUiState(
                connection = connection,
                readings = RowerReadings(
                    sessionState = MetricReading(session, now),
                    strokesCount = MetricReading(count, now),
                    cadenceSpm = MetricReading(cadence, now),
                    powerW = MetricReading(power, now),
                ),
            )
            scope.runCurrent()
        }

        fun advance(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }

        fun assertPoint(x: Float, y: Float) {
            val actual = requireNotNull(graph.state.value.value)
            assertEquals(x, actual.x, 0.0001f)
            assertEquals(y, actual.y, 0.0001f)
        }
    }

    @Test fun computesDeviationAfterTwoObservedStrokesWithoutClamping() = runTest {
        val fixture = Fixture(this)
        fixture.publish(10.0)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(11.0, cadence = 10.0, power = 100.0)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(12.0, cadence = 50.0, power = 300.0)
        fixture.assertPoint(4f / 3f, 1f)

        fixture.publish(12.0, cadence = 5.0, power = 5.0)
        fixture.assertPoint(4f / 3f, 1f)
    }

    @Test fun emitsOnlyWhenGraphCoordinatesChange() = runTest {
        val fixture = Fixture(this)
        val values = mutableListOf<Offset?>()
        backgroundScope.launch { fixture.graph.state.collect { values += it.value } }
        runCurrent()

        fixture.publish(0.0)
        fixture.publish(1.0)
        fixture.publish(2.0)
        fixture.publish(3.0)
        assertEquals(listOf(null, Offset.Zero), values)

        fixture.publish(4.0, cadence = 40.0)
        fixture.assertPoint(1.2f, 0f)
        assertEquals(3, values.size)
        assertEquals(fixture.graph.state.value.value, values.last())

        fixture.publish(4.0, cadence = 10.0, power = 50.0)
        assertEquals(3, values.size)
        fixture.publish(4.0, session = SessionState.PAUSED)
        fixture.publish(4.0, session = SessionState.PAUSED)
        assertEquals(4, values.size)
        assertNull(values.last())
    }

    @Test fun expiresOldSamplesWithoutNewStrokes() = runTest {
        val fixture = Fixture(this)
        fixture.publish(0.0)
        fixture.advance(1_000)
        fixture.publish(1.0, cadence = 20.0, power = 100.0)
        fixture.advance(2_000)
        fixture.publish(2.0, cadence = 30.0, power = 200.0)
        fixture.advance(2_000)
        fixture.publish(3.0, cadence = 40.0, power = 300.0)
        fixture.advance(4_000)
        fixture.publish(3.0, cadence = 40.0, power = 300.0)
        fixture.advance(2_000)
        fixture.assertPoint(2f / 3f, 1f)
        fixture.advance(1)
        fixture.assertPoint(2f / 7f, 0.4f)
        fixture.advance(2_000)
        assertNull(fixture.graph.state.value.value)
    }

    @Test fun pauseDisconnectAndStaleReadingsClearTheWindow() = runTest {
        val fixture = Fixture(this)
        fixture.publish(0.0)
        fixture.publish(1.0)
        fixture.publish(2.0)
        assertEquals(Offset.Zero, fixture.graph.state.value.value)
        fixture.publish(2.0, session = SessionState.PAUSED)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(2.0)
        fixture.publish(3.0)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(4.0)
        assertEquals(Offset.Zero, fixture.graph.state.value.value)
        fixture.publish(4.0, connection = ConnectionState.DISCONNECTED)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(4.0)
        fixture.publish(5.0)
        fixture.publish(6.0)
        fixture.advance(5_000)
        assertEquals(Offset.Zero, fixture.graph.state.value.value)
        fixture.advance(1)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(6.0)
        fixture.publish(7.0)
        assertNull(fixture.graph.state.value.value)
    }

    @Test fun unavailableInvalidAndZeroMeanValuesDoNotProduceAPoint() = runTest {
        val fixture = Fixture(this)
        fixture.publish(0.0, cadence = 0.0)
        fixture.publish(1.0, cadence = 0.0)
        fixture.publish(2.0, cadence = 0.0)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(3.0, cadence = 30.0)
        fixture.assertPoint(4f, 0f)
        fixture.publish(3.0, cadence = null)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(3.0)
        fixture.publish(4.0)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(5.0)
        assertEquals(Offset.Zero, fixture.graph.state.value.value)
        fixture.publish(6.0, power = Double.NaN)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(6.0, power = Double.POSITIVE_INFINITY)
        assertNull(fixture.graph.state.value.value)
    }

    @Test fun counterJumpsAddOnlyOneSampleAndCounterResetsStartANewWindow() = runTest {
        val fixture = Fixture(this)
        fixture.publish(0.0)
        fixture.publish(1.0, cadence = 10.0, power = 100.0)
        fixture.publish(5.0, cadence = 30.0, power = 300.0)
        fixture.assertPoint(1f, 1f)
        fixture.publish(1.0)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(2.0)
        assertNull(fixture.graph.state.value.value)
        fixture.publish(3.0)
        assertEquals(Offset.Zero, fixture.graph.state.value.value)
    }

    @Test fun finiteExtremeReadingsDoNotOverflowOrUnderflowTheirMeans() = runTest {
        val fixture = Fixture(this)
        fixture.publish(0.0, cadence = Double.MIN_VALUE, power = Double.MAX_VALUE)
        fixture.publish(1.0, cadence = Double.MIN_VALUE, power = Double.MAX_VALUE)
        fixture.publish(2.0, cadence = Double.MIN_VALUE, power = Double.MAX_VALUE)
        assertEquals(Offset.Zero, fixture.graph.state.value.value)
    }
}
