package io.radrower

import io.radrower.core.data.Segment
import io.radrower.core.data.Workout
import io.radrower.core.data.WorkoutDao
import io.radrower.core.data.WorkoutSample
import io.radrower.core.data.WorkoutSummary
import io.radrower.core.bluetooth.MetricUpdate
import io.radrower.core.bluetooth.RowerMetricUpdate
import io.radrower.core.bluetooth.SessionState
import io.radrower.workout.WorkoutRecorder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WorkoutRecorderResistanceTest {
    private class RecordingDao : WorkoutDao() {
        val savedSamples = mutableListOf<WorkoutSample>()
        val savedWorkouts = mutableListOf<Workout>()
        val savedSegments = mutableListOf<Segment>()
        var failNextSave = false
        var failRecovery = false

        override suspend fun recoverInterrupted() {
            check(!failRecovery) { "Cannot recover a recording workout without samples." }
        }
        override suspend fun save(workout: Workout, sample: WorkoutSample?, segments: List<Segment>) {
            if (failNextSave) {
                failNextSave = false
                error("Storage unavailable")
            }
            savedWorkouts += workout
            if (sample != null) savedSamples += sample
            savedSegments += segments
        }
        override suspend fun upsertWorkout(workout: Workout): Unit = error("Unexpected call")
        override suspend fun insertSample(sample: WorkoutSample): Unit = error("Unexpected call")
        override suspend fun upsertSegment(segment: Segment): Unit = error("Unexpected call")
        override fun observeWorkouts(): Flow<List<Workout>> = error("Unexpected call")
        override fun observeSummary(): Flow<WorkoutSummary> = error("Unexpected call")
        override suspend fun workouts(): List<Workout> = error("Unexpected call")
        override suspend fun workout(id: String): Workout? = error("Unexpected call")
        override suspend fun deleteWorkout(id: String): Int = error("Unexpected call")
        override suspend fun deleteHistoryWorkout(id: String): Int = error("Unexpected call")
        override suspend fun pendingExports(): List<Workout> = error("Unexpected call")
        override suspend fun markExported(id: String): Unit = error("Unexpected call")
        override suspend fun samples(id: String): List<WorkoutSample> = error("Unexpected call")
        override suspend fun segments(id: String): List<Segment> = error("Unexpected call")
        override suspend fun hasRecordingWithoutSamples(): Boolean = error("Unexpected call")
        override suspend fun closeRecoveredSegments(): Unit = error("Unexpected call")
        override suspend fun markInterrupted(): Unit = error("Unexpected call")
    }

    private fun update(state: SessionState?, resistance: Int?) = RowerMetricUpdate(
        sessionState = state?.let(::MetricUpdate),
        resistanceLevel = MetricUpdate(resistance),
    )

    @Test fun recoveryFailureIsReportedBeforeRecording() = runTest {
        val dao = RecordingDao().apply { failRecovery = true }
        val recorder = WorkoutRecorder(dao, backgroundScope, clock = { 0 })
        recorder.record(update(SessionState.IN_PROGRESS, 1), 24)
        runCurrent()

        assertEquals(emptyList<WorkoutSample>(), dao.savedSamples)
        assertEquals(
            "Workout storage unavailable: Cannot recover a recording workout without samples.",
            recorder.error.value,
        )
    }

    @Test fun chronologyUsesLastSuccessfullySavedSample() = runTest {
        val dao = RecordingDao()
        var now = 2_000L
        val recorder = WorkoutRecorder(dao, backgroundScope, clock = { now })
        recorder.record(update(SessionState.IN_PROGRESS, 1), 24)
        runCurrent()

        dao.failNextSave = true
        now = 3_000
        recorder.record(update(SessionState.IN_PROGRESS, 1), 24)
        runCurrent()
        assertEquals(1, dao.savedSamples.size)

        now = 2_500
        recorder.record(update(SessionState.IN_PROGRESS, 1), 24)
        runCurrent()
        assertEquals(2, dao.savedSamples.size)

        now = 2_400
        recorder.record(update(SessionState.IN_PROGRESS, 1), 24)
        runCurrent()
        assertEquals(2, dao.savedSamples.size)
        assertEquals(true, recorder.error.value?.contains("Workout time moved backwards"))
    }

    @Test fun recordsOnlyLevelsWithinTheMaximumOfEachUpdate() = runTest {
        val dao = RecordingDao()
        val recorder = WorkoutRecorder(dao, backgroundScope, clock = { 0 })
        recorder.record(update(SessionState.IN_PROGRESS, 32), maxResistanceLevel = 32)
        recorder.record(update(SessionState.IN_PROGRESS, 9), maxResistanceLevel = 8)
        runCurrent()

        assertEquals(listOf(32), dao.savedSamples.map { it.resistanceLevel })
        assertNotNull(recorder.error.value)
    }

    @Test fun unknownStateDoesNotFinishAnActiveWorkout() = runTest {
        val dao = RecordingDao()
        val recorder = WorkoutRecorder(dao, backgroundScope, clock = { 0 })
        for (state in listOf(SessionState.IN_PROGRESS, SessionState.UNKNOWN, SessionState.IN_PROGRESS)) {
            recorder.record(update(state, 1), maxResistanceLevel = 24)
        }
        runCurrent()

        assertEquals(listOf(2, -1, 2), dao.savedSamples.map { it.sessionState })
        assertEquals(1, dao.savedSamples.map { it.workoutId }.distinct().size)
        assertNull(recorder.error.value)
    }

    @Test fun unknownStateDoesNotSplitTheActiveSegment() = runTest {
        val dao = RecordingDao()
        var now = 0L
        val recorder = WorkoutRecorder(dao, backgroundScope, clock = { now })
        fun send(update: RowerMetricUpdate) {
            recorder.record(update, maxResistanceLevel = 24)
            now += 1_000
        }
        fun activeState(state: SessionState, elapsed: Double, distance: Double) = RowerMetricUpdate(
            sessionState = MetricUpdate(state),
            resistanceLevel = MetricUpdate(1),
            elapsedS = MetricUpdate(elapsed),
            distanceM = MetricUpdate(distance),
        )

        send(activeState(SessionState.IN_PROGRESS, 100.0, 100.0))
        send(activeState(SessionState.UNKNOWN, 101.0, 101.0))
        send(activeState(SessionState.IN_PROGRESS, 102.0, 102.0))
        send(activeState(SessionState.FINISHED, 103.0, 103.0))
        runCurrent()

        assertEquals(listOf(2, -1, 2, 4), dao.savedSamples.map { it.sessionState })
        assertEquals(1, dao.savedSamples.map { it.workoutId }.distinct().size)
        assertEquals(listOf("rowing"), dao.savedSegments.map { it.type }.distinct())
        assertEquals(listOf(0), dao.savedSegments.map { it.sequence }.distinct())
        assertEquals(0L, dao.savedSegments.first().startedAt.toEpochMilli())
        assertEquals(3_000L, dao.savedSegments.last().endedAt!!.toEpochMilli())
        assertNull(recorder.error.value)
    }

    @Test fun unknownStateWithProgressingMetricsKeepsAWorkoutAcrossReconnect() = runTest {
        val dao = RecordingDao()
        var now = 0L
        val recorder = WorkoutRecorder(dao, backgroundScope, clock = { now })
        fun send(state: SessionState, elapsed: Double, distance: Double) {
            recorder.record(
                RowerMetricUpdate(
                    sessionState = MetricUpdate(state),
                    resistanceLevel = MetricUpdate(1),
                    elapsedS = MetricUpdate(elapsed),
                    distanceM = MetricUpdate(distance),
                ),
                maxResistanceLevel = 24,
            )
            now += 1_000
        }

        send(SessionState.IN_PROGRESS, 100.0, 200.0)
        runCurrent()
        recorder.pauseForReconnect()
        runCurrent()
        send(SessionState.UNKNOWN, 101.0, 201.0)
        send(SessionState.IN_PROGRESS, 102.0, 202.0)
        send(SessionState.FINISHED, 103.0, 203.0)
        runCurrent()

        assertEquals(listOf(2, -1, 2, 4), dao.savedSamples.map { it.sessionState })
        assertEquals(1, dao.savedSamples.map { it.workoutId }.distinct().size)
        assertEquals("completed", dao.savedWorkouts.last().status)
        assertNull(recorder.error.value)
    }

    @Test fun validatesAgainstTheDeviceMaximum() = runTest {
        for ((level, maximum, valid) in listOf(
            Triple(1, 32, true),
            Triple(32, 32, true),
            Triple(33, 32, false),
            Triple(9, 8, false),
            Triple(0, 8, false),
            Triple(null, 8, false),
            Triple(1, 0, false),
        )) {
            val dao = RecordingDao()
            val recorder = WorkoutRecorder(dao, backgroundScope, clock = { 0 })
            recorder.record(update(SessionState.IN_PROGRESS, level), maximum)
            runCurrent()
            assertEquals(if (valid) listOf(level) else emptyList<Int>(), dao.savedSamples.map { it.resistanceLevel })
            if (valid) assertNull(recorder.error.value) else assertNotNull(recorder.error.value)
        }
    }
}
