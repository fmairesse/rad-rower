package io.radrower

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.data.RadRowerDatabase
import io.radrower.core.data.WorkoutSample
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomMigrationFixtureTest {
    private val context = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun opensMigratedFixtureReadsInstantsRecoversRecordingAndEnforcesForeignKeysAndCascade() = runBlocking {
        val databaseName = "migrated-room-v1-fixture-test.db"
        context.deleteDatabase(databaseName)
        val database = Room.databaseBuilder(context, RadRowerDatabase::class.java, databaseName)
            .createFromAsset("migrated-room-v1.db")
            .build()
        try {
            val dao = database.workouts()
            val completedId = "00000000-0000-4000-8000-000000000001"
            val recordingId = "00000000-0000-4000-8000-000000000002"
            val completed = requireNotNull(dao.workout(completedId))
            val recording = requireNotNull(dao.workout(recordingId))

            assertEquals(Instant.ofEpochMilli(1_000), completed.startedAt)
            assertEquals(Instant.ofEpochMilli(2_000), completed.endedAt)
            assertEquals(Instant.ofEpochMilli(1_500), completed.lastSampleAt)
            assertEquals("completed", completed.status)
            assertEquals(42.5, completed.distanceM!!, 0.0)
            assertEquals(1, completed.sampleCount)
            assertEquals(500L, completed.activeMs)
            assertEquals(24.5, completed.cadenceTotalSpm, 0.0)
            assertFalse(completed.exported)

            assertEquals(Instant.ofEpochMilli(3_000), recording.startedAt)
            assertNull(recording.endedAt)
            assertEquals(Instant.ofEpochMilli(3_500), recording.lastSampleAt)
            assertEquals("recording", recording.status)
            assertFalse(recording.partial)

            val completedSample = dao.samples(completedId).single()
            assertEquals(Instant.ofEpochMilli(1_500), completedSample.timestamp)
            assertEquals(SessionState.IDLE.code, completedSample.sessionState)
            assertEquals(111.5, completedSample.powerW!!, 0.0)
            assertEquals(3, completedSample.resistanceLevel)
            assertEquals(completedId, completedSample.workoutId)
            val completedSegment = dao.segments(completedId).single()
            assertEquals("rowing", completedSegment.type)
            assertEquals(Instant.ofEpochMilli(1_000), completedSegment.startedAt)
            assertEquals(Instant.ofEpochMilli(2_000), completedSegment.endedAt)

            val recordingSample = dao.samples(recordingId).single()
            assertEquals(recordingId, recordingSample.workoutId)
            assertEquals(Instant.ofEpochMilli(3_500), recordingSample.timestamp)
            val recordingSegment = dao.segments(recordingId).single()
            assertEquals("rowing", recordingSegment.type)
            assertEquals(Instant.ofEpochMilli(3_000), recordingSegment.startedAt)
            assertNull(recordingSegment.endedAt)
            dao.recoverInterrupted()
            val recovered = requireNotNull(dao.workout(recordingId))
            assertEquals("interrupted", recovered.status)
            assertEquals(Instant.ofEpochMilli(3_500), recovered.endedAt)
            assertEquals(Instant.ofEpochMilli(3_500), dao.segments(recordingId).single().endedAt)

            try {
                dao.insertSample(
                    WorkoutSample(
                        workoutId = "missing-workout",
                        sequence = 0,
                        timestamp = Instant.ofEpochMilli(4_000),
                        sessionState = SessionState.IDLE.code,
                        resistanceLevel = 3,
                    ),
                )
                throw AssertionError("Expected the sample foreign key to reject an unknown workout.")
            } catch (_: SQLiteConstraintException) {
            }

            assertEquals(1, dao.deleteHistoryWorkout(completedId))
            assertNull(dao.workout(completedId))
            assertTrue(dao.samples(completedId).isEmpty())
            assertTrue(dao.segments(completedId).isEmpty())
            assertFalse(dao.samples(recordingId).isEmpty())
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }
}
