package io.radrower

import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.MetricUpdate
import io.radrower.core.bluetooth.RowerMetricUpdate
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RowerMetricsTest {
    @Test fun mergesPartialUpdatesAndRetainsTimestamps() {
        val initial = RowerReadings().apply(
            RowerMetricUpdate(powerW = MetricUpdate(100.0), sessionState = MetricUpdate(SessionState.IN_PROGRESS)),
            receivedAt = 1_000,
        )
        val updated = initial.apply(RowerMetricUpdate(distanceM = MetricUpdate(12.5)), receivedAt = 2_000)

        assertEquals(MetricReading(100.0, 1_000), updated.powerW)
        assertEquals(MetricReading(SessionState.IN_PROGRESS, 1_000), updated.sessionState)
        assertEquals(MetricReading(12.5, 2_000), updated.distanceM)
        assertNull(updated.cadenceSpm)
    }

    @Test fun explicitlyUnavailableValueReplacesThePreviousReading() {
        val initial = RowerReadings().apply(RowerMetricUpdate(powerW = MetricUpdate(100.0)), 1_000)
        val updated = initial.apply(RowerMetricUpdate(powerW = MetricUpdate(null)), 2_000)

        assertEquals(MetricReading(null, 2_000), updated.powerW)
    }
}
