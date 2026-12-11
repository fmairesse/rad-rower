package io.radrower.workout

import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Logger

private const val FRESHNESS_MS = 5_000L

internal class StrokesGraphViewModel(
    rower: StateFlow<RowerUiState>,
    scope: CoroutineScope,
    private val now: () -> Long,
    private val timeAxisSeconds: Float,
) {
    private val graphState = StrokesGraphState(timeAxisSeconds, now)
    private val started = AtomicBoolean(false)
    private var active = false
    private var hasBeenActive = false
    private var newSessionPending = false
    private var sessionBoundary: Long? = null
    private var lastPowerTime: Long? = null
    private var lastPower: Double? = null
    private var lastAverageTime: Long? = null
    private var lastSessionTime: Long? = null
    private var lastRejectedSession: MetricReading<SessionState>? = null
    private var lastRejectedPower: MetricReading<Double>? = null
    private var lastRejectedAverage: MetricReading<Double>? = null

    val state = flow {
        if (started.compareAndSet(false, true)) {
            scope.launch {
                rower.collectLatest { snapshot ->
                    while (true) {
                        val nextUpdate = update(snapshot, now()) ?: break
                        delay(nextUpdate)
                    }
                }
            }
        }
        emit(graphState)
        awaitCancellation()
    }

    private fun update(rower: RowerUiState, time: Long): Long? {
        graphState.updateTimeAxis(timeAxisSeconds, time)
        val connected = rower.connection == ConnectionState.STREAMING
        val reportedSession = rower.readings.sessionState
        if (connected && reportedSession != null &&
            (reportedSession.receivedAt !in 0..time ||
                (lastSessionTime != null && reportedSession.receivedAt < requireNotNull(lastSessionTime)))
        ) {
            if (lastRejectedSession != reportedSession) {
                logger.warning("Ignoring invalid session timestamp.")
                lastRejectedSession = reportedSession
            }
        }
        val session = reportedSession.takeIf {
            connected && it.isFresh(time) && it != lastRejectedSession &&
                (lastSessionTime == null || requireNotNull(it).receivedAt >= requireNotNull(lastSessionTime))
        }
        if (session != null) lastSessionTime = session.receivedAt
        val sessionValue = session?.value
        if (sessionValue == SessionState.IDLE || sessionValue == SessionState.FINISHED) {
            newSessionPending = true
        }

        val isActive = sessionValue == SessionState.IN_PROGRESS
        val startingSession = isActive && newSessionPending
        if (startingSession) {
            graphState.reset()
            sessionBoundary = requireNotNull(session).receivedAt
            lastPower = null
            lastPowerTime = null
            lastAverageTime = null
            newSessionPending = false
        }

        val power = rower.readings.powerW
        if (power != null &&
            (power.receivedAt !in 0..time ||
                (lastPowerTime != null && power.receivedAt < requireNotNull(lastPowerTime)))
        ) {
            reportInvalidPower(power)
        }
        if (isActive) {
            if (!active && hasBeenActive) lastPower = null
            val afterBoundary = sessionBoundary?.let { power != null && power.receivedAt >= it } ?: true
            if (power.isFresh(time) && power != lastRejectedPower && afterBoundary &&
                (lastPowerTime == null || requireNotNull(power).receivedAt > requireNotNull(lastPowerTime))
            ) {
                val value = requireNotNull(power).value
                lastPowerTime = power.receivedAt
                if (value.isGraphPower()) {
                    if (value != 0.0 && value != lastPower) graphState.addStroke(value!!.toFloat(), power.receivedAt)
                    lastPower = value
                } else {
                    lastPower = null
                    reportInvalidPower(power)
                }
            }
            if (!power.isFresh(time)) lastPower = null
            hasBeenActive = true
        } else if (power != null && power.receivedAt in 0..time) {
            lastPowerTime = maxOf(lastPowerTime ?: power.receivedAt, power.receivedAt)
        }
        active = isActive

        val average = rower.readings.averageWatts
        if (average != null &&
            (average.receivedAt !in 0..time ||
                (lastAverageTime != null && average.receivedAt < requireNotNull(lastAverageTime)))
        ) {
            reportInvalidAverage(average)
        }
        val sessionAvailable = sessionValue == SessionState.IN_PROGRESS || sessionValue == SessionState.PAUSED
        val averageAfterBoundary = sessionBoundary?.let { average != null && average.receivedAt >= it } ?: true
        if (sessionAvailable && average.isFresh(time) && average != lastRejectedAverage && averageAfterBoundary) {
            val reading = requireNotNull(average)
            if (lastAverageTime == null || reading.receivedAt >= requireNotNull(lastAverageTime)) {
                lastAverageTime = reading.receivedAt
                if (reading.value.isGraphPower()) {
                    graphState.updateAveragePower(requireNotNull(reading.value).toFloat())
                } else {
                    graphState.updateAveragePower(null)
                    reportInvalidAverage(reading)
                }
            } else {
                graphState.updateAveragePower(null)
            }
        } else {
            graphState.updateAveragePower(null)
        }

        val deadlines = mutableListOf<Long>()
        if (session != null) deadlines += session.freshnessRemaining(time)
        if (isActive && power.isFresh(time)) deadlines += requireNotNull(power).freshnessRemaining(time)
        if (sessionAvailable && average.isFresh(time) && averageAfterBoundary) {
            deadlines += requireNotNull(average).freshnessRemaining(time)
        }
        graphState.strokes.firstOrNull()?.let { stroke ->
            val remaining = timeAxisSeconds.toDouble() * 1_000.0 - (time.toDouble() - stroke.timeMillis) + 1.0
            deadlines += remaining.toLong().coerceAtLeast(1L)
        }
        return deadlines.minOrNull()
    }

    private fun reportInvalidPower(reading: MetricReading<Double>) {
        if (reading.value != null && lastRejectedPower != reading) {
            logger.warning("Ignoring invalid stroke power reading.")
            lastRejectedPower = reading
        }
    }

    private fun reportInvalidAverage(reading: MetricReading<Double>) {
        if (reading.value != null && lastRejectedAverage != reading) {
            logger.warning("Ignoring invalid average power reading.")
            lastRejectedAverage = reading
        }
    }

    private companion object {
        val logger: Logger = Logger.getLogger(StrokesGraphViewModel::class.java.name)
    }
}

private fun MetricReading<*>?.isFresh(now: Long): Boolean =
    this != null && receivedAt in 0..now && now - receivedAt <= FRESHNESS_MS

private fun MetricReading<*>.freshnessRemaining(now: Long): Long =
    FRESHNESS_MS - (now - receivedAt) + 1

private fun Double?.isGraphPower(): Boolean =
    this != null && isFinite() && (this == 0.0 || this >= Float.MIN_VALUE.toDouble()) &&
        this <= Float.MAX_VALUE.toDouble()
