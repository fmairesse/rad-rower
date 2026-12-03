package io.radrower.workout

import android.os.SystemClock
import io.radrower.core.bluetooth.RowerMetricUpdate
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.data.Segment
import io.radrower.core.data.Workout
import io.radrower.core.data.WorkoutDao
import io.radrower.core.data.WorkoutSample
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.time.Instant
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
            val metrics: RowerMetricUpdate,
            val maxResistanceLevel: Int,
            val timestamp: Instant,
            val monotonicMs: Long,
        ) : Event

        data class Disconnect(
            val timestamp: Instant,
        ) : Event

        data class Gap(val timestamp: Instant) : Event
        data class Finish(val completed: Boolean, val timestamp: Instant, val done: CompletableDeferred<Unit>) : Event
    }

    private val events = Channel<Event>(Channel.UNLIMITED)
    private val mutableError = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = mutableError
    private var current: Workout? = null
    private var currentSegment: Segment? = null
    private var rowerState: SessionState? = null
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

    fun record(metrics: RowerMetricUpdate, maxResistanceLevel: Int) {
        val now = Instant.ofEpochMilli(clock())
        events.trySend(Event.Metrics(metrics, maxResistanceLevel, now, monotonicClock()))
    }

    fun disconnect() {
        val now = Instant.ofEpochMilli(clock())
        events.trySend(Event.Disconnect(now))
    }

    fun pauseForReconnect() {
        val now = Instant.ofEpochMilli(clock())
        check(events.trySend(Event.Gap(now)).isSuccess) { "Workout recorder is unavailable." }
    }

    suspend fun finish(completed: Boolean) {
        val now = Instant.ofEpochMilli(clock())
        val done = CompletableDeferred<Unit>()
        events.send(Event.Finish(completed, now, done))
        done.await()
    }

    private suspend fun pauseForReconnect(event: Event.Gap) {
        val workout = current ?: return
        if (gap != null) return
        require(event.timestamp >= workout.lastSampleAt) { "Workout time moved backwards." }
        val segment = currentSegment
        if (segment != null) {
            dao.save(workout, null, listOf(segment.copy(endedAt = event.timestamp)))
        }
        currentSegment = null
        lastMonotonicMs = null
        gap = event
    }

    private suspend fun record(event: Event.Metrics) {
        val stateUpdate = event.metrics.sessionState
        val state = stateUpdate?.value
        val priorGap = gap
        if (priorGap != null) {
            if (stateUpdate == null) return
            if (state == null) return
            val workout = requireNotNull(current)
            val comparable = listOf(
                workout.elapsedS to event.metrics.elapsedS?.value,
                workout.distanceM to event.metrics.distanceM?.value,
            ).mapNotNull { (previous, next) ->
                if (previous != null && next != null && next.isFinite() && next >= 0) {
                    previous to next
                } else {
                    null
                }
            }
            if (state == SessionState.UNKNOWN && comparable.isEmpty()) return
            val continuous = state in listOf(SessionState.IN_PROGRESS, SessionState.PAUSED, SessionState.UNKNOWN) &&
                comparable.isNotEmpty() &&
                comparable.all { (previous, next) -> next >= previous }
            if (!continuous) {
                if (state == SessionState.UNKNOWN) return
                interrupt(Event.Disconnect(priorGap.timestamp))
            }
        }
        val previous = current
        if (previous == null && state !in listOf(SessionState.IN_PROGRESS, SessionState.PAUSED)) {
            if (state != null) rowerState = state
            return
        }
        val workout =
            previous ?: if (state == SessionState.IN_PROGRESS || state == SessionState.PAUSED) {
                Workout(
                    id = UUID.randomUUID().toString(),
                    startedAt = event.timestamp,
                    lastSampleAt = event.timestamp,
                    partial =
                        state == SessionState.PAUSED ||
                            (rowerState != SessionState.IDLE && (event.metrics.elapsedS?.value ?: 0.0) > 2),
                )
            } else {
                return
            }
        val sampleState = requireNotNull(state ?: rowerState)
        require(previous == null || event.timestamp >= previous.lastSampleAt) {
            "Workout time moved backwards."
        }
        val activeMs =
            workout.activeMs +
                if (previous != null &&
                    (rowerState == SessionState.IN_PROGRESS ||
                        (rowerState == SessionState.UNKNOWN && currentSegment?.type == "rowing")) &&
                    lastMonotonicMs != null
                ) {
                    max(0, event.monotonicMs - requireNotNull(lastMonotonicMs))
                } else {
                    0
                }

        fun metric(value: Double?): Double? = value?.takeIf { it.isFinite() }

        fun counter(
            value: Double?,
            old: Double?,
        ): Double? {
            val nextValue = metric(value)
            return if (nextValue != null && nextValue >= 0) max(old ?: 0.0, nextValue) else old
        }

        val cadenceSpm = metric(event.metrics.cadenceSpm?.value)
        val validCadence = cadenceSpm != null && cadenceSpm > 0 && sampleState == SessionState.IN_PROGRESS
        val cadenceTotalSpm = workout.cadenceTotalSpm + if (validCadence) cadenceSpm else 0.0
        val cadenceSampleCount = workout.cadenceSampleCount + if (validCadence) 1 else 0
        val distanceM = counter(event.metrics.distanceM?.value, workout.distanceM)
        val elapsedS = counter(event.metrics.elapsedS?.value, workout.elapsedS)
        val hasAverage =
            !workout.partial &&
                distanceM != null && distanceM > 0 &&
                elapsedS != null && elapsedS > 0
        val finished = state in listOf(SessionState.IDLE, SessionState.FINISHED)
        require(event.maxResistanceLevel >= 1) { "Maximum resistance level must be positive." }
        val resistanceLevel = event.metrics.resistanceLevel?.value
        require(resistanceLevel != null && resistanceLevel in 1..event.maxResistanceLevel) {
            "Bluetooth telemetry must provide a numeric resistance level within the device range."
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
                lastSampleAt = event.timestamp,
                endedAt = if (finished) event.timestamp else null,
                status = if (finished) "completed" else "recording",
                sampleCount = workout.sampleCount + 1,
                activeMs = activeMs,
                distanceM = distanceM,
                caloriesKcal = counter(event.metrics.caloriesKcal?.value, workout.caloriesKcal),
                strokesCount = counter(event.metrics.strokesCount?.value, workout.strokesCount),
                elapsedS = elapsedS,
                cadenceTotalSpm = cadenceTotalSpm,
                cadenceSampleCount = cadenceSampleCount,
                averageCadenceSpm =
                    if (cadenceSampleCount > 0) round2(cadenceTotalSpm / cadenceSampleCount) else null,
                averagePowerW = metric(event.metrics.averageWatts?.value) ?: workout.averagePowerW,
                rowerAveragePaceSPer500M =
                    metric(event.metrics.averagePace?.value) ?: workout.rowerAveragePaceSPer500M,
                caloriesPerHour = metric(event.metrics.caloriesPerHour?.value) ?: workout.caloriesPerHour,
                averageHeartRateBpm =
                    event.metrics.averageHeartRateBpm?.value?.takeIf { it > 0 } ?: workout.averageHeartRateBpm,
                averageSpeedKmh = if (hasAverage) round2(distanceM / elapsedS * 3.6) else null,
                averagePaceSPer500M = if (hasAverage) round2(elapsedS * 500 / distanceM) else null,
            )
        val sample = WorkoutSample(
            workoutId = workout.id,
            sequence = workout.sampleCount,
            timestamp = event.timestamp,
            sessionState = sampleState.code,
            powerW = metric(event.metrics.powerW?.value),
            distanceM = metric(event.metrics.distanceM?.value),
            resistanceLevel = resistanceLevel,
            elapsedS = metric(event.metrics.elapsedS?.value),
            caloriesKcal = metric(event.metrics.caloriesKcal?.value),
            strokesCount = metric(event.metrics.strokesCount?.value),
            cadenceSpm = cadenceSpm,
            paceSPer500M = metric(event.metrics.paceSPer500M?.value),
            speedKmh = metric(event.metrics.speedKmh?.value),
            heartBeatBpm = event.metrics.heartRateBpm?.value?.takeIf { it > 0 },
        )
        val segmentType = when (sampleState) {
            SessionState.IN_PROGRESS -> "rowing"
            SessionState.PAUSED -> "pause"
            else -> currentSegment?.type
        }
        val oldSegment = currentSegment
        val segmentChanges = mutableListOf<Segment>()
        var nextSegment = oldSegment
        if (oldSegment != null && (finished || segmentType != oldSegment.type)) {
            require(event.timestamp >= oldSegment.startedAt) { "Workout segment time moved backwards." }
            segmentChanges += oldSegment.copy(endedAt = event.timestamp)
            nextSegment = null
        }
        if (!finished && nextSegment == null && segmentType != null) {
            nextSegment = Segment(
                workoutId = workout.id,
                sequence = segmentSequence + 1,
                type = segmentType,
                startedAt = event.timestamp,
            )
            segmentChanges += nextSegment
        }
        dao.save(next, sample, segmentChanges)
        gap = null
        current = if (finished) null else next
        currentSegment = nextSegment
        if (nextSegment != null) segmentSequence = nextSegment.sequence
        if (finished) segmentSequence = -1
        if (finished) {
            rowerState = null
        } else if (state != null) {
            rowerState = state
        }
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
        val timestamp = gap?.timestamp ?: event.timestamp
        require(timestamp >= workout.lastSampleAt) { "Workout time moved backwards." }
        dao.save(
            workout.copy(
                status = "interrupted",
                endedAt = timestamp,
            ),
            null,
            listOfNotNull(segment?.copy(endedAt = timestamp)),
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
        val timestamp = disconnectedAt?.timestamp ?: event.timestamp
        if (!event.completed) {
            interrupt(Event.Disconnect(timestamp))
            return
        }
        require(timestamp >= workout.lastSampleAt) { "Workout time moved backwards." }
        if (workout.elapsedS != null && workout.elapsedS < 60) {
            check(dao.deleteWorkout(workout.id) == 1) { "Short workout could not be deleted." }
            onShortWorkout()
        } else {
            val completed = workout.copy(status = "completed", endedAt = timestamp)
            dao.save(completed, null, listOfNotNull(currentSegment?.copy(endedAt = timestamp)))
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

    private fun round2(value: Double): Double = round(value * 100) / 100
}
