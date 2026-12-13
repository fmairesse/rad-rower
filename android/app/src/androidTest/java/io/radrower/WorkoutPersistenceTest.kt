package io.radrower

import io.radrower.core.bluetooth.SessionState
import io.radrower.core.bluetooth.MetricUpdate
import io.radrower.core.bluetooth.RowerMetricUpdate
import io.radrower.core.data.RadRowerDatabase
import io.radrower.core.data.Segment
import io.radrower.core.data.Workout
import io.radrower.core.data.WorkoutDao
import io.radrower.core.data.WorkoutSample
import io.radrower.core.data.WorkoutSummary
import io.radrower.export.ExportSettings
import io.radrower.export.ExportWorker
import io.radrower.workout.WorkoutRecorder
import androidx.room.Room
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds

@RunWith(AndroidJUnit4::class)
class WorkoutPersistenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "workout-persistence-test.db"
    private lateinit var database: RadRowerDatabase
    private lateinit var scope: CoroutineScope

    @Before fun setup() {
        context.deleteDatabase(name)
        database = Room.databaseBuilder(context, RadRowerDatabase::class.java, name).build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After fun cleanup() {
        scope.cancel()
        database.close()
        context.deleteDatabase(name)
    }

    private suspend fun waitUntil(predicate: suspend () -> Boolean) {
        withTimeout(10_000.milliseconds) {
            while (!predicate()) delay(20.milliseconds)
        }
    }

    private fun instant(epochMillis: Long) = Instant.ofEpochMilli(epochMillis)

    private fun WorkoutRecorder.recordMetrics(vararg values: Pair<String, Any?>) {
        val reported = values.toMap()
        fun metric(key: String): MetricUpdate<Double>? =
            if (key in reported) MetricUpdate((reported[key] as? Number)?.toDouble()) else null
        fun integer(key: String): MetricUpdate<Int>? =
            if (key in reported) MetricUpdate((reported[key] as? Number)?.toInt()) else null
        val sessionState =
            if ("sessionState" in reported) {
                MetricUpdate((reported["sessionState"] as? Number)?.toInt()?.let(SessionState::fromCode))
            } else {
                null
            }
        record(
            RowerMetricUpdate(
                powerW = metric("powerW"),
                distanceM = metric("distanceM"),
                resistanceLevel = MetricUpdate(1),
                sessionState = sessionState,
                elapsedS = metric("elapsedS"),
                caloriesKcal = metric("caloriesKcal"),
                averageWatts = metric("averageWatts"),
                paused = metric("paused"),
                caloriesPerHour = metric("caloriesPerHour"),
                averageHeartRateBpm = integer("averageHeartRateBpm"),
                strokesCount = metric("strokesCount"),
                cadenceSpm = metric("cadenceSpm"),
                averagePace = metric("averagePace"),
            ),
            maxResistanceLevel = 24,
        )
    }

    @Test fun summaryIncludesOnlyCompletedWorkoutsAndClampsNegativeMeasurements() = runBlocking {
        val dao = database.workouts()
        assertEquals(WorkoutSummary(0, 0.0, 0.0, null), dao.observeSummary().first())
        val base = Workout(
            id = "completed",
            startedAt = instant(200),
            status = "completed",
            partial = false,
            distanceM = 999.5,
            elapsedS = 3_723.0,
        )
        dao.upsertWorkout(base)
        dao.upsertWorkout(base.copy(
            id = "partial", startedAt = instant(100), partial = true,
            distanceM = 0.5, elapsedS = 61.0,
        ))
        dao.upsertWorkout(base.copy(id = "recording", startedAt = instant(1), status = "recording"))
        dao.upsertWorkout(base.copy(id = "interrupted", startedAt = instant(2), status = "interrupted"))
        dao.upsertWorkout(base.copy(id = "negative", distanceM = -1.0, elapsedS = -1.0))
        dao.upsertWorkout(base.copy(id = "null", distanceM = null, elapsedS = null))
        val result = dao.observeSummary().first()
        assertEquals(4, result.workoutCount)
        assertEquals(1_000.0, result.distanceM, 0.0)
        assertEquals(3_784.0, result.workoutDurationS, 0.0)
        assertEquals(instant(100), result.firstWorkoutAt)
        dao.upsertWorkout(base.copy(id = "infinite", distanceM = Double.POSITIVE_INFINITY, elapsedS = Double.POSITIVE_INFINITY))
        val infinite = dao.observeSummary().first()
        assertEquals(Double.POSITIVE_INFINITY, infinite.distanceM, 0.0)
        assertEquals(Double.POSITIVE_INFINITY, infinite.workoutDurationS, 0.0)
    }

    @Test fun summaryUpdatesWhenHistoryChanges() = runBlocking {
        val dao = database.workouts()
        val updates = Channel<WorkoutSummary>(Channel.UNLIMITED)
        val job = launch { dao.observeSummary().collect { updates.send(it) } }
        suspend fun awaitSummary(predicate: (WorkoutSummary) -> Boolean): WorkoutSummary =
            withTimeout(10_000.milliseconds) {
                while (true) {
                    val value = updates.receive()
                    if (predicate(value)) return@withTimeout value
                }
                error("unreachable")
            }
        try {
            awaitSummary { it.workoutCount == 0 }
            val workout = Workout(
                id = "one",
                startedAt = instant(100),
                status = "recording",
                partial = false,
                distanceM = 500.0,
                elapsedS = 90.0,
            )
            dao.upsertWorkout(workout)
            dao.upsertWorkout(workout.copy(status = "completed"))
            assertEquals(
                WorkoutSummary(1, 500.0, 90.0, instant(100)),
                awaitSummary { it.workoutCount == 1 },
            )
            assertEquals(1, dao.deleteHistoryWorkout(workout.id))
            assertEquals(WorkoutSummary(0, 0.0, 0.0, null), awaitSummary { it.workoutCount == 0 })
        } finally {
            job.cancel()
            updates.close()
        }
    }

    @Test fun savesWorkoutSamplesAndRecoversAfterReopening() = runBlocking {
        val dao = database.workouts()
        val recorder = WorkoutRecorder(dao, scope)
        recorder.recordMetrics("sessionState" to 1, "distanceM" to 999)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 0, "distanceM" to 0)
        recorder.recordMetrics(
            "powerW" to 120,
            "cadenceSpm" to 24,
            "averageWatts" to 110,
            "paused" to 5,
            "caloriesPerHour" to 800,
            "averagePace" to 145,
            "averageHeartRateBpm" to 121,
        )
        recorder.recordMetrics(
            "sessionState" to 3, "distanceM" to 100, "caloriesKcal" to 10,
            "averageHeartRateBpm" to 0,
        )
        recorder.recordMetrics("powerW" to null, "averagePace" to null)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 60)
        recorder.recordMetrics("sessionState" to 4, "distanceM" to 0, "caloriesKcal" to 0)
        recorder.recordMetrics("sessionState" to 1)
        waitUntil { dao.workouts().singleOrNull()?.status == "completed" }
        val workout = dao.workouts().single()
        assertFalse(workout.partial)
        assertEquals(100.0, workout.distanceM!!, 0.0)
        assertEquals(10.0, workout.caloriesKcal!!, 0.0)
        assertEquals(24.0, workout.averageCadenceSpm!!, 0.0)
        assertEquals(110.0, workout.averagePowerW!!, 0.0)
        assertEquals(145.0, workout.averagePaceSPer500M!!, 0.0)
        assertEquals(800.0, workout.caloriesPerHour!!, 0.0)
        assertEquals(121, workout.averageHeartRateBpm)
        val samples = dao.samples(workout.id)
        assertEquals(5, samples.size)
        assertEquals(samples.size, workout.sampleCount)
        assertEquals((0..4).toList(), samples.map { it.sequence })
        assertEquals(120.0, samples[1].powerW!!, 0.0)
        assertEquals(24.0, samples[1].cadenceSpm!!, 0.0)
        assertTrue(samples.all { it.resistanceLevel == 1 })
        assertNull(samples[3].powerW)
        val segments = dao.segments(workout.id)
        assertEquals(listOf("rowing", "pause", "rowing"), segments.map { it.type })
        assertEquals(listOf(0, 1, 2), segments.map { it.sequence })
        assertEquals(workout.startedAt, segments.first().startedAt)
        assertEquals(workout.endedAt, segments.last().endedAt)
        assertEquals(segments[0].endedAt, segments[1].startedAt)
        assertEquals(segments[1].endedAt, segments[2].startedAt)
        scope.cancel()
        database.close()
        database = Room.databaseBuilder(context, RadRowerDatabase::class.java, name).build()
        assertEquals(workout, database.workouts().workouts().single())
        assertEquals(samples, database.workouts().samples(workout.id))
        assertEquals(segments, database.workouts().segments(workout.id))
    }

    @Test fun cadenceAverageIgnoresInvalidReadingsAndResetsForNextWorkout() = runBlocking {
        val dao = database.workouts()
        val recorder = WorkoutRecorder(dao, scope)
        recorder.recordMetrics("sessionState" to 1)
        recorder.recordMetrics("sessionState" to 2, "cadenceSpm" to 10)
        recorder.recordMetrics("cadenceSpm" to 20)
        recorder.recordMetrics("cadenceSpm" to 0)
        recorder.recordMetrics("sessionState" to 3, "cadenceSpm" to 100)
        recorder.recordMetrics("sessionState" to 2, "cadenceSpm" to 30)
        recorder.recordMetrics("sessionState" to 4, "elapsedS" to 60)
        waitUntil { dao.workouts().singleOrNull()?.status == "completed" }
        val first = dao.workouts().single()
        assertEquals(20.0, first.averageCadenceSpm!!, 0.0)

        recorder.recordMetrics("sessionState" to 2, "cadenceSpm" to 40)
        recorder.recordMetrics("sessionState" to 4, "elapsedS" to 60)
        waitUntil { dao.workouts().size == 2 && dao.workouts().all { it.status == "completed" } }
        val second = dao.workouts().single { it.id != first.id }
        assertEquals(40.0, second.averageCadenceSpm!!, 0.0)
    }

    @Test fun exportsOnlyPendingEligibleWorkoutsAndMarksOnlyAfterSuccess() = runBlocking {
        val dao = database.workouts()
        val completed = Workout(
            id = "pending",
            startedAt = instant(100),
            endedAt = instant(200),
            status = "completed", partial = false,
        )
        dao.upsertWorkout(completed)
        dao.upsertWorkout(completed.copy(id = "exported", exported = true))
        dao.upsertWorkout(completed.copy(id = "partial", partial = true))
        dao.upsertWorkout(completed.copy(id = "interrupted", status = "interrupted"))
        dao.upsertWorkout(completed.copy(id = "invalid", endedAt = instant(100)))
        assertEquals(listOf("pending"), dao.pendingExports().map { it.id })
        try {
            ExportWorker.exportPendingWorkout(dao, "pending") { _, _, _ -> error("write failed") }
            fail("Expected export failure")
        } catch (_: IllegalStateException) {
            assertFalse(dao.workout("pending")!!.exported)
        }
        var writes = 0
        assertTrue(ExportWorker.exportPendingWorkout(dao, "pending") { workout, _, _ ->
            assertEquals("pending", workout.id)
            writes++
            true
        })
        assertTrue(dao.workout("pending")!!.exported)
        assertFalse(ExportWorker.exportPendingWorkout(dao, "pending") { _, _, _ -> writes++; true })
        assertFalse(ExportWorker.exportPendingWorkout(dao, "partial") { _, _, _ -> writes++; true })
        assertEquals(1, writes)
    }

    @Test fun historyDeletionCascadesAndProtectsRecordingWorkouts() = runBlocking {
        val dao = database.workouts()
        val active = Workout(
            id = "active",
            startedAt = instant(100),
            partial = false,
        )
        val completed = active.copy(id = "completed", status = "completed")
        dao.upsertWorkout(active)
        dao.save(
            completed,
            WorkoutSample("completed", 0, instant(100), 2, resistanceLevel = 1),
            listOf(Segment("completed", 0, "rowing", instant(100), instant(200))),
        )
        assertEquals(0, dao.deleteHistoryWorkout("active"))
        assertNotNull(dao.workout("active"))
        assertEquals(1, dao.deleteHistoryWorkout("completed"))
        assertNull(dao.workout("completed"))
        assertTrue(dao.samples("completed").isEmpty())
        assertTrue(dao.segments("completed").isEmpty())
        assertEquals(0, dao.deleteHistoryWorkout("missing"))
    }

    @Test fun skippedExportRemainsPending() = runBlocking {
        val dao = database.workouts()
        dao.upsertWorkout(
            Workout(
                id = "pending",
                startedAt = instant(100),
                endedAt = instant(200),
                status = "completed", partial = false,
            ),
        )
        assertFalse(ExportWorker.exportPendingWorkout(dao, "pending") { _, _, _ -> false })
        assertFalse(dao.workout("pending")!!.exported)
        assertEquals(listOf("pending"), dao.pendingExports().map { it.id })
    }

    @Test fun enablingExportSchedulesOnlyEligiblePendingWorkouts() = runBlocking {
        val dao = database.workouts()
        val preferences = context.getSharedPreferences("export-persistence-test", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        try {
            val writes = mutableListOf<String>()
            fun settings() = ExportSettings(
                preferences,
                enqueuePending = {
                    dao.pendingExports().forEach { pending ->
                        ExportWorker.exportPendingWorkout(dao, pending.id) { workout, _, _ ->
                            writes += workout.id
                            true
                        }
                    }
                },
                cancelPending = {},
            )
            val initial = settings()
            initial.setEnabled(false)
            val workout = Workout(
                id = "pending",
                startedAt = instant(100),
                endedAt = instant(200),
                status = "completed", partial = false,
            )
            dao.upsertWorkout(workout)
            dao.upsertWorkout(workout.copy(id = "exported", exported = true))
            dao.upsertWorkout(workout.copy(id = "partial", partial = true))
            initial.enqueueIfEnabled()
            assertTrue(writes.isEmpty())
            assertFalse(dao.workout("pending")!!.exported)

            settings().setEnabled(true)
            assertEquals(listOf("pending"), writes)
            assertTrue(dao.workout("pending")!!.exported)
            assertFalse(dao.workout("partial")!!.exported)
        } finally {
            preferences.edit().clear().commit()
        }
    }

    @Test fun signalsCompletionAfterSaving() = runBlocking {
        val dao = database.workouts()
        var now = 1_000L
        val scheduled = kotlinx.coroutines.CompletableDeferred<Workout>()
        val recorder = WorkoutRecorder(dao, scope, clock = { now }) {
            assertEquals("completed", dao.workout(it.id)!!.status)
            scheduled.complete(it)
        }
        recorder.recordMetrics("sessionState" to 1)
        now += 1_000
        recorder.recordMetrics("sessionState" to 2)
        now += 1_000
        recorder.recordMetrics("sessionState" to 4)
        val workout = withTimeout(10_000.milliseconds) { scheduled.await() }
        assertFalse(workout.exported)
        assertEquals(listOf(workout.id), dao.pendingExports().map { it.id })
    }

    @Test fun shortWorkoutIsDeletedWithSamplesAndSegmentsWithoutSchedulingExport() = runBlocking {
        val dao = database.workouts()
        val discarded = CompletableDeferred<Unit>()
        var scheduled = false
        var now = 1_000L
        val recorder = WorkoutRecorder(
            dao, scope, clock = { now },
            onShortWorkout = { discarded.complete(Unit) },
            onCompleted = { scheduled = true },
        )
        recorder.recordMetrics("sessionState" to 1)
        now += 1_000
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 0)
        waitUntil { dao.workouts().isNotEmpty() }
        val id = dao.workouts().single().id
        now += 1_000
        recorder.recordMetrics("sessionState" to 3, "elapsedS" to 59)
        now += 1_000
        recorder.recordMetrics("sessionState" to 4, "elapsedS" to 0)
        withTimeout(10_000.milliseconds) { discarded.await() }

        assertNull(dao.workout(id))
        assertTrue(dao.samples(id).isEmpty())
        assertTrue(dao.segments(id).isEmpty())
        assertTrue(dao.pendingExports().isEmpty())
        assertFalse(scheduled)
    }

    @Test fun oneMinuteAndUnknownDurationsAreSavedNormally() = runBlocking {
        val dao = database.workouts()
        val saved = kotlinx.coroutines.channels.Channel<Workout>(2)
        var discarded = false
        var now = 1_000L
        val recorder = WorkoutRecorder(
            dao, scope, clock = { now },
            onShortWorkout = { discarded = true },
            onCompleted = { saved.send(it) },
        )
        recorder.recordMetrics("sessionState" to 1)
        now += 1_000
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 0)
        now += 1_000
        recorder.recordMetrics("sessionState" to 4, "elapsedS" to 60)
        val minute = withTimeout(10_000.milliseconds) { saved.receive() }
        now += 1_000
        recorder.recordMetrics("sessionState" to 1)
        now += 1_000
        recorder.recordMetrics("sessionState" to 2)
        now += 1_000
        recorder.recordMetrics("sessionState" to 4)
        val unknown = withTimeout(10_000.milliseconds) { saved.receive() }

        assertEquals(60.0, minute.elapsedS!!, 0.0)
        assertNull(unknown.elapsedS)
        assertEquals(setOf(minute.id, unknown.id), dao.pendingExports().map { it.id }.toSet())
        assertFalse(discarded)
    }

    @Test fun failedShortWorkoutDeletionIsReportedWithoutToastOrExport() = runBlocking {
        val dao = database.workouts()
        var discarded = false
        var scheduled = false
        var now = 1_000L
        val recorder = WorkoutRecorder(
            dao, scope, clock = { now },
            onShortWorkout = { discarded = true },
            onCompleted = { scheduled = true },
        )
        recorder.recordMetrics("sessionState" to 1)
        now += 1_000
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 0)
        waitUntil { dao.workouts().isNotEmpty() }
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_short_delete BEFORE DELETE ON workouts " +
                "BEGIN SELECT RAISE(ABORT, 'delete failed'); END",
        )
        now += 1_000
        recorder.recordMetrics("sessionState" to 4, "elapsedS" to 10)
        val message = withTimeout(10_000.milliseconds) { recorder.error.first { it != null } }

        assertTrue(requireNotNull(message).contains("Workout storage failed"))
        assertEquals("recording", dao.workouts().single().status)
        assertFalse(discarded)
        assertFalse(scheduled)
    }

    @Test fun schedulingFailureDoesNotLoseCompletedWorkout() = runBlocking {
        val dao = database.workouts()
        var now = 1_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now }) {
            error("scheduler unavailable")
        }
        recorder.recordMetrics("sessionState" to 1)
        now += 1_000
        recorder.recordMetrics("sessionState" to 2)
        now += 1_000
        recorder.recordMetrics("sessionState" to 4)
        val message = withTimeout(10_000.milliseconds) { recorder.error.first { it != null } }
        assertTrue(requireNotNull(message).contains("Workout saved, but export could not be scheduled"))
        assertEquals("completed", dao.workouts().single().status)
        assertEquals(1, dao.pendingExports().size)
    }

    @Test fun calculatesAverageSpeedFromRowerElapsedTime() = runBlocking {
        val dao = database.workouts()
        val recorder = WorkoutRecorder(dao, scope)
        recorder.recordMetrics("sessionState" to 1)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 100, "distanceM" to 0)
        recorder.recordMetrics("sessionState" to 3, "elapsedS" to 110, "distanceM" to 300)
        recorder.recordMetrics("elapsedS" to 110, "distanceM" to 0)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 110, "distanceM" to 300)
        recorder.recordMetrics("elapsedS" to 120, "distanceM" to 500)
        recorder.recordMetrics("sessionState" to 4, "elapsedS" to 120, "distanceM" to 0)
        recorder.recordMetrics("sessionState" to 1)

        waitUntil { dao.workouts().singleOrNull()?.status == "completed" }
        val workout = dao.workouts().single()

        assertFalse(workout.partial)
        assertEquals(120.0, workout.elapsedS!!, 0.0)
        assertEquals(500.0, workout.distanceM!!, 0.0)
        assertEquals(15.0, workout.averageSpeedKmh!!, 0.0)
        assertNull(workout.averagePaceSPer500M)
    }

    @Test fun preservesRowerPaceButOmitsCalculatedSpeedForPartialWorkout() = runBlocking {
        val dao = database.workouts()
        val recorder = WorkoutRecorder(dao, scope)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 100, "distanceM" to 300)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 120, "distanceM" to 500, "averagePace" to 145)
        recorder.recordMetrics("sessionState" to 4, "elapsedS" to 120, "distanceM" to 500)
        recorder.recordMetrics("sessionState" to 1)

        waitUntil { dao.workouts().singleOrNull()?.status == "completed" }
        val workout = dao.workouts().single()

        assertTrue(workout.partial)
        assertNull(workout.averageSpeedKmh)
        assertEquals(145.0, workout.averagePaceSPer500M!!, 0.0)
    }

    @Test fun disconnectAndRecoveryPreserveInterruptedWorkouts() = runBlocking {
        val dao = database.workouts()
        val recorder = WorkoutRecorder(dao, scope)
        recorder.recordMetrics("sessionState" to 3, "elapsedS" to 50)
        recorder.disconnect()
        waitUntil { dao.workouts().singleOrNull()?.status == "interrupted" }
        val first = dao.workouts().single()
        assertTrue(first.partial)
        assertNotNull(first.endedAt)
        assertEquals("pause", dao.segments(first.id).single().type)
        assertEquals(first.endedAt, dao.segments(first.id).single().endedAt)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 0)
        waitUntil { dao.workouts().size == 2 }
        scope.cancel()
        dao.recoverInterrupted()
        val recovered = dao.workouts().single { it.id != first.id }
        assertEquals("interrupted", recovered.status)
        assertEquals(dao.samples(recovered.id).single().timestamp, recovered.endedAt)
        assertEquals(1, dao.samples(recovered.id).size)
        assertEquals(recovered.endedAt, dao.segments(recovered.id).single().endedAt)
    }

    @Test fun recoveryRejectsRecordingsWithoutSamplesWithoutChangingOtherWorkouts() = runBlocking {
        val dao = database.workouts()
        val valid = Workout(id = "valid", startedAt = instant(100), partial = false, sampleCount = 1)
        val missing = Workout(id = "missing", startedAt = instant(200), partial = false)
        val imported = Workout(id = "imported", startedAt = instant(100), status = "completed", partial = false)
        val validSegment = Segment(valid.id, 0, "rowing", instant(100))
        val missingSegment = Segment(missing.id, 0, "rowing", instant(200))
        dao.save(
            valid,
            WorkoutSample(valid.id, 0, instant(150), SessionState.IN_PROGRESS.code, resistanceLevel = 1),
            listOf(validSegment),
        )
        dao.save(missing, null, listOf(missingSegment))
        dao.save(imported, null)

        try {
            dao.recoverInterrupted()
            fail("Expected recovery to reject a recording without samples")
        } catch (error: IllegalStateException) {
            assertTrue(error.message!!.contains("without samples"))
        }
        assertEquals(valid, dao.workout(valid.id))
        assertEquals(missing, dao.workout(missing.id))
        assertEquals(imported, dao.workout(imported.id))
        assertEquals(listOf(validSegment), dao.segments(valid.id))
        assertEquals(listOf(missingSegment), dao.segments(missing.id))

        dao.upsertSample(WorkoutSample(missing.id, 0, instant(250), SessionState.IN_PROGRESS.code, resistanceLevel = 1))
        dao.recoverInterrupted()
        assertEquals(instant(150), dao.workout(valid.id)!!.endedAt)
        assertEquals(instant(250), dao.workout(missing.id)!!.endedAt)
        assertEquals(imported, dao.workout(imported.id))
    }

    @Test fun resumesConsistentWorkoutWithoutFillingTheGap() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now })
        recorder.recordMetrics("sessionState" to 1)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 60, "distanceM" to 100, "powerW" to 100)
        now += 1_000
        recorder.pauseForReconnect()
        now += 5_000
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 66, "distanceM" to 110, "powerW" to 110)
        now += 1_000
        recorder.finish(completed = true)

        val workout = dao.workouts().single()
        assertEquals("completed", workout.status)
        assertEquals(listOf(100.0, 110.0), dao.samples(workout.id).map { it.distanceM })
        val segments = dao.segments(workout.id)
        assertEquals(2, segments.size)
        assertEquals(
            5_000L,
            segments[1].startedAt.toEpochMilli() - segments[0].endedAt!!.toEpochMilli(),
        )
    }

    @Test fun incompatibleCountersInterruptOldWorkoutOnReconnect() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now })
        recorder.recordMetrics("sessionState" to 1)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 100, "distanceM" to 200)
        now += 1_000
        recorder.pauseForReconnect()
        now += 1_000
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 10, "distanceM" to 10)
        recorder.finish(completed = false)

        val workouts = dao.workouts()
        assertEquals(2, workouts.size)
        assertTrue(workouts.all { it.status == "interrupted" })
        assertTrue(workouts.single { it.elapsedS == 10.0 }.partial)
    }

    @Test fun missingComparableCountersInterruptOldWorkout() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now })
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 100)
        now += 1_000
        recorder.pauseForReconnect()
        now += 1_000
        recorder.recordMetrics("sessionState" to 2, "distanceM" to 200)
        recorder.finish(completed = false)
        assertEquals(2, dao.workouts().count { it.status == "interrupted" })
    }

    @Test fun explicitStopDuringGapCompletesAtLastKnownBoundary() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now })
        recorder.recordMetrics("sessionState" to 1)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 90)
        now += 1_000
        recorder.pauseForReconnect()
        val boundary = now
        now += 5_000
        recorder.finish(completed = true)
        val workout = dao.workouts().single()
        assertEquals("completed", workout.status)
        assertEquals(instant(boundary), workout.endedAt)
        assertEquals(instant(boundary), dao.segments(workout.id).single().endedAt)
    }

    @Test fun recoveryDuringGapKeepsTheClosedSegmentWithinTheWorkout() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now })
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 90)
        now += 1_000
        recorder.pauseForReconnect()
        waitUntil {
            val workout = dao.workouts().singleOrNull()
            workout != null && dao.segments(workout.id).singleOrNull()?.endedAt != null
        }
        scope.cancel()
        dao.recoverInterrupted()
        val workout = dao.workouts().single()
        assertEquals("interrupted", workout.status)
        assertEquals(instant(now), workout.endedAt)
        assertEquals(instant(now), dao.segments(workout.id).single().endedAt)
    }

    @Test fun recordsRepeatedTransitionsAndFinishesWhilePaused() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now })
        fun send(state: Int?) {
            recorder.recordMetrics("sessionState" to state)
            now += 1_000
        }
        send(1)
        send(2)
        send(2)
        send(3)
        send(3)
        send(2)
        send(3)
        send(4)
        waitUntil { dao.workouts().singleOrNull()?.status == "completed" }
        val workout = dao.workouts().single()
        val segments = dao.segments(workout.id)
        assertEquals(listOf("rowing", "pause", "rowing", "pause"), segments.map { it.type })
        assertEquals(
            listOf(2_000L, 2_000L, 1_000L, 1_000L),
            segments.map { it.endedAt!!.toEpochMilli() - it.startedAt.toEpochMilli() },
        )
        assertEquals(
            listOf(1_000L, 3_000L, 5_000L, 6_000L),
            segments.map { it.startedAt.toEpochMilli() - 1_700_000_000_000L },
        )
        assertEquals(workout.endedAt, segments.last().endedAt)
    }

    @Test fun unknownStateDoesNotSplitTheCurrentSegment() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now })
        recorder.recordMetrics("sessionState" to 1)
        recorder.recordMetrics("sessionState" to 2)
        now += 1_000
        recorder.recordMetrics("sessionState" to 99)
        now += 1_000
        recorder.recordMetrics("sessionState" to 2)
        now += 1_000
        recorder.recordMetrics("sessionState" to 4)
        waitUntil { dao.workouts().singleOrNull()?.status == "completed" }
        val workout = dao.workouts().single()
        assertEquals(listOf(Segment(workout.id, 0, "rowing", workout.startedAt, workout.endedAt)), dao.segments(workout.id))
    }

    @Test fun invalidSegmentRollsBackWorkoutAndSample() = runBlocking {
        val dao = database.workouts()
        val workout = Workout(
            id = "test",
            startedAt = instant(100),
            partial = false,
        )
        dao.save(workout, null)
        val sample = WorkoutSample(
            workoutId = workout.id, sequence = 0, timestamp = instant(101),
            sessionState = 2, resistanceLevel = 1,
        )
        try {
            dao.save(workout.copy(sampleCount = 1), sample, listOf(Segment("missing", 0, "rowing", instant(100))))
            fail("Expected a foreign-key failure")
        } catch (_: android.database.sqlite.SQLiteConstraintException) {
            assertEquals(0, dao.workouts().single().sampleCount)
            assertTrue(dao.samples(workout.id).isEmpty())
            assertTrue(dao.segments(workout.id).isEmpty())
        }
    }

    @Test fun invalidSampleRollsBackWorkoutUpdate() = runBlocking {
        val dao = database.workouts()
        val original = Workout(
            id = "test",
            startedAt = instant(100),
            partial = false,
        )
        dao.save(original, null)
        try {
            dao.save(
                original.copy(status = "completed"),
                WorkoutSample(
                    workoutId = "missing",
                    sequence = 0,
                    timestamp = instant(100),
                    sessionState = SessionState.IDLE.code,
                    resistanceLevel = 1,
                ),
            )
            fail("Expected a foreign-key failure")
        } catch (_: android.database.sqlite.SQLiteConstraintException) {
            assertEquals("recording", dao.workouts().single().status)
        }
    }

    @Test fun storageFailureIsReported() = runBlocking {
        val dao = database.workouts()
        val failingDao = object : WorkoutDao() {
            @Volatile var failWrites = false
            override suspend fun upsertWorkout(workout: Workout) = dao.upsertWorkout(workout)
            override suspend fun upsertSample(sample: WorkoutSample) = dao.upsertSample(sample)
            override suspend fun upsertSegment(segment: Segment) = dao.upsertSegment(segment)
            override fun observeWorkouts() = dao.observeWorkouts()
            override fun observeSummary() = dao.observeSummary()
            override suspend fun workouts() = dao.workouts()
            override suspend fun workout(id: String) = dao.workout(id)
            override suspend fun deleteWorkout(id: String) = dao.deleteWorkout(id)
            override suspend fun deleteHistoryWorkout(id: String) = dao.deleteHistoryWorkout(id)
            override suspend fun pendingExports() = dao.pendingExports()
            override suspend fun markExported(id: String) = dao.markExported(id)
            override suspend fun samples(id: String) = dao.samples(id)
            override suspend fun segments(id: String) = dao.segments(id)
            override suspend fun hasRecordingWithoutSamples() = dao.hasRecordingWithoutSamples()
            override suspend fun closeRecoveredSegments() = dao.closeRecoveredSegments()
            override suspend fun markInterrupted() = dao.markInterrupted()
            override suspend fun recoverInterrupted() = dao.recoverInterrupted()
            override suspend fun save(workout: Workout, sample: WorkoutSample?, segments: List<Segment>) {
                if (failWrites) error("Storage unavailable")
                dao.save(workout, sample, segments)
            }
        }
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(failingDao, scope, clock = { now })
        recorder.recordMetrics(
            "sessionState" to 2, "elapsedS" to 0, "distanceM" to 10, "cadenceSpm" to 10, "powerW" to 100,
        )
        waitUntil { dao.workouts().isNotEmpty() }
        now += 1_000
        recorder.pauseForReconnect()
        val workout = dao.workouts().single()
        waitUntil { dao.segments(workout.id).single().endedAt != null }
        now += 1_000
        failingDao.failWrites = true
        recorder.recordMetrics(
            "sessionState" to 2, "elapsedS" to 70, "distanceM" to 20, "cadenceSpm" to 100, "powerW" to 150,
        )
        val message = withTimeout(10_000.milliseconds) { recorder.error.first { it != null } }
        assertTrue(requireNotNull(message).contains("Workout storage failed"))
        failingDao.failWrites = false
        now += 1_000
        recorder.recordMetrics(
            "sessionState" to 2, "elapsedS" to 71, "distanceM" to 21, "cadenceSpm" to 30, "powerW" to 160,
        )
        now += 1_000
        recorder.finish(completed = true)
        assertEquals(listOf(10.0, 21.0), dao.samples(workout.id).map { it.distanceM })
        assertEquals(20.0, dao.workout(workout.id)!!.averageCadenceSpm!!, 0.0)
        assertEquals(2, dao.segments(workout.id).size)
    }
}
