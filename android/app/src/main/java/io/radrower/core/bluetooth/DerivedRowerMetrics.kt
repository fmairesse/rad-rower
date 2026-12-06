package io.radrower.core.bluetooth

import kotlin.math.roundToInt

private const val CADENCE_INTERVALS = 3
private const val STROKE_TIMEOUT_MS = 5_000L
private const val CREDIT_MS = 1_000L
private const val MAX_RECOVERED_STROKES = 3

/**
 * Completes `17` telemetry updates with values the rower does not report in that message.
 *
 * The rower reports one power value per stroke, so a power change in a `17` response increments
 * the stroke count. A `19` motion frame carries the rower's own counter and may raise the count.
 * The cadence follows the count: every increment records a stroke time, whatever its source.
 * The rower's own cadence is dropped so that the cadence series comes from a single source.
 */
internal class DerivedRowerMetrics {
    private val strokeTimes = ArrayDeque<Long>()
    private var strokes = 0
    private var lastPowerW: Int? = null
    private var state: SessionState? = null
    private var motionSynced = false

    // Strokes already counted from a `19` whose power change has not been seen yet.
    private var credit = 0
    private var creditAtMs = 0L

    fun complete(
        metrics: ProFormSportRlProtocol.Metrics,
        update: RowerMetricUpdate,
        nowMs: Long,
    ): RowerMetricUpdate =
        when (metrics) {
            is ProFormSportRlProtocol.Telemetry -> telemetry(metrics, update, nowMs)
            is ProFormSportRlProtocol.Motion -> motion(metrics, update, nowMs)
            else -> update
        }

    private fun telemetry(
        telemetry: ProFormSportRlProtocol.Telemetry,
        update: RowerMetricUpdate,
        nowMs: Long,
    ): RowerMetricUpdate {
        telemetry.details?.let { state = it.sessionState }
        if (state != SessionState.IN_PROGRESS) {
            strokeTimes.clear()
            lastPowerW = null
            credit = 0
        } else {
            if (lastPowerW != null && telemetry.powerW != lastPowerW && telemetry.powerW > 0) {
                if (credit > 0 && nowMs - creditAtMs <= CREDIT_MS) {
                    credit--
                } else {
                    credit = 0
                    addStrokes(1, nowMs)
                }
            }
            lastPowerW = telemetry.powerW
        }
        return update.copy(
            strokesCount = MetricUpdate(strokes.toDouble()),
            cadenceSpm = MetricUpdate(cadenceSpm(nowMs)),
        )
    }

    private fun motion(
        motion: ProFormSportRlProtocol.Motion,
        update: RowerMetricUpdate,
        nowMs: Long,
    ): RowerMetricUpdate {
        val missing = motion.strokesCount - strokes
        val rowing = state == SessionState.IN_PROGRESS
        when {
            !motionSynced -> strokes = maxOf(strokes, motion.strokesCount)
            missing in 1..MAX_RECOVERED_STROKES && rowing -> {
                credit += missing
                creditAtMs = nowMs
                addStrokes(missing, nowMs)
            }
            missing > 0 || (missing < 0 && !rowing) -> strokes = motion.strokesCount
        }
        motionSynced = true
        return update.copy(strokesCount = MetricUpdate(strokes.toDouble()), cadenceSpm = null)
    }

    private fun addStrokes(
        count: Int,
        nowMs: Long,
    ) {
        val previous = strokeTimes.lastOrNull() ?: nowMs
        for (index in 1..count) strokeTimes.addLast(previous + (nowMs - previous) * index / count)
        strokes += count
        while (strokeTimes.size > CADENCE_INTERVALS + 1) strokeTimes.removeFirst()
    }

    private fun cadenceSpm(nowMs: Long): Double {
        val last = strokeTimes.lastOrNull() ?: return 0.0
        if (strokeTimes.size < 2 || nowMs - last > STROKE_TIMEOUT_MS) return 0.0
        val intervalMs = (last - strokeTimes.first()).toDouble() / (strokeTimes.size - 1)
        return (60_000.0 / intervalMs).roundToInt().toDouble()
    }
}
