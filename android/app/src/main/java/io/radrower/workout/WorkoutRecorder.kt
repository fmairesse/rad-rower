package io.radrower.workout

import io.radrower.core.bluetooth.RowerMetricUpdate
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.bluetooth.WorkoutContinuity
import io.radrower.core.bluetooth.workoutContinuity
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

internal class WorkoutRecorder(
    private val dao: WorkoutDao,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onShortWorkout: () -> Unit = {},
    private val onCompleted: suspend (Workout) -> Unit = {},
) {
    private sealed interface Event {
        data class Metrics(
            val metrics: RowerMetricUpdate,
            val maxResistanceLevel: Int,
            val timestamp: Instant,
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
    private var lastSavedSampleAt: Instant? = null
    private var gap: Event.Gap? = null
    private var segmentSequence = -1
    private var cadenceTotalSpm = 0.0
    private var cadenceSampleCount = 0

    // Last row written to the samples table for the current workout, and the last power and distance
    // it carried. A new row is stored only when the telemetry moves away from them.
    private var lastStoredSample: WorkoutSample? = null
    private var lastStoredPowerW: Double? = null
    private var lastStoredDistanceM: Double? = null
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
                        lastSavedSampleAt = null
                        currentSegment = null
                        rowerState = null
                    }
                }
            }
        }
    }

    fun record(metrics: RowerMetricUpdate, maxResistanceLevel: Int) {
        val now = Instant.ofEpochMilli(clock())
        events.trySend(Event.Metrics(metrics, maxResistanceLevel, now))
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
        require(event.timestamp >= checkNotNull(lastSavedSampleAt)) { "Workout time moved backwards." }
        val segment = currentSegment
        if (segment != null) {
            dao.save(workout, null, listOf(segment.copy(endedAt = event.timestamp)))
        }
        currentSegment = null
        gap = event
    }

    private suspend fun record(event: Event.Metrics) {
        val stateUpdate = event.metrics.sessionState
        val state = stateUpdate?.value
        val priorGap = gap
        if (priorGap != null) {
            val workout = requireNotNull(current)
            when (workoutContinuity(workout.elapsedS, workout.distanceM, event.metrics)) {
                WorkoutContinuity.WAIT -> return
                WorkoutContinuity.NEW -> interrupt(Event.Disconnect(priorGap.timestamp))
                WorkoutContinuity.CONTINUOUS -> Unit
            }
        }
        val previous = current
        if (previous == null) {
            lastStoredSample = null
            lastStoredPowerW = null
            lastStoredDistanceM = null
        }
        if (previous == null && state !in listOf(SessionState.IN_PROGRESS, SessionState.PAUSED)) {
            if (state != null) rowerState = state
            return
        }
        val workout =
            previous ?: if (state == SessionState.IN_PROGRESS || state == SessionState.PAUSED) {
                Workout(
                    localId = dao.nextLocalId(),
                    remoteId = UUID.randomUUID().toString(),
                    startedAt = event.timestamp,
                    partial =
                        state == SessionState.PAUSED ||
                            (rowerState != SessionState.IDLE && (event.metrics.elapsedS?.value ?: 0.0) > 2),
                )
            } else {
                return
            }
        val sampleState = requireNotNull(state ?: rowerState)
        require(previous == null || event.timestamp >= checkNotNull(lastSavedSampleAt)) {
            "Workout time moved backwards."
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
        val nextCadenceTotalSpm = (if (previous == null) 0.0 else cadenceTotalSpm) +
            if (validCadence) cadenceSpm else 0.0
        val nextCadenceSampleCount = (if (previous == null) 0 else cadenceSampleCount) +
            if (validCadence) 1 else 0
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
            check(dao.deleteWorkout(workout.localId) == 1) { "Short workout could not be deleted." }
            current = null
            lastSavedSampleAt = null
            currentSegment = null
            rowerState = null
            segmentSequence = -1
            onShortWorkout()
            return
        }
        val sample = WorkoutSample(
            workoutId = workout.localId,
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
        val lastStored = lastStoredSample
        val newRow = needsNewRow(sample, lastStored)
        // A sample that adds no row only completes the empty fields of the last stored one.
        val rowToWrite =
            if (newRow) sample else lastStored?.fillMissingFrom(sample)?.takeIf { it != lastStored }
        val next =
            workout.copy(
                endedAt = if (finished) event.timestamp else null,
                status = if (finished) "completed" else "recording",
                sampleCount = if (newRow) workout.sampleCount + 1 else workout.sampleCount,
                distanceM = distanceM,
                caloriesKcal = counter(event.metrics.caloriesKcal?.value, workout.caloriesKcal),
                strokesCount = counter(event.metrics.strokesCount?.value, workout.strokesCount),
                elapsedS = elapsedS,
                averageCadenceSpm =
                    if (nextCadenceSampleCount > 0) round2(nextCadenceTotalSpm / nextCadenceSampleCount) else null,
                averagePowerW = metric(event.metrics.averageWatts?.value) ?: workout.averagePowerW,
                averagePaceSPer500M =
                    metric(event.metrics.averagePace?.value) ?: workout.averagePaceSPer500M,
                caloriesPerHour = metric(event.metrics.caloriesPerHour?.value) ?: workout.caloriesPerHour,
                averageHeartRateBpm =
                    event.metrics.averageHeartRateBpm?.value?.takeIf { it > 0 } ?: workout.averageHeartRateBpm,
                averageSpeedKmh = if (hasAverage) round2(distanceM / elapsedS * 3.6) else null,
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
                workoutId = workout.localId,
                sequence = segmentSequence + 1,
                type = segmentType,
                startedAt = event.timestamp,
            )
            segmentChanges += nextSegment
        }
        dao.save(next, rowToWrite, segmentChanges)
        if (rowToWrite != null) {
            lastStoredSample = rowToWrite
            rowToWrite.powerW?.let { lastStoredPowerW = it }
            rowToWrite.distanceM?.let { lastStoredDistanceM = it }
        }
        cadenceTotalSpm = nextCadenceTotalSpm
        cadenceSampleCount = nextCadenceSampleCount
        lastSavedSampleAt = if (finished) null else event.timestamp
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
        require(timestamp >= checkNotNull(lastSavedSampleAt)) { "Workout time moved backwards." }
        dao.save(
            workout.copy(
                status = "interrupted",
                endedAt = timestamp,
            ),
            null,
            listOfNotNull(segment?.copy(endedAt = timestamp)),
        )
        current = null
        lastSavedSampleAt = null
        currentSegment = null
        rowerState = null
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
        require(timestamp >= checkNotNull(lastSavedSampleAt)) { "Workout time moved backwards." }
        if (workout.elapsedS != null && workout.elapsedS < 60) {
            check(dao.deleteWorkout(workout.localId) == 1) { "Short workout could not be deleted." }
            onShortWorkout()
        } else {
            val completed = workout.copy(status = "completed", endedAt = timestamp)
            dao.save(completed, null, listOfNotNull(currentSegment?.copy(endedAt = timestamp)))
            current = null
            lastSavedSampleAt = null
            currentSegment = null
            rowerState = null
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
        lastSavedSampleAt = null
        currentSegment = null
        rowerState = null
        gap = null
        segmentSequence = -1
    }

    private fun needsNewRow(sample: WorkoutSample, last: WorkoutSample?): Boolean {
        if (last == null ||
            sample.sessionState != last.sessionState ||
            sample.resistanceLevel != last.resistanceLevel
        ) {
            return true
        }
        val power = sample.powerW
            ?: return sample.strokesCount != null && sample.strokesCount != last.strokesCount
        val distance = sample.distanceM
        val lastDistance = lastStoredDistanceM
        return power != lastStoredPowerW ||
            (distance != null && (lastDistance == null || abs(distance - lastDistance) >= MIN_DISTANCE_STEP_M))
    }

    private fun WorkoutSample.fillMissingFrom(other: WorkoutSample) = copy(
        powerW = powerW ?: other.powerW,
        distanceM = distanceM ?: other.distanceM,
        elapsedS = elapsedS ?: other.elapsedS,
        caloriesKcal = caloriesKcal ?: other.caloriesKcal,
        strokesCount = strokesCount ?: other.strokesCount,
        cadenceSpm = cadenceSpm ?: other.cadenceSpm,
        paceSPer500M = paceSPer500M ?: other.paceSPer500M,
        speedKmh = speedKmh ?: other.speedKmh,
        heartBeatBpm = heartBeatBpm ?: other.heartBeatBpm,
    )

    private fun round2(value: Double): Double = round(value * 100) / 100

    private companion object {
        const val MIN_DISTANCE_STEP_M = 5.0
    }
}
