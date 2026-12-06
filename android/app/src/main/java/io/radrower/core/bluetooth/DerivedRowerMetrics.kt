package io.radrower.core.bluetooth

import kotlin.math.roundToInt

private const val SPEED_WINDOW_MS = 2_000L
private const val CADENCE_INTERVALS = 3
private const val STROKE_TIMEOUT_MS = 5_000L

/**
 * Completes `17` telemetry updates with values the rower does not report in that message.
 *
 * The rower reports one power value per stroke, so a power change is counted as a stroke.
 * A `19` motion frame carries the rower's own stroke counter and recalibrates the count.
 */
internal class DerivedRowerMetrics {
    private class DistancePoint(val atMs: Long, val distanceM: Double)

    private val window = ArrayDeque<DistancePoint>()
    private val strokeTimes = ArrayDeque<Long>()
    private var strokes = 0
    private var lastPowerW: Int? = null
    private var state: SessionState? = null

    fun complete(
        metrics: ProFormSportRlProtocol.Metrics,
        update: RowerMetricUpdate,
        nowMs: Long,
    ): RowerMetricUpdate =
        when (metrics) {
            is ProFormSportRlProtocol.Telemetry -> telemetry(metrics, update, nowMs)
            is ProFormSportRlProtocol.Motion -> {
                strokes = metrics.strokesCount
                update
            }
            else -> update
        }

    private fun telemetry(
        telemetry: ProFormSportRlProtocol.Telemetry,
        update: RowerMetricUpdate,
        nowMs: Long,
    ): RowerMetricUpdate {
        telemetry.details?.let { state = it.sessionState }
        val rowing = state == SessionState.IN_PROGRESS
        if (!rowing) {
            window.clear()
            strokeTimes.clear()
            lastPowerW = null
        } else {
            if (lastPowerW != null && telemetry.powerW != lastPowerW && telemetry.powerW > 0) {
                strokes++
                strokeTimes.addLast(nowMs)
                while (strokeTimes.size > CADENCE_INTERVALS + 1) strokeTimes.removeFirst()
            }
            lastPowerW = telemetry.powerW
        }
        val instant = if (rowing) instantSpeedKmh(telemetry.distanceM.toDouble(), nowMs) else 0.0
        val elapsedS = telemetry.details?.elapsedS ?: update.elapsedS?.value?.toInt()
        val average = averageSpeedKmh(telemetry.distanceM, elapsedS)
        return update.copy(
            strokesCount = MetricUpdate(strokes.toDouble()),
            cadenceSpm = MetricUpdate(cadenceSpm(nowMs)),
            speedKmh = MetricUpdate(instant),
            paceSPer500M = MetricUpdate(paceSPer500M(instant)),
            averagePace = MetricUpdate(paceSPer500M(average)),
        )
    }

    private fun instantSpeedKmh(
        distanceM: Double,
        nowMs: Long,
    ): Double {
        window.addLast(DistancePoint(nowMs, distanceM))
        while (window.size > 2 && window[1].atMs <= nowMs - SPEED_WINDOW_MS) window.removeFirst()
        val oldest = window.first()
        val seconds = (nowMs - oldest.atMs) / 1_000.0
        return if (seconds > 0) maxOf(0.0, distanceM - oldest.distanceM) / seconds * 3.6 else 0.0
    }

    private fun averageSpeedKmh(
        distanceM: Int,
        elapsedS: Int?,
    ): Double = if (elapsedS != null && elapsedS > 0) distanceM.toDouble() / elapsedS * 3.6 else 0.0

    private fun paceSPer500M(speedKmh: Double): Double? = if (speedKmh > 0) 1_800.0 / speedKmh else null

    private fun cadenceSpm(nowMs: Long): Double {
        val last = strokeTimes.lastOrNull() ?: return 0.0
        if (strokeTimes.size < 2 || nowMs - last > STROKE_TIMEOUT_MS) return 0.0
        val intervalMs = (last - strokeTimes.first()).toDouble() / (strokeTimes.size - 1)
        return (60_000.0 / intervalMs).roundToInt().toDouble()
    }
}
