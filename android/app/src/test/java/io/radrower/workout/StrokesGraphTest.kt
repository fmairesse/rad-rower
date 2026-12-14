package io.radrower.workout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokesGraphTest {
    @Test fun gridLevelsAreHundredsStrictlyBelowTheAxisMaximum() {
        assertEquals(emptyList<Double>(), strokesGraphGridLevels(100.0, 100f).toList())
        assertEquals(listOf(100.0, 200.0), strokesGraphGridLevels(300.0, 100f).toList())
        assertEquals(listOf(100.0, 200.0, 300.0), strokesGraphGridLevels(301.0, 100f).toList())
        assertTrue(strokesGraphGridLevels(Float.MAX_VALUE.toDouble() * 1.1, 100f).count() <= 100)
    }

    @Test fun timeGridUsesWholeSecondsWithinTheVisibleHistory() {
        assertEquals((1..11).map(Int::toDouble), strokesGraphTimeGridSeconds(12f, 320f).toList())
        assertEquals(listOf(1.0, 2.0), strokesGraphTimeGridSeconds(2.5f, 320f).toList())
        assertEquals(emptyList<Double>(), strokesGraphTimeGridSeconds(1f, 320f).toList())
        assertTrue(strokesGraphTimeGridSeconds(Float.MAX_VALUE, 100f).count() <= 100)
    }

    @Test fun mapsTimeToTheMovingAxis() {
        val width = 1_000f
        val currentX = STROKES_GRAPH_CURRENT_POSITION * width
        assertEquals(currentX, strokesGraphX(0.0, 12f, width), 0.001f)
        assertEquals(currentX - 100f, strokesGraphX(1_200.0, 12f, width), 0.001f)
        assertEquals(0f, strokesGraphX(STROKES_GRAPH_CURRENT_POSITION * 12_000.0, 12f, width), 0.001f)
        assertTrue(strokesGraphX(12_000.0, 12f, width) < 0f)
    }

    @Test fun powerScaleUsesTheHistoricPeakAboveTheInitialMaximum() {
        var now = 1_000L
        val state = StrokesGraphState(12f) { now }
        state.addStroke(500f)
        assertEquals(500.0, strokesGraphMaxPower(500f, state.peakPowerWatts), 0.0)
        now += 1_000
        state.addStroke(550f)
        assertEquals(605.0, strokesGraphMaxPower(500f, state.peakPowerWatts), 0.0001)
        now += 1_000
        state.addStroke(590f)
        assertEquals(649.0, strokesGraphMaxPower(500f, state.peakPowerWatts), 0.0001)
        now += 13_000
        state.updateTimeAxis(12f, now)
        assertTrue(state.strokes.isEmpty())
        assertEquals(649.0, strokesGraphMaxPower(500f, state.peakPowerWatts), 0.0001)
        state.reset()
        assertEquals(500.0, strokesGraphMaxPower(500f, state.peakPowerWatts), 0.0)
    }

    @Test fun retainsOnlyTheConfiguredTimeWindowWhenAddingStrokes() {
        var now = 20_000L
        val state = StrokesGraphState(12f) { now }
        state.addStroke(100f, 8_000L)
        state.addStroke(200f, 10_000L)
        now = 20_001L
        state.addStroke(300f)
        assertEquals(listOf(200f, 300f), state.strokes.map { it.powerWatts })
        state.updateTimeAxis(2f, now)
        assertEquals(listOf(300f), state.strokes.map { it.powerWatts })
        assertEquals(300f, state.peakPowerWatts)
    }

    @Test fun rejectsInvalidInputsAndResetAllowsNewTimestamps() {
        assertThrows(IllegalArgumentException::class.java) { StrokesGraphState(0f) }
        assertThrows(IllegalArgumentException::class.java) { StrokesGraphState(Float.POSITIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { strokesGraphMaxPower(Float.NaN, 0f) }
        val state = StrokesGraphState(12f) { 1_000L }
        assertThrows(IllegalArgumentException::class.java) { state.addStroke(Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { state.addStroke(-1f) }
        assertThrows(IllegalArgumentException::class.java) { state.addStroke(1f, 1_001L) }
        state.addStroke(100f, 900L)
        assertThrows(IllegalArgumentException::class.java) { state.addStroke(100f, 899L) }
        state.reset()
        state.addStroke(100f, 899L)
        assertEquals(899L, state.strokes.single().timeMillis)
    }

    @Test fun haloAppearsAndDisappearsOver600Milliseconds() {
        assertEquals(0f, strokesGraphHaloAlpha(-1.0), 0f)
        assertEquals(0f, strokesGraphHaloAlpha(0.0), 0f)
        assertEquals(0.5f, strokesGraphHaloAlpha(150.0), 0f)
        assertEquals(1f, strokesGraphHaloAlpha(300.0), 0f)
        assertEquals(0.5f, strokesGraphHaloAlpha(450.0), 0f)
        assertEquals(0f, strokesGraphHaloAlpha(600.0), 0f)
        assertEquals(0f, strokesGraphHaloAlpha(900.0), 0f)
    }

    @Test fun newStrokeRestartsTheHaloOnTheLatestStroke() {
        var now = 1_000L
        val state = StrokesGraphState(12f) { now }
        state.addStroke(100f)
        now += 300
        assertEquals(1f, strokesGraphHaloAlpha((now - state.strokes.last().timeMillis).toDouble()), 0f)
        state.addStroke(200f)
        assertEquals(0f, strokesGraphHaloAlpha((now - state.strokes.last().timeMillis).toDouble()), 0f)
        now += 150
        assertEquals(0.5f, strokesGraphHaloAlpha((now - state.strokes.last().timeMillis).toDouble()), 0f)
    }

    @Test fun averageExpandsTheScaleAndItsRecordSurvivesItsRemoval() {
        val state = StrokesGraphState(12f) { 1_000L }
        state.updateAveragePower(600f)
        assertEquals(660.0, strokesGraphMaxPower(500f, state.peakPowerWatts), 0.0001)
        state.updateAveragePower(null)
        assertNull(state.averagePowerWatts)
        assertEquals(660.0, strokesGraphMaxPower(500f, state.peakPowerWatts), 0.0001)
        state.reset()
        assertEquals(500.0, strokesGraphMaxPower(500f, state.peakPowerWatts), 0.0)
        assertThrows(IllegalArgumentException::class.java) { state.updateAveragePower(Float.NaN) }
    }

    @Test fun averageLabelUsesTheSideWithMoreSpace() {
        assertEquals(20f, strokesGraphAverageLabelY(20f, 100f, 10f), 0f)
        assertEquals(70f, strokesGraphAverageLabelY(80f, 100f, 10f), 0f)
        assertEquals(0f, strokesGraphAverageLabelY(1f, 5f, 10f), 0f)
        assertEquals("146", formatStrokesGraphAverage(145.6f))
    }
}
