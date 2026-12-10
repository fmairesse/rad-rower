package io.radrower.workout

import androidx.compose.ui.geometry.Offset
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private const val WINDOW_MS = 10_000L
private const val FRESHNESS_MS = 5_000L

internal data class RegularityGraphState(val value: Offset? = null)

internal class RegularityGraphViewModel(
    rower: StateFlow<RowerUiState>,
    scope: CoroutineScope,
    private val now: () -> Long,
) {
    private data class Sample(val time: Long, val cadence: Double, val power: Double)

    private val samples = ArrayDeque<Sample>()
    private var lastCount: Double? = null
    private val mutableState = MutableStateFlow(RegularityGraphState())
    val state: StateFlow<RegularityGraphState> = mutableState.asStateFlow()

    init {
        scope.launch {
            rower.collectLatest { snapshot ->
                while (true) {
                    val nextUpdate = update(snapshot, now()) ?: break
                    delay(nextUpdate)
                }
            }
        }
    }

    private fun update(rower: RowerUiState, time: Long): Long? {
        val readings = rower.readings
        val session = readings.sessionState
        val count = readings.strokesCount
        val cadence = readings.cadenceSpm
        val power = readings.powerW
        if (
            rower.connection != ConnectionState.STREAMING ||
            !session.isFresh(time) || session?.value != SessionState.IN_PROGRESS ||
            !count.isValid(time) || !cadence.isValid(time) || !power.isValid(time)
        ) {
            clear()
            return null
        }

        val currentCount = requireNotNull(count?.value)
        val previousCount = lastCount
        when {
            previousCount == null -> lastCount = currentCount
            currentCount < previousCount -> {
                clear()
                lastCount = currentCount
            }
            currentCount > previousCount -> {
                val sampleTime = requireNotNull(count).receivedAt
                if (samples.isNotEmpty() && sampleTime < samples.last().time) {
                    samples.clear()
                }
                samples.addLast(Sample(sampleTime, requireNotNull(cadence?.value), requireNotNull(power?.value)))
                lastCount = currentCount
            }
        }
        while (samples.isNotEmpty() && time - samples.first().time > WINDOW_MS) {
            samples.removeFirst()
        }
        mutableState.value = RegularityGraphState(point())

        val freshnessDelay = listOf(session, count, cadence, power).minOf {
            requireNotNull(it).receivedAt + FRESHNESS_MS + 1 - time
        }
        val expiryDelay = samples.firstOrNull()?.let { it.time + WINDOW_MS + 1 - time }
        return minOf(freshnessDelay, expiryDelay ?: freshnessDelay).coerceAtLeast(1L)
    }

    private fun point(): Offset? {
        if (samples.size < 2) return null
        var meanCadence = 0.0
        var meanPower = 0.0
        samples.forEachIndexed { index, sample ->
            meanCadence += (sample.cadence - meanCadence) / (index + 1)
            meanPower += (sample.power - meanPower) / (index + 1)
        }
        if (!meanCadence.isFinite() || !meanPower.isFinite() || meanCadence <= 0.0 || meanPower <= 0.0) {
            return null
        }
        val latest = samples.last()
        val x = (2.0 * (latest.cadence / meanCadence - 1.0)).toFloat()
        val y = (2.0 * (latest.power / meanPower - 1.0)).toFloat()
        return if (x.isFinite() && y.isFinite()) Offset(x, y) else null
    }

    private fun clear() {
        samples.clear()
        lastCount = null
        mutableState.value = RegularityGraphState()
    }
}

private fun MetricReading<*>?.isFresh(now: Long): Boolean =
    this != null && now - receivedAt in 0..FRESHNESS_MS

private fun MetricReading<Double>?.isValid(now: Long): Boolean =
    this != null && isFresh(now) && value != null && value.isFinite() && value >= 0.0
