package io.radrower

import androidx.room.Room
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration.Companion.milliseconds

@RunWith(AndroidJUnit4::class)
class WorkoutPersistenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "workout-persistence-test.db"
    private lateinit var database: WorkoutDatabase
    private lateinit var scope: CoroutineScope

    @Before fun setup() {
        context.deleteDatabase(name)
        database = Room.databaseBuilder(context, WorkoutDatabase::class.java, name).build()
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

    private fun WorkoutRecorder.recordMetrics(vararg values: Pair<String, Any?>) {
        record(mapOf(*values, "resistanceLevel" to 1))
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
        recorder.recordMetrics("powerW" to null)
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
        assertEquals(145.0, workout.rowerAveragePaceSPer500M!!, 0.0)
        assertEquals(800.0, workout.caloriesPerHour!!, 0.0)
        assertEquals(121, workout.averageHeartRateBpm)
        val samples = dao.samples(workout.id)
        assertEquals(6, samples.size)
        assertEquals(samples.size, workout.sampleCount)
        assertEquals((0..5).toList(), samples.map { it.sequence })
        assertEquals(120.0, samples[1].powerW!!, 0.0)
        assertEquals(24.0, samples[1].cadenceSpm!!, 0.0)
        assertTrue(samples.all { it.resistanceLevel == 1 })
        assertNull(samples[3].powerW)
        val segments = dao.segments(workout.id)
        assertEquals(listOf("rowing", "pause", "rowing"), segments.map { it.type })
        assertEquals(listOf(0, 1, 2), segments.map { it.sequence })
        assertEquals(workout.startedAtEpochMs, segments.first().startedAtEpochMs)
        assertEquals(workout.endedAtEpochMs, segments.last().endedAtEpochMs)
        assertEquals(segments[0].endedAtEpochMs, segments[1].startedAtEpochMs)
        assertEquals(segments[1].endedAtEpochMs, segments[2].startedAtEpochMs)
        scope.cancel()
        database.close()
        database = Room.databaseBuilder(context, WorkoutDatabase::class.java, name).build()
        assertEquals(workout, database.workouts().workouts().single())
        assertEquals(samples, database.workouts().samples(workout.id))
        assertEquals(segments, database.workouts().segments(workout.id))
    }

    private fun createOldDatabase(version: Int): SQLiteDatabase {
        database.close()
        context.deleteDatabase(name)
        val schema = JSONObject(
            InstrumentationRegistry.getInstrumentation().context.assets
                .open("io.radrower.WorkoutDatabase/$version.json").bufferedReader().use { it.readText() },
        ).getJSONObject("database")
        val raw = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null)
        val entities = schema.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            raw.execSQL(entity.getString("createSql").replace($$"${TABLE_NAME}", table))
            val indices = entity.optJSONArray("indices")
            for (j in 0 until (indices?.length() ?: 0)) {
                raw.execSQL(indices!!.getJSONObject(j).getString("createSql").replace($$"${TABLE_NAME}", table))
            }
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) raw.execSQL(setup.getString(i))
        raw.version = version
        return raw
    }

    @Test fun migratesExistingWorkoutsAsExported() = runBlocking {
        val raw = createOldDatabase(1)
        raw.execSQL(
            """INSERT INTO workouts (id, startedAtEpochMs, startedOffsetS, lastSampleAtEpochMs,
                lastSampleOffsetS, status, partial, sampleCount, activeMs, cadenceTotalSpm, cadenceSampleCount)
                VALUES ('old', 100, 0, 200, 0, 'completed', 0, 0, 0, 0, 0)""",
        )
        raw.close()
        database = Room.databaseBuilder(context, WorkoutDatabase::class.java, name)
            .addMigrations(
                WorkoutDatabase.MIGRATION_1_2, WorkoutDatabase.MIGRATION_2_3,
                WorkoutDatabase.MIGRATION_3_4, WorkoutDatabase.MIGRATION_4_5,
                WorkoutDatabase.MIGRATION_5_6, WorkoutDatabase.MIGRATION_6_7,
            ).build()
        assertTrue(database.workouts().workout("old")!!.exported)
        assertTrue(database.workouts().pendingExports().isEmpty())
    }

    @Test fun migrationRemovesGapMarkerWithoutLosingSamples() = runBlocking {
        val raw = createOldDatabase(4)
        raw.execSQL(
            """INSERT INTO workouts (id, startedAtEpochMs, startedOffsetS, lastSampleAtEpochMs,
                lastSampleOffsetS, status, partial, sampleCount, activeMs, cadenceTotalSpm, cadenceSampleCount)
                VALUES ('old', 100, 0, 200, 0, 'completed', 0, 2, 0, 0, 0)""",
        )
        raw.execSQL(
            """INSERT INTO samples (workoutId, sequence, timestampEpochMs, offsetS, sessionState,
                powerW, distanceM, resistanceLevel, elapsedS, caloriesKcal, strokesCount, cadenceSpm,
                paceSPer500M, speedKmh, unvalidatedMetricsJson, heartBeatBpm, gapBefore)
                VALUES ('old', 0, 100, 3600, 2, 100, 20, 3, 10, 4, 5, 6, 7, 8, '{"paused":1}', 120, 1)""",
        )
        raw.execSQL(
            """INSERT INTO samples (workoutId, sequence, timestampEpochMs, offsetS, sessionState,
                resistanceLevel, gapBefore) VALUES ('old', 1, 200, 0, 3, 1, 0)""",
        )
        raw.close()

        database = Room.databaseBuilder(context, WorkoutDatabase::class.java, name)
            .addMigrations(
                WorkoutDatabase.MIGRATION_4_5, WorkoutDatabase.MIGRATION_5_6,
                WorkoutDatabase.MIGRATION_6_7,
            ).build()
        val dao = database.workouts()
        assertEquals(
            listOf(
                WorkoutSample("old", 0, 100, 3600, 2, 100.0, 20.0, 3, 10.0, 4.0, 5.0, 6.0, 7.0, 8.0, 120),
                WorkoutSample("old", 1, 200, 0, 3, resistanceLevel = 1),
            ),
            dao.samples("old"),
        )
        database.openHelper.readableDatabase.query("PRAGMA table_info(samples)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) assertNotEquals("gapBefore", cursor.getString(nameIndex))
        }
        dao.deleteWorkout("old")
        assertTrue(dao.samples("old").isEmpty())
    }

    @Test fun migrationMovesSummaryMetricsAndDropsSampleJsonWithoutLosingData() = runBlocking {
        val raw = createOldDatabase(5)
        raw.execSQL(
            """INSERT INTO workouts (id, startedAtEpochMs, startedOffsetS, lastSampleAtEpochMs,
                lastSampleOffsetS, status, partial, sampleCount, activeMs, cadenceTotalSpm, cadenceSampleCount)
                VALUES ('old', 100, 0, 200, 0, 'completed', 0, 1, 0, 0, 0)""",
        )
        raw.execSQL(
            """INSERT INTO samples (workoutId, sequence, timestampEpochMs, offsetS, sessionState,
                powerW, distanceM, resistanceLevel, unvalidatedMetricsJson)
                VALUES ('old', 0, 200, 0, 4, 123, 80, 1,
                    '{"averageWatts":110,"averagePace":145,"caloriesPerHour":800,"paused":5}')""",
        )
        raw.close()

        database = Room.databaseBuilder(context, WorkoutDatabase::class.java, name)
            .addMigrations(WorkoutDatabase.MIGRATION_5_6, WorkoutDatabase.MIGRATION_6_7).build()
        val dao = database.workouts()
        val workout = requireNotNull(dao.workout("old"))
        assertEquals(110.0, workout.averagePowerW!!, 0.0)
        assertEquals(145.0, workout.rowerAveragePaceSPer500M!!, 0.0)
        assertEquals(800.0, workout.caloriesPerHour!!, 0.0)
        assertEquals(123.0, dao.samples("old").single().powerW!!, 0.0)
        assertEquals(80.0, dao.samples("old").single().distanceM!!, 0.0)
        database.openHelper.readableDatabase.query("PRAGMA table_info(workouts)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            assertTrue(generateSequence { if (cursor.moveToNext()) cursor.getString(nameIndex) else null }
                .any { it == "averagePowerW" })
        }
        database.openHelper.readableDatabase.query("PRAGMA table_info(samples)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) assertNotEquals("unvalidatedMetricsJson", cursor.getString(nameIndex))
        }
    }

    @Test fun migrationAddsAverageHeartRateColumnWithoutChangingExistingWorkouts() = runBlocking {
        val raw = createOldDatabase(6)
        raw.execSQL(
            """INSERT INTO workouts (id, startedAtEpochMs, startedOffsetS, lastSampleAtEpochMs,
                lastSampleOffsetS, status, partial, sampleCount, activeMs, cadenceTotalSpm, cadenceSampleCount)
                VALUES ('old', 100, 0, 200, 0, 'completed', 0, 1, 0, 0, 0)""",
        )
        raw.close()

        database = Room.databaseBuilder(context, WorkoutDatabase::class.java, name)
            .addMigrations(WorkoutDatabase.MIGRATION_6_7).build()
        val workout = requireNotNull(database.workouts().workout("old"))
        assertNull(workout.averageHeartRateBpm)
        database.openHelper.readableDatabase.query("PRAGMA table_info(workouts)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            assertTrue(generateSequence { if (cursor.moveToNext()) cursor.getString(nameIndex) else null }
                .any { it == "averageHeartRateBpm" })
        }
    }

    @Test fun exportsOnlyPendingEligibleWorkoutsAndMarksOnlyAfterSuccess() = runBlocking {
        val dao = database.workouts()
        val completed = Workout(
            "pending", 100, 0, endedAtEpochMs = 200, lastSampleAtEpochMs = 200,
            lastSampleOffsetS = 0, status = "completed", partial = false,
        )
        dao.upsertWorkout(completed)
        dao.upsertWorkout(completed.copy(id = "exported", exported = true))
        dao.upsertWorkout(completed.copy(id = "partial", partial = true))
        dao.upsertWorkout(completed.copy(id = "interrupted", status = "interrupted"))
        dao.upsertWorkout(completed.copy(id = "invalid", endedAtEpochMs = 100))
        assertEquals(listOf("pending"), dao.pendingExports().map { it.id })
        try {
            WorkoutExportWorker.exportPendingWorkout(dao, "pending") { _, _, _ -> error("write failed") }
            fail("Expected export failure")
        } catch (_: IllegalStateException) {
            assertFalse(dao.workout("pending")!!.exported)
        }
        var writes = 0
        assertTrue(WorkoutExportWorker.exportPendingWorkout(dao, "pending") { workout, _, _ ->
            assertEquals("pending", workout.id)
            writes++
            true
        })
        assertTrue(dao.workout("pending")!!.exported)
        assertFalse(WorkoutExportWorker.exportPendingWorkout(dao, "pending") { _, _, _ -> writes++; true })
        assertFalse(WorkoutExportWorker.exportPendingWorkout(dao, "partial") { _, _, _ -> writes++; true })
        assertEquals(1, writes)
    }

    @Test fun historyDeletionCascadesAndProtectsRecordingWorkouts() = runBlocking {
        val dao = database.workouts()
        val active = Workout("active", 100, 0, lastSampleAtEpochMs = 100, lastSampleOffsetS = 0, partial = false)
        val completed = active.copy(id = "completed", status = "completed")
        dao.upsertWorkout(active)
        dao.save(
            completed,
            WorkoutSample("completed", 0, 100, 0, 2, resistanceLevel = 1),
            listOf(Segment("completed", 0, "rowing", 100, 200)),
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
                "pending", 100, 0, endedAtEpochMs = 200, lastSampleAtEpochMs = 200,
                lastSampleOffsetS = 0, status = "completed", partial = false,
            ),
        )
        assertFalse(WorkoutExportWorker.exportPendingWorkout(dao, "pending") { _, _, _ -> false })
        assertFalse(dao.workout("pending")!!.exported)
        assertEquals(listOf("pending"), dao.pendingExports().map { it.id })
    }

    @Test fun enablingExportSchedulesOnlyEligiblePendingWorkouts() = runBlocking {
        val dao = database.workouts()
        val preferences = context.getSharedPreferences("export-persistence-test", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        try {
            val writes = mutableListOf<String>()
            fun settings() = WorkoutExportSettings(
                preferences,
                enqueuePending = {
                    dao.pendingExports().forEach { pending ->
                        WorkoutExportWorker.exportPendingWorkout(dao, pending.id) { workout, _, _ ->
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
                "pending", 100, 0, endedAtEpochMs = 200, lastSampleAtEpochMs = 200,
                lastSampleOffsetS = 0, status = "completed", partial = false,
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
        val recorder = WorkoutRecorder(dao, scope, clock = { now }, monotonicClock = { now }) {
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
            dao, scope, clock = { now }, monotonicClock = { now },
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
            dao, scope, clock = { now }, monotonicClock = { now },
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
            dao, scope, clock = { now }, monotonicClock = { now },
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
        val recorder = WorkoutRecorder(dao, scope, clock = { now }, monotonicClock = { now }) {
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

    @Test fun calculatesAverageSpeedAndPaceFromRowerElapsedTime() = runBlocking {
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
        assertEquals(120.0, workout.averagePaceSPer500M!!, 0.0)
    }

    @Test fun omitsAveragesWhenRecordingStartsMidWorkout() = runBlocking {
        val dao = database.workouts()
        val recorder = WorkoutRecorder(dao, scope)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 100, "distanceM" to 300)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 120, "distanceM" to 500)
        recorder.recordMetrics("sessionState" to 4, "elapsedS" to 120, "distanceM" to 500)
        recorder.recordMetrics("sessionState" to 1)

        waitUntil { dao.workouts().singleOrNull()?.status == "completed" }
        val workout = dao.workouts().single()

        assertTrue(workout.partial)
        assertNull(workout.averageSpeedKmh)
        assertNull(workout.averagePaceSPer500M)
    }

    @Test fun disconnectAndRecoveryPreserveInterruptedWorkouts() = runBlocking {
        val dao = database.workouts()
        val recorder = WorkoutRecorder(dao, scope)
        recorder.recordMetrics("sessionState" to 3, "elapsedS" to 50)
        recorder.disconnect()
        waitUntil { dao.workouts().singleOrNull()?.status == "interrupted" }
        val first = dao.workouts().single()
        assertTrue(first.partial)
        assertNotNull(first.endedAtEpochMs)
        assertEquals("pause", dao.segments(first.id).single().type)
        assertEquals(first.endedAtEpochMs, dao.segments(first.id).single().endedAtEpochMs)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 0)
        waitUntil { dao.workouts().size == 2 }
        scope.cancel()
        dao.recoverInterrupted()
        val recovered = dao.workouts().single { it.id != first.id }
        assertEquals("interrupted", recovered.status)
        assertEquals(recovered.lastSampleAtEpochMs, recovered.endedAtEpochMs)
        assertEquals(1, dao.samples(recovered.id).size)
        assertEquals(recovered.endedAtEpochMs, dao.segments(recovered.id).single().endedAtEpochMs)
    }

    @Test fun resumesConsistentWorkoutWithoutFillingTheGap() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now }, monotonicClock = { now })
        recorder.recordMetrics("sessionState" to 1)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 60, "distanceM" to 100)
        now += 1_000
        recorder.pauseForReconnect()
        now += 5_000
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 66, "distanceM" to 110)
        now += 1_000
        recorder.finish(completed = true)

        val workout = dao.workouts().single()
        assertEquals("completed", workout.status)
        assertEquals(0L, workout.activeMs)
        assertEquals(listOf(100.0, 110.0), dao.samples(workout.id).map { it.distanceM })
        val segments = dao.segments(workout.id)
        assertEquals(2, segments.size)
        assertEquals(5_000L, segments[1].startedAtEpochMs - segments[0].endedAtEpochMs!!)
    }

    @Test fun incompatibleCountersInterruptOldWorkoutOnReconnect() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now }, monotonicClock = { now })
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
        val recorder = WorkoutRecorder(dao, scope, clock = { now }, monotonicClock = { now })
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
        val recorder = WorkoutRecorder(dao, scope, clock = { now }, monotonicClock = { now })
        recorder.recordMetrics("sessionState" to 1)
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 90)
        now += 1_000
        recorder.pauseForReconnect()
        val boundary = now
        now += 5_000
        recorder.finish(completed = true)
        val workout = dao.workouts().single()
        assertEquals("completed", workout.status)
        assertEquals(boundary, workout.endedAtEpochMs)
        assertEquals(boundary, dao.segments(workout.id).single().endedAtEpochMs)
    }

    @Test fun recoveryDuringGapKeepsTheClosedSegmentWithinTheWorkout() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now }, monotonicClock = { now })
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 90)
        now += 1_000
        recorder.pauseForReconnect()
        waitUntil {
            val workout = dao.workouts().singleOrNull()
            workout != null && dao.segments(workout.id).singleOrNull()?.endedAtEpochMs != null
        }
        scope.cancel()
        dao.recoverInterrupted()
        val workout = dao.workouts().single()
        assertEquals("interrupted", workout.status)
        assertEquals(now, workout.endedAtEpochMs)
        assertEquals(now, dao.segments(workout.id).single().endedAtEpochMs)
    }

    @Test fun recordsRepeatedTransitionsAndFinishesWhilePaused() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now }, monotonicClock = { now })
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
        assertEquals(listOf(2_000L, 2_000L, 1_000L, 1_000L), segments.map { it.endedAtEpochMs!! - it.startedAtEpochMs })
        assertEquals(listOf(1_000L, 3_000L, 5_000L, 6_000L), segments.map { it.startedAtEpochMs - 1_700_000_000_000L })
        assertEquals(workout.endedAtEpochMs, segments.last().endedAtEpochMs)
    }

    @Test fun unknownStateDoesNotSplitTheCurrentSegment() = runBlocking {
        val dao = database.workouts()
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(dao, scope, clock = { now }, monotonicClock = { now })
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
        assertEquals(listOf(Segment(workout.id, 0, "rowing", workout.startedAtEpochMs, workout.endedAtEpochMs)), dao.segments(workout.id))
    }

    @Test fun invalidSegmentRollsBackWorkoutAndSample() = runBlocking {
        val dao = database.workouts()
        val workout = Workout("test", 100, 0, lastSampleAtEpochMs = 100, lastSampleOffsetS = 0, partial = false)
        dao.save(workout, null)
        val sample = WorkoutSample(
            workoutId = workout.id, sequence = 0, timestampEpochMs = 101,
            offsetS = 0, sessionState = 2, resistanceLevel = 1,
        )
        try {
            dao.save(workout.copy(sampleCount = 1), sample, listOf(Segment("missing", 0, "rowing", 100)))
            fail("Expected a foreign-key failure")
        } catch (_: android.database.sqlite.SQLiteConstraintException) {
            assertEquals(0, dao.workouts().single().sampleCount)
            assertTrue(dao.samples(workout.id).isEmpty())
            assertTrue(dao.segments(workout.id).isEmpty())
        }
    }

    @Test fun invalidSampleRollsBackWorkoutUpdate() = runBlocking {
        val dao = database.workouts()
        val original = Workout("test", 100, 0, lastSampleAtEpochMs = 100, lastSampleOffsetS = 0, partial = false)
        dao.save(original, null)
        try {
            dao.save(
                original.copy(status = "completed"),
                WorkoutSample(
                    workoutId = "missing",
                    sequence = 0,
                    timestampEpochMs = 100,
                    offsetS = 0,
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
            override suspend fun insertSample(sample: WorkoutSample) = dao.insertSample(sample)
            override suspend fun upsertSegment(segment: Segment) = dao.upsertSegment(segment)
            override fun observeWorkouts() = dao.observeWorkouts()
            override suspend fun workouts() = dao.workouts()
            override suspend fun workout(id: String) = dao.workout(id)
            override suspend fun deleteWorkout(id: String) = dao.deleteWorkout(id)
            override suspend fun deleteHistoryWorkout(id: String) = dao.deleteHistoryWorkout(id)
            override suspend fun pendingExports() = dao.pendingExports()
            override suspend fun markExported(id: String) = dao.markExported(id)
            override suspend fun samples(id: String) = dao.samples(id)
            override suspend fun segments(id: String) = dao.segments(id)
            override suspend fun closeRecoveredSegments() = dao.closeRecoveredSegments()
            override suspend fun markInterrupted() = dao.markInterrupted()
            override suspend fun recoverInterrupted() = dao.recoverInterrupted()
            override suspend fun save(workout: Workout, sample: WorkoutSample?, segments: List<Segment>) {
                if (failWrites) error("Storage unavailable")
                dao.save(workout, sample, segments)
            }
        }
        var now = 1_700_000_000_000L
        val recorder = WorkoutRecorder(failingDao, scope, clock = { now }, monotonicClock = { now })
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 0, "distanceM" to 10)
        waitUntil { dao.workouts().isNotEmpty() }
        now += 1_000
        recorder.pauseForReconnect()
        val workout = dao.workouts().single()
        waitUntil { dao.segments(workout.id).single().endedAtEpochMs != null }
        now += 1_000
        failingDao.failWrites = true
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 70, "distanceM" to 20)
        val message = withTimeout(10_000.milliseconds) { recorder.error.first { it != null } }
        assertTrue(requireNotNull(message).contains("Workout storage failed"))
        failingDao.failWrites = false
        now += 1_000
        recorder.recordMetrics("sessionState" to 2, "elapsedS" to 71, "distanceM" to 21)
        now += 1_000
        recorder.finish(completed = true)
        assertEquals(listOf(10.0, 21.0), dao.samples(workout.id).map { it.distanceM })
        assertEquals(2, dao.segments(workout.id).size)
    }
}
