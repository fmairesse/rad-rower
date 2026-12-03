package io.radrower

import io.radrower.core.data.Segment
import io.radrower.core.data.Workout
import io.radrower.core.data.WorkoutDao
import io.radrower.core.data.WorkoutSample
import io.radrower.core.data.WorkoutSummary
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

        override suspend fun recoverInterrupted() = Unit
        override suspend fun save(workout: Workout, sample: WorkoutSample?, segments: List<Segment>) {
            if (sample != null) savedSamples += sample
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
        override suspend fun closeRecoveredSegments(): Unit = error("Unexpected call")
        override suspend fun markInterrupted(): Unit = error("Unexpected call")
    }

    @Test fun recordsOnlyLevelsWithinTheMaximumOfEachUpdate() = runTest {
        val dao = RecordingDao()
        val recorder = WorkoutRecorder(dao, backgroundScope, clock = { 0 }, monotonicClock = { 0 })
        recorder.record(mapOf("sessionState" to 2, "resistanceLevel" to 32), maxResistanceLevel = 32)
        recorder.record(mapOf("sessionState" to 2, "resistanceLevel" to 9), maxResistanceLevel = 8)
        runCurrent()

        assertEquals(listOf(32), dao.savedSamples.map { it.resistanceLevel })
        assertNotNull(recorder.error.value)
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
            val recorder = WorkoutRecorder(dao, backgroundScope, clock = { 0 }, monotonicClock = { 0 })
            recorder.record(mapOf("sessionState" to 2, "resistanceLevel" to level), maximum)
            runCurrent()
            assertEquals(if (valid) listOf(level) else emptyList<Int>(), dao.savedSamples.map { it.resistanceLevel })
            if (valid) assertNull(recorder.error.value) else assertNotNull(recorder.error.value)
        }
    }
}
