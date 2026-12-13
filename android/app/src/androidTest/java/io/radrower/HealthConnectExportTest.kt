package io.radrower

import io.radrower.core.bluetooth.SessionState
import io.radrower.core.data.Workout
import io.radrower.core.data.WorkoutSample
import io.radrower.export.ExportWorker
import io.radrower.export.healthconnect.HealthConnectExport
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.SpeedRecord
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

@RunWith(AndroidJUnit4::class)
class HealthConnectExportTest {
    private fun workout(
        status: String = "completed",
        partial: Boolean = false,
        endedAt: Instant? = Instant.ofEpochMilli(1_700_003_600_000),
        distanceM: Double? = 1_234.0,
        caloriesKcal: Double? = 42.0,
    ) = Workout(
        localId = 1L, remoteId = "workout-id",
        startedAt = Instant.ofEpochMilli(1_700_000_000_000),
        endedAt = endedAt,
        status = status,
        partial = partial,
        distanceM = distanceM,
        caloriesKcal = caloriesKcal,
    )

    private var previousSampleState = SessionState.IN_PROGRESS.code

    private fun sample(
        sequence: Int,
        timestampEpochMs: Long,
        sessionState: Int? = null,
        powerW: Number? = null,
        distanceM: Number? = null,
        speedKmh: Number? = null,
        heartBeatBpm: Int? = null,
        workoutId: Long = 1L,
    ): WorkoutSample {
        if (sequence == 0) previousSampleState = SessionState.IN_PROGRESS.code
        sessionState?.let { previousSampleState = it }
        return WorkoutSample(
            workoutId = workoutId,
            sequence = sequence,
            timestamp = Instant.ofEpochMilli(timestampEpochMs),
            sessionState = previousSampleState,
            powerW = powerW?.toDouble(),
            distanceM = distanceM?.toDouble(),
            resistanceLevel = 1,
            speedKmh = speedKmh?.toDouble(),
            heartBeatBpm = heartBeatBpm,
        )
    }

    @Test
    fun exportsRowingSessionAndAvailableActiveCalories() {
        val workout = workout()
        val records = HealthConnectExport.records(workout)

        assertEquals(2, records.size)
        val session = records.filterIsInstance<ExerciseSessionRecord>().single()
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE, session.exerciseType)
        assertEquals("Indoor rowing", session.title)
        assertTrue(session.laps.isEmpty())
        assertEquals(ZoneOffset.UTC, session.startZoneOffset)
        assertEquals(ZoneOffset.UTC, session.endZoneOffset)
        val calories = records.filterIsInstance<ActiveCaloriesBurnedRecord>().single()
        assertEquals(ZoneOffset.UTC, calories.startZoneOffset)
        assertEquals(ZoneOffset.UTC, calories.endZoneOffset)
        assertEquals("radrower:workout-id:exercise", session.metadata.clientRecordId)
        assertEquals(
            "radrower:workout-id:active-calories",
            records.filterIsInstance<ActiveCaloriesBurnedRecord>().single().metadata.clientRecordId,
        )
        assertEquals(
            setOf(
                "android.permission.health.WRITE_EXERCISE",
                "android.permission.health.WRITE_ACTIVE_CALORIES_BURNED",
            ),
            HealthConnectExport.permissionsFor(workout),
        )
    }

    @Test
    fun exportsSampleAccumulatedDistanceAndFlushesAtPauses() {
        val workout = workout(distanceM = 130.0)
        val samples = listOf(
            sample(0, workout.startedAt.toEpochMilli(), sessionState = 2, distanceM = 0),
            sample(1, workout.startedAt.toEpochMilli() + 2_500, distanceM = 70),
            sample(2, workout.startedAt.toEpochMilli() + 3_000, sessionState = 3, distanceM = 0),
            sample(3, workout.startedAt.toEpochMilli() + 4_000, distanceM = 0),
            sample(4, workout.startedAt.toEpochMilli() + 5_000, sessionState = 2, distanceM = 0),
            sample(5, workout.startedAt.toEpochMilli() + 7_000, distanceM = 60),
        )

        val distances = HealthConnectExport.records(workout, samples).filterIsInstance<DistanceRecord>()

        assertEquals(
            listOf(
                workout.startedAt.toEpochMilli() to workout.startedAt.toEpochMilli() + 2_500,
                workout.startedAt.toEpochMilli() + 5_000 to workout.startedAt.toEpochMilli() + 7_000,
            ),
            distances.map { it.startTime.toEpochMilli() to it.endTime.toEpochMilli() },
        )
        assertEquals(listOf(70.0, 60.0), distances.map { it.distance.inMeters })
        assertEquals(130.0, distances.sumOf { it.distance.inMeters }, 1e-9)
        assertEquals("radrower:workout-id:distance", distances.first().metadata.clientRecordId)
        assertEquals(11L, distances.first().metadata.clientRecordVersion)
        assertEquals(ZoneOffset.UTC, distances.first().startZoneOffset)
        assertEquals(ZoneOffset.UTC, distances.last().endZoneOffset)
        assertTrue("android.permission.health.WRITE_DISTANCE" in HealthConnectExport.permissionsFor(workout, samples))
    }

    @Test
    fun exportsPowerHeartRateAndSpeedSamplesWithTheirPermissions() {
        val workout = workout(distanceM = null, caloriesKcal = 0.0)
        val samples = listOf(
            sample(0, workout.startedAt.toEpochMilli(), sessionState = 2, powerW = 100, speedKmh = 18, heartBeatBpm = 120),
            sample(1, workout.startedAt.toEpochMilli() + 1_000, powerW = 150, speedKmh = 21.6, heartBeatBpm = 130),
        )
        val records = HealthConnectExport.records(workout, samples)

        assertEquals(1, records.filterIsInstance<PowerRecord>().size)
        val speed = records.filterIsInstance<SpeedRecord>().single()
        val power = records.filterIsInstance<PowerRecord>().single()
        val heartRate = records.filterIsInstance<androidx.health.connect.client.records.HeartRateRecord>().single()
        assertEquals(listOf(5.0, 6.0), speed.samples.map { it.speed.inMetersPerSecond })
        listOf(
            speed.startZoneOffset to speed.endZoneOffset,
            power.startZoneOffset to power.endZoneOffset,
            heartRate.startZoneOffset to heartRate.endZoneOffset,
        ).forEach { (startOffset, endOffset) ->
            assertEquals(ZoneOffset.UTC, startOffset)
            assertEquals(ZoneOffset.UTC, endOffset)
        }
        assertEquals(
            setOf(
                "android.permission.health.WRITE_EXERCISE",
                "android.permission.health.WRITE_POWER",
                "android.permission.health.WRITE_HEART_RATE",
                "android.permission.health.WRITE_SPEED",
            ),
            HealthConnectExport.permissionsFor(workout, samples),
        )
        assertTrue("android.permission.health.WRITE_SPEED" in HealthConnectExport.allWritePermissions)
    }

    @Test
    fun distanceSummaryWithoutActiveDistanceSamplesDoesNotCreateDistanceRecord() {
        val workout = workout(distanceM = 500.0)
        val samples = listOf(
            sample(0, workout.startedAt.toEpochMilli(), sessionState = 3, distanceM = 500),
            sample(1, workout.startedAt.toEpochMilli() + 1_000, distanceM = 550),
        )

        assertTrue(HealthConnectExport.records(workout, samples).none { it is DistanceRecord })
        assertFalse("android.permission.health.WRITE_DISTANCE" in HealthConnectExport.permissionsFor(workout, samples))
    }

    @Test
    fun omitsUnavailableOrNonpositiveTotalsAndTheirPermissions() {
        listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY).forEach { distance ->
            val workout = workout(distanceM = distance, caloriesKcal = 0.0)
            assertEquals(1, HealthConnectExport.records(workout).size)
            assertEquals(
                setOf("android.permission.health.WRITE_EXERCISE"),
                HealthConnectExport.permissionsFor(workout),
            )
        }
    }

    @Test
    fun writesProductionExportToHealthConnectWhenRequested() {
        assumeTrue(
            InstrumentationRegistry.getArguments().getString("runExportIntegration") == "true",
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE)
        val client = HealthConnectClient.getOrCreate(context)
        val workout = workout(distanceM = 100.0).copy(remoteId = "test-${UUID.randomUUID()}")
        val samples = listOf(
            sample(0, workout.startedAt.toEpochMilli(), sessionState = 2, powerW = 100, distanceM = 0, workoutId = workout.localId),
            sample(1, workout.startedAt.toEpochMilli() + 1_000, powerW = 100, distanceM = 100, workoutId = workout.localId),
        )
        val prefix = "radrower:${workout.remoteId}"
        runBlocking {
            check(client.permissionController.getGrantedPermissions().containsAll(
                HealthConnectExport.permissionsFor(workout, samples),
            ))
            try {
                HealthConnectExport.export(client, workout, samples)
            } finally {
                client.deleteRecords(ExerciseSessionRecord::class, emptyList(), listOf("$prefix:exercise"))
                client.deleteRecords(DistanceRecord::class, emptyList(), listOf("$prefix:distance"))
                client.deleteRecords(ActiveCaloriesBurnedRecord::class, emptyList(), listOf("$prefix:active-calories"))
                client.deleteRecords(PowerRecord::class, emptyList(), listOf("$prefix:power"))
            }
        }
    }

    @Test
    fun backgroundWorkerExportsAndPersistsStatusWhenRequested() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("runBackgroundExportIntegration") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE)
        val client = HealthConnectClient.getOrCreate(context)
        val app = context.applicationContext as RadRowerApplication
        val dao = app.database.workouts()
        val workout = workout(distanceM = null, caloriesKcal = null).copy(localId = dao.nextLocalId(), remoteId = "test-${UUID.randomUUID()}")
        check(client.permissionController.getGrantedPermissions().containsAll(HealthConnectExport.permissionsFor(workout)))
        dao.upsertWorkout(workout)
        try {
            ExportWorker.enqueue(context, workout.localId)
            withTimeout(60_000.milliseconds) {
                while (dao.workout(workout.localId)?.exported != true) delay(100.milliseconds)
            }
        } finally {
            WorkManager.getInstance(context).cancelUniqueWork("workout-export:${workout.localId}").result.get()
            client.deleteRecords(
                ExerciseSessionRecord::class, emptyList(), listOf("radrower:${workout.remoteId}:exercise"),
            )
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM workouts WHERE localId = ?", arrayOf(workout.localId))
        }
    }

    @Test
    fun onlyCompleteNonPartialWorkoutsWithValidTimesCanBeExported() {
        assertTrue(HealthConnectExport.isEligible(workout()))
        assertFalse(HealthConnectExport.isEligible(workout(status = "interrupted")))
        assertFalse(HealthConnectExport.isEligible(workout(partial = true)))
        assertFalse(HealthConnectExport.isEligible(workout(endedAt = null)))
        assertFalse(HealthConnectExport.isEligible(workout(endedAt = Instant.ofEpochMilli(1_700_000_000_000))))
    }
}
