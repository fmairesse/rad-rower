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
        assertEquals(25.0, second.cadenceSpm!!.value!!, 0.0)
        val third = poll17(5_400, 95, 7)
        assertEquals(3.0, third.strokesCount!!.value!!, 0.0)
        assertEquals(25.0, third.cadenceSpm!!.value!!, 0.0)
        assertEquals(0.0, poll17(11_000, 95, 9).cadenceSpm!!.value!!, 0.0)
    }

    @Test fun ignoresZeroPowerAndNonRowingStates() {
        poll17(0, 100, 0)
        assertEquals(1.0, poll17(300, 120, 1).strokesCount!!.value!!, 0.0)
        assertEquals(1.0, poll17(600, 0, 1).strokesCount!!.value!!, 0.0)
        poll17(900, 50, 1, state = SessionState.PAUSED)
        assertEquals(1.0, poll17(1_200, 70, 1, state = SessionState.PAUSED).strokesCount!!.value!!, 0.0)
    }

    @Test fun motionFrameCanOnlyRaiseTheStrokeCountAndDropsItsCadence() {
        poll17(0, 100, 0)
        poll17(300, 120, 1)
        val behind = Motion(0, 20, null, Pace(145, 12.4))
        val stale = derived.complete(behind, rowerMetricsUpdate(behind), 400)
        assertEquals(1.0, stale.strokesCount!!.value!!, 0.0)
        assertNull(stale.cadenceSpm)
        assertEquals(12.4, stale.speedKmh!!.value!!, 0.0)
        val ahead = Motion(10, 20, null, Pace(145, 12.4))
        assertEquals(10.0, derived.complete(ahead, rowerMetricsUpdate(ahead), 500).strokesCount!!.value!!, 0.0)
        assertEquals(11.0, poll17(600, 130, 2).strokesCount!!.value!!, 0.0)
    }

    private fun poll19(
        nowMs: Long,
        strokes: Int,
    ): RowerMetricUpdate {
        val motion = Motion(strokes, 20, null, Pace(145, 12.4))
        return derived.complete(motion, rowerMetricsUpdate(motion), nowMs)
    }

    @Test fun motionAheadOfPowerChangeIsNotCountedTwice() {
        poll17(0, 100, 0)
        poll17(1_000, 110, 4)
        poll19(1_500, 1)
        assertEquals(2.0, poll19(3_000, 2).strokesCount!!.value!!, 0.0)
        val update = poll17(3_300, 120, 10)
        assertEquals(2.0, update.strokesCount!!.value!!, 0.0)
        assertEquals(30.0, update.cadenceSpm!!.value!!, 0.0)
    }

    @Test fun strokeRecoveredByMotionFeedsTheCadence() {
        poll17(0, 100, 0)
        poll17(1_000, 110, 4)
        poll19(1_500, 1)
        poll19(3_500, 2)
        val update = poll17(6_000, 120, 12)
        assertEquals(3.0, update.strokesCount!!.value!!, 0.0)
        assertEquals(24.0, update.cadenceSpm!!.value!!, 0.0)
    }

    @Test fun firstMotionFrameOnlySyncsTheCount() {
        poll17(0, 100, 0)
        poll17(1_000, 110, 4)
        assertEquals(50.0, poll19(1_200, 50).strokesCount!!.value!!, 0.0)
        assertEquals(0.0, poll17(1_500, 110, 5).cadenceSpm!!.value!!, 0.0)
    }

    @Test fun doesNotDeriveSpeedOrPace() {
        val update = poll17(0, 100, 10)
        assertNull(update.speedKmh)
        assertNull(update.paceSPer500M)
        assertNull(update.averagePace)
    }
}
