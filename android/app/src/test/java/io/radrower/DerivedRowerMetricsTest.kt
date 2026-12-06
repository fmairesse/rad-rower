package io.radrower

import io.radrower.core.bluetooth.DerivedRowerMetrics
import io.radrower.core.bluetooth.ProFormSportRlProtocol.Motion
import io.radrower.core.bluetooth.ProFormSportRlProtocol.Pace
import io.radrower.core.bluetooth.ProFormSportRlProtocol.Telemetry
import io.radrower.core.bluetooth.ProFormSportRlProtocol.TelemetryDetails
import io.radrower.core.bluetooth.RowerMetricUpdate
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.bluetooth.rowerMetricsUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DerivedRowerMetricsTest {
    private val derived = DerivedRowerMetrics()

    private fun poll17(
        nowMs: Long,
        powerW: Int,
        distanceM: Int,
        elapsedS: Int = 100,
        state: SessionState = SessionState.IN_PROGRESS,
    ): RowerMetricUpdate {
        val metrics = Telemetry(
            powerW = powerW,
            distanceM = distanceM,
            resistanceLevel = 5,
            details = TelemetryDetails(0, 0, state, elapsedS, 0.0, 0, 0, null),
        )
        return derived.complete(metrics, rowerMetricsUpdate(metrics), nowMs)
    }

    @Test fun countsStrokesWhenPowerChangesAndComputesCadence() {
        assertEquals(0.0, poll17(0, 100, 0).strokesCount!!.value!!, 0.0)
        assertEquals(0.0, poll17(300, 100, 1).strokesCount!!.value!!, 0.0)
        val first = poll17(600, 120, 2)
        assertEquals(1.0, first.strokesCount!!.value!!, 0.0)
        assertEquals(0.0, first.cadenceSpm!!.value!!, 0.0)
        poll17(2_600, 120, 4)
        val second = poll17(3_000, 90, 5)
        assertEquals(2.0, second.strokesCount!!.value!!, 0.0)
        assertEquals(25.0, second.cadenceSpm!!.value!!, 0.01)
        val third = poll17(5_400, 95, 7)
        assertEquals(3.0, third.strokesCount!!.value!!, 0.0)
        assertEquals(25.0, third.cadenceSpm!!.value!!, 0.01)
        assertEquals(0.0, poll17(11_000, 95, 9).cadenceSpm!!.value!!, 0.0)
    }

    @Test fun ignoresZeroPowerAndNonRowingStates() {
        poll17(0, 100, 0)
        assertEquals(1.0, poll17(300, 120, 1).strokesCount!!.value!!, 0.0)
        assertEquals(1.0, poll17(600, 0, 1).strokesCount!!.value!!, 0.0)
        poll17(900, 50, 1, state = SessionState.PAUSED)
        assertEquals(1.0, poll17(1_200, 70, 1, state = SessionState.PAUSED).strokesCount!!.value!!, 0.0)
    }

    @Test fun motionFrameRecalibratesStrokeCount() {
        poll17(0, 100, 0)
        poll17(300, 120, 1)
        val motion = Motion(10, 20, null, Pace(null, 0.0))
        derived.complete(motion, rowerMetricsUpdate(motion), 400)
        assertEquals(11.0, poll17(600, 130, 2).strokesCount!!.value!!, 0.0)
    }

    @Test fun computesInstantSpeedOverTwoSecondsAndAveragePace() {
        poll17(0, 100, 0, elapsedS = 10)
        poll17(1_000, 100, 4, elapsedS = 10)
        val update = poll17(2_000, 100, 8, elapsedS = 10)
        assertEquals(14.4, update.speedKmh!!.value!!, 0.01)
        assertEquals(125.0, update.paceSPer500M!!.value!!, 0.01)
        poll17(3_000, 100, 10, elapsedS = 10)
        // The window keeps the latest point at least two seconds old (1 s here).
        assertEquals(12.0, poll17(3_100, 100, 11, elapsedS = 10).speedKmh!!.value!!, 0.01)
        val average = poll17(4_000, 100, 200, elapsedS = 100)
        assertEquals(250.0, average.averagePace!!.value!!, 0.01)
    }

    @Test fun reportsNoPaceWhenNotMoving() {
        poll17(0, 0, 5)
        val update = poll17(1_000, 0, 5)
        assertEquals(0.0, update.speedKmh!!.value!!, 0.0)
        assertNull(update.paceSPer500M!!.value)
    }
}
