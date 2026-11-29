package io.radrower

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.TimeZone
import java.util.UUID
import kotlin.math.max
import kotlin.math.round

internal class WorkoutRecorder(
    private val dao: WorkoutDao,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val monotonicClock: () -> Long = SystemClock::elapsedRealtime,
    private val onShortWorkout: () -> Unit = {},
    private val onCompleted: suspend (Workout) -> Unit = {},
) {
    private sealed interface Event {
        data class Metrics(
            val values: Map<String, Any?>,
            val timestampEpochMs: Long,
            val monotonicMs: Long,
            val offsetS: Int,
        ) : Event

        data class Disconnect(
            val timestampEpochMs: Long,
            val offsetS: Int,
        ) : Event

        data class Gap(val timestampEpochMs: Long, val offsetS: Int) : Event
        data class Finish(val completed: Boolean, val timestampEpochMs: Long, val offsetS: Int, val done: CompletableDeferred<Unit>) : Event
    }

    private val events = Channel<Event>(Channel.UNLIMITED)
    private val mutableError = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = mutableError
    private var current: Workout? = null
    private var currentSegment: Segment? = null
    private var rowerState: Int? = null
    private var lastMonotonicMs: Long? = null
    private var gap: Event.Gap? = null
    private var segmentSequence = -1

    init {
        scope.launch {
            try {
                dao.recoverInterrupted()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                mutableError.value = "Workout storage unavailable: ${error.message ?: "database error"}"
                events.close()
                return@launch
            }
            var failure: Exception? = null
            for (event in events) {
                if (failure != null) {
                    if (event is Event.Finish) event.done.completeExceptionally(failure)
                    continue
                }
                try {
                    when (event) {
                        is Event.Metrics -> record(event)
                        is Event.Disconnect -> interrupt(event)
                        is Event.Gap -> pauseForReconnect(event)
                        is Event.Finish -> {
                            finish(event)
                            event.done.complete(Unit)
                        }
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    mutableError.value = "Workout storage failed; some data may be missing: ${error.message ?: "database error"}"
                    if (event is Event.Finish) event.done.completeExceptionally(error)
                    if (event is Event.Gap) failure = error
                    if (event is Event.Disconnect) {
                        current = null
                        currentSegment = null
                        rowerState = null
                        lastMonotonicMs = null
                    }
                }
            }
        }
    }

    fun record(values: Map<String, Any?>) {
        val now = clock()
        events.trySend(Event.Metrics(values.toMap(), now, monotonicClock(), offsetAt(now)))
    }

    fun disconnect() {
        val now = clock()
        events.trySend(Event.Disconnect(now, offsetAt(now)))
    }

    fun pauseForReconnect() {
        val now = clock()
        check(events.trySend(Event.Gap(now, offsetAt(now))).isSuccess) { "Workout recorder is unavailable." }
    }

    suspend fun finish(completed: Boolean) {
        val now = clock()
        val done = CompletableDeferred<Unit>()
        events.send(Event.Finish(completed, now, offsetAt(now), done))
        done.await()
    }

    private suspend fun pauseForReconnect(event: Event.Gap) {
        val workout = current ?: return
        if (gap != null) return
        require(event.timestampEpochMs >= workout.lastSampleAtEpochMs) { "Workout time moved backwards." }
        val segment = currentSegment
        if (segment != null) {
            dao.save(workout, null, listOf(segment.copy(endedAtEpochMs = event.timestampEpochMs)))
        }
        currentSegment = null
        lastMonotonicMs = null
        gap = event
    }

    private suspend fun record(event: Event.Metrics) {
        val state = event.values["sessionState"] as? Int
        val priorGap = gap
        if (priorGap != null) {
            if (state == null) return
            val workout = requireNotNull(current)
            val comparable = listOf("elapsedS" to workout.elapsedS, "distanceM" to workout.distanceM)
                .mapNotNull { (key, previous) ->
                    val next = (event.values[key] as? Number)?.toDouble()
                    if (previous != null && next != null && next.isFinite() && next >= 0) previous to next else null
                }
            val continuous = state in listOf(2, 3) && comparable.isNotEmpty() &&
                comparable.all { (previous, next) -> next >= previous }
            if (!continuous) {
                interrupt(Event.Disconnect(priorGap.timestampEpochMs, priorGap.offsetS))
            }
        }
        val previous = current
        if (previous == null && state !in listOf(2, 3)) {
            if (state != null) rowerState = state
            return
        }
        val workout =
            previous ?: if (state == 2 || state == 3) {
                Workout(
                    id = UUID.randomUUID().toString(),
                    startedAtEpochMs = event.timestampEpochMs,
                    startedOffsetS = event.offsetS,
                    lastSampleAtEpochMs = event.timestampEpochMs,
                    lastSampleOffsetS = event.offsetS,
                    partial =
                        state == 3 ||
                            (rowerState != 1 && ((event.values["elapsedS"] as? Number)?.toDouble() ?: 0.0) > 2),
                )
            } else {
                return
            }
        val sampleState = requireNotNull(state ?: rowerState)
        require(previous == null || event.timestampEpochMs >= previous.lastSampleAtEpochMs) {
            "Workout time moved backwards."
        }
        val activeMs =
            workout.activeMs +
                if (previous != null && rowerState == 2 && lastMonotonicMs != null) {
                    max(0, event.monotonicMs - requireNotNull(lastMonotonicMs))
                } else {
                    0
                }

        fun metric(key: String): Double? =
            (event.values[key] as? Number)
                ?.toDouble()
                ?.takeIf { it.isFinite() }

        fun counter(
            key: String,
            old: Double?,
        ): Double? {
            val value = metric(key)
            return if (value != null && value >= 0) max(old ?: 0.0, value) else old
        }

        val cadenceSpm = metric("cadenceSpm")
        val validCadence = cadenceSpm != null && cadenceSpm > 0 && sampleState == 2
        val cadenceTotalSpm = workout.cadenceTotalSpm + if (validCadence) cadenceSpm else 0.0
        val cadenceSampleCount = workout.cadenceSampleCount + if (validCadence) 1 else 0
        val distanceM = counter("distanceM", workout.distanceM)
        val elapsedS = counter("elapsedS", workout.elapsedS)
        val hasAverage =
            !workout.partial &&
                distanceM != null && distanceM > 0 &&
                elapsedS != null && elapsedS > 0
        val finished = state in listOf(1, 4)
        val resistanceLevel = (event.values["resistanceLevel"] as? Number)?.toInt()
        require(resistanceLevel != null && resistanceLevel in 1..24) {
            "Bluetooth telemetry must provide a numeric resistance level."
        }
        if (finished && elapsedS != null && elapsedS < 60) {
            check(dao.deleteWorkout(workout.id) == 1) { "Short workout could not be deleted." }
            current = null
            currentSegment = null
            rowerState = null
            lastMonotonicMs = null
            segmentSequence = -1
            onShortWorkout()
            return
        }
        val next =
            workout.copy(
                lastSampleAtEpochMs = event.timestampEpochMs,
                lastSampleOffsetS = event.offsetS,
                endedAtEpochMs = if (finished) event.timestampEpochMs else null,
                endedOffsetS = if (finished) event.offsetS else null,
                status = if (finished) "completed" else "recording",
                sampleCount = workout.sampleCount + 1,
                activeMs = activeMs,
                distanceM = distanceM,
                caloriesKcal = counter("caloriesKcal", workout.caloriesKcal),
                strokesCount = counter("strokesCount", workout.strokesCount),
                elapsedS = elapsedS,
                cadenceTotalSpm = cadenceTotalSpm,
                cadenceSampleCount = cadenceSampleCount,
                averageCadenceSpm =
                    if (cadenceSampleCount > 0) round2(cadenceTotalSpm / cadenceSampleCount) else null,
                averageSpeedKmh = if (hasAverage) round2(distanceM / elapsedS * 3.6) else null,
                averagePaceSPer500M = if (hasAverage) round2(elapsedS * 500 / distanceM) else null,
            )
        val unvalidatedMetrics = JSONObject()
        listOf("averageWatts", "paused", "caloriesPerHour", "averagePace").forEach { key ->
            if (key in event.values) {
                when (val value = event.values[key]) {
                    null -> unvalidatedMetrics.put(key, JSONObject.NULL)
                    is Number -> unvalidatedMetrics.put(key, value)
                    else -> error("Unsupported unvalidated workout metric: $key")
                }
            }
        }
        val sample = WorkoutSample(
            workoutId = workout.id,
            sequence = workout.sampleCount,
            timestampEpochMs = event.timestampEpochMs,
            offsetS = event.offsetS,
            sessionState = sampleState,
            powerW = metric("powerW"),
            distanceM = metric("distanceM"),
            resistanceLevel = resistanceLevel,
            elapsedS = metric("elapsedS"),
            caloriesKcal = metric("caloriesKcal"),
            strokesCount = metric("strokesCount"),
            cadenceSpm = cadenceSpm,
            paceSPer500M = metric("paceSPer500M"),
            speedKmh = metric("speedKmh"),
            heartBeatBpm = metric("heartRateBpm")?.toInt()?.takeIf { it > 0 },
            unvalidatedMetricsJson = unvalidatedMetrics.takeIf { it.length() > 0 }?.toString(),
            gapBefore = priorGap != null && previous != null,
        )
        val segmentType = when (sampleState) {
            SessionState.IN_PROGRESS.code -> "rowing"
            SessionState.PAUSED.code -> "pause"
            else -> currentSegment?.type
        }
        val oldSegment = currentSegment
        val segmentChanges = mutableListOf<Segment>()
        var nextSegment = oldSegment
        if (oldSegment != null && (finished || segmentType != oldSegment.type)) {
            require(event.timestampEpochMs >= oldSegment.startedAtEpochMs) { "Workout segment time moved backwards." }
            segmentChanges += oldSegment.copy(endedAtEpochMs = event.timestampEpochMs)
            nextSegment = null
        }
        if (!finished && nextSegment == null && segmentType != null) {
            nextSegment = Segment(
                workoutId = workout.id,
                sequence = segmentSequence + 1,
                type = segmentType,
                startedAtEpochMs = event.timestampEpochMs,
            )
            segmentChanges += nextSegment
        }
        dao.save(next, sample, segmentChanges)
        gap = null
        current = if (finished) null else next
        currentSegment = nextSegment
        if (nextSegment != null) segmentSequence = nextSegment.sequence
        if (finished) segmentSequence = -1
        rowerState = if (finished) null else state ?: rowerState
        lastMonotonicMs = if (finished) null else event.monotonicMs
        if (finished) {
            try {
                onCompleted(next)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                mutableError.value = "Workout saved, but export could not be scheduled. Reopen the app to retry: " +
                    (error.message ?: "scheduling error")
            }
        }
    }

    private suspend fun interrupt(event: Event.Disconnect) {
        val workout = current ?: return
        val segment = currentSegment
        val timestamp = gap?.timestampEpochMs ?: event.timestampEpochMs
        val offset = gap?.offsetS ?: event.offsetS
        require(timestamp >= workout.lastSampleAtEpochMs) { "Workout time moved backwards." }
        dao.save(
            workout.copy(
                status = "interrupted",
                endedAtEpochMs = timestamp,
                endedOffsetS = offset,
            ),
            null,
            listOfNotNull(segment?.copy(endedAtEpochMs = timestamp)),
        )
        current = null
        currentSegment = null
        rowerState = null
        lastMonotonicMs = null
        gap = null
        segmentSequence = -1
    }

    private suspend fun finish(event: Event.Finish) {
        val workout = current ?: return
        val disconnectedAt = gap
        val timestamp = disconnectedAt?.timestampEpochMs ?: event.timestampEpochMs
        val offset = disconnectedAt?.offsetS ?: event.offsetS
        if (!event.completed) {
            interrupt(Event.Disconnect(timestamp, offset))
            return
        }
        require(timestamp >= workout.lastSampleAtEpochMs) { "Workout time moved backwards." }
        if (workout.elapsedS != null && workout.elapsedS < 60) {
            check(dao.deleteWorkout(workout.id) == 1) { "Short workout could not be deleted." }
            onShortWorkout()
        } else {
            val completed = workout.copy(status = "completed", endedAtEpochMs = timestamp, endedOffsetS = offset)
            dao.save(completed, null, listOfNotNull(currentSegment?.copy(endedAtEpochMs = timestamp)))
            current = null
            currentSegment = null
            rowerState = null
            lastMonotonicMs = null
            gap = null
            segmentSequence = -1
            try {
                onCompleted(completed)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                mutableError.value = "Workout saved, but export could not be scheduled. Reopen the app to retry: " +
                    (error.message ?: "scheduling error")
            }
        }
        current = null
        currentSegment = null
        rowerState = null
        lastMonotonicMs = null
        gap = null
        segmentSequence = -1
    }

    private fun offsetAt(timestamp: Long): Int = TimeZone.getDefault().getOffset(timestamp) / 1000

    private fun round2(value: Double): Double = round(value * 100) / 100
}
