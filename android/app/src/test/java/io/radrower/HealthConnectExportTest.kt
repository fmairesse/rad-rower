package io.radrower

import io.radrower.core.bluetooth.SessionState
import io.radrower.core.data.Segment
import io.radrower.core.data.Workout
import io.radrower.core.data.WorkoutSample
import io.radrower.export.healthconnect.HealthConnectExport
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.SpeedRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.DateFormat
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date
import java.util.TimeZone

class HealthConnectExportTest {
    private val start = 1_700_000_000_000L

    private fun workout(distanceM: Double? = 1_234.0) = Workout(
        id = "workout",
        startedAt = instant(0),
        endedAt = instant(10_000),
        lastSampleAt = instant(10_000),
        status = "completed",
        partial = false,
        distanceM = distanceM,
        caloriesKcal = 12.5,
    )

    private fun instant(elapsedMs: Long) = Instant.ofEpochMilli(start + elapsedMs)

    private fun sample(
        sequence: Int,
        elapsedMs: Long,
        distanceM: Double? = null,
        sessionState: Int = SessionState.IN_PROGRESS.code,
        powerW: Double? = null,
        speedKmh: Double? = null,
        heartBeatBpm: Int? = null,
        id: String = "workout",
    ) = WorkoutSample(
        workoutId = id,
        sequence = sequence,
        timestamp = instant(elapsedMs),
        sessionState = sessionState,
        powerW = powerW,
        resistanceLevel = 1,
        distanceM = distanceM,
        speedKmh = speedKmh,
        heartBeatBpm = heartBeatBpm,
    )

    @Test
    fun exportsSessionActiveCaloriesAndMetricSamples() {
        val workout = workout(distanceM = null)
        val samples = listOf(
            sample(0, 0, powerW = 100.0, speedKmh = 18.0, heartBeatBpm = 120),
            sample(1, 1_000, powerW = 150.0, speedKmh = 21.6, heartBeatBpm = 0),
            sample(2, 2_000, heartBeatBpm = 125),
        )

        val records = HealthConnectExport.records(workout, samples)

        val session = records.filterIsInstance<ExerciseSessionRecord>().single()
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE, session.exerciseType)
        assertEquals("Indoor rowing", session.title)
        assertEquals(Instant.ofEpochMilli(start), session.startTime)
        assertEquals(Instant.ofEpochMilli(start + 10_000), session.endTime)
        assertEquals(ZoneOffset.UTC, session.startZoneOffset)
        assertEquals(ZoneOffset.UTC, session.endZoneOffset)
        assertEquals("radrower:workout:exercise", session.metadata.clientRecordId)
        assertEquals(4L, session.metadata.clientRecordVersion)
        assertTrue(session.laps.isEmpty())

        val activeCalories = records.filterIsInstance<ActiveCaloriesBurnedRecord>().single()
        assertEquals(12.5, activeCalories.energy.inKilocalories, 0.0)
        assertEquals(ZoneOffset.UTC, activeCalories.startZoneOffset)
        assertEquals(ZoneOffset.UTC, activeCalories.endZoneOffset)
        assertEquals("radrower:workout:active-calories", activeCalories.metadata.clientRecordId)

        val power = records.filterIsInstance<PowerRecord>().single()
        val heartRate = records.filterIsInstance<HeartRateRecord>().single()
        val speed = records.filterIsInstance<SpeedRecord>().single()
        assertEquals(ZoneOffset.UTC, power.startZoneOffset)
        assertEquals(ZoneOffset.UTC, power.endZoneOffset)
        assertEquals(ZoneOffset.UTC, heartRate.startZoneOffset)
        assertEquals(ZoneOffset.UTC, heartRate.endZoneOffset)
        assertEquals(ZoneOffset.UTC, speed.startZoneOffset)
        assertEquals(ZoneOffset.UTC, speed.endZoneOffset)
        assertEquals(listOf(120L, 125L), heartRate.samples.map { it.beatsPerMinute })
        assertEquals(listOf(start, start + 1_000), power.samples.map { it.time.toEpochMilli() })
        assertEquals(listOf(start, start + 1_000), speed.samples.map { it.time.toEpochMilli() })
        assertEquals(listOf(5.0, 6.0), speed.samples.map { it.speed.inMetersPerSecond })
        assertEquals("radrower:workout:speed", speed.metadata.clientRecordId)
        assertEquals(
            setOf(
                "android.permission.health.WRITE_EXERCISE",
                "android.permission.health.WRITE_ACTIVE_CALORIES_BURNED",
                "android.permission.health.WRITE_POWER",
                "android.permission.health.WRITE_HEART_RATE",
                "android.permission.health.WRITE_SPEED",
            ),
            HealthConnectExport.permissionsFor(workout, samples),
        )
        assertEquals(
            setOf(
                "android.permission.health.WRITE_EXERCISE",
                "android.permission.health.WRITE_DISTANCE",
                "android.permission.health.WRITE_ACTIVE_CALORIES_BURNED",
                "android.permission.health.WRITE_POWER",
                "android.permission.health.WRITE_HEART_RATE",
                "android.permission.health.WRITE_SPEED",
            ),
            HealthConnectExport.allWritePermissions,
        )
    }

    @Test
    fun healthConnectKeepsTheSameUtcInstantWhenTheDisplayTimezoneChanges() {
        val previousTimeZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("GMT-07:00"))
            val workout = workout(distanceM = null)
            val records = HealthConnectExport.records(
                workout,
                listOf(sample(0, 0, powerW = 100.0)),
            )
            val session = records.filterIsInstance<ExerciseSessionRecord>().single()
            val power = records.filterIsInstance<PowerRecord>().single()
            val localDate = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date.from(workout.startedAt))
            val utcDate = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date.from(workout.startedAt))

            assertNotEquals(localDate, utcDate)
            assertEquals(Instant.ofEpochMilli(start), session.startTime)
            assertEquals(Instant.ofEpochMilli(start), power.samples.single().time)
            assertEquals(ZoneOffset.UTC, session.startZoneOffset)
            assertEquals(ZoneOffset.UTC, session.endZoneOffset)
            assertEquals(ZoneOffset.UTC, power.startZoneOffset)
            assertEquals(ZoneOffset.UTC, power.endZoneOffset)
        } finally {
            TimeZone.setDefault(previousTimeZone)
        }
    }

    @Test
    fun exportsOnlyFiniteNonnegativeSpeedSamplesDuringThisWorkoutWhileActive() {
        val workout = workout(distanceM = null).copy(caloriesKcal = null)
        val samples = listOf(
            sample(0, 0, speedKmh = 18.0),
            sample(1, 1_000, speedKmh = 21.6),
            sample(2, 2_000, speedKmh = 30.0, sessionState = SessionState.PAUSED.code),
            sample(8, 2_500, speedKmh = 30.0, sessionState = SessionState.UNKNOWN.code),
            sample(3, -1, speedKmh = 25.2),
            sample(4, 10_001, speedKmh = 25.2),
            sample(5, 3_000, speedKmh = Double.NaN),
            sample(6, 4_000, speedKmh = -1.0),
            sample(7, 5_000, speedKmh = 72.0, id = "other"),
        )

        val records = HealthConnectExport.records(workout, samples)

        val speed = records.filterIsInstance<SpeedRecord>().single()
        assertEquals(listOf(start, start + 1_000), speed.samples.map { it.time.toEpochMilli() })
        assertEquals(listOf(5.0, 6.0), speed.samples.map { it.speed.inMetersPerSecond })
        assertEquals(
            setOf("android.permission.health.WRITE_EXERCISE", "android.permission.health.WRITE_SPEED"),
            HealthConnectExport.permissionsFor(workout, samples),
        )
    }

    @Test
    fun emitsObservedDistanceAfterTheThresholdAndSampleGate() {
        val samples = listOf(
            sample(0, 0, distanceM = 0.0),
            sample(1, 1_000, distanceM = 60.0),
            sample(2, 2_000, distanceM = 63.0),
        )

        val distances = HealthConnectExport.records(workout(), samples).filterIsInstance<DistanceRecord>()

        assertEquals(listOf(start to start + 2_000), distances.map {
            it.startTime.toEpochMilli() to it.endTime.toEpochMilli()
        })
        assertEquals(listOf(63.0), distances.map { it.distance.inMeters })
        assertEquals(ZoneOffset.UTC, distances.single().startZoneOffset)
        assertEquals(ZoneOffset.UTC, distances.single().endZoneOffset)
        assertEquals("radrower:workout:distance", distances.first().metadata.clientRecordId)
        assertTrue(distances.all { it.metadata.clientRecordVersion == 11L })
    }

    @Test
    fun usesStrictlyGreaterThanFiftyMetersAndResetsTheSampleWindowAfterEmission() {
        val samples = listOf(
            sample(0, 0, distanceM = 0.0),
            sample(1, 1_000, distanceM = 25.0),
            sample(2, 2_000, distanceM = 50.0),
            sample(3, 3_000, distanceM = 51.0),
            sample(4, 4_000, distanceM = 71.0),
            sample(5, 5_000, distanceM = 91.0),
            sample(6, 6_000, distanceM = 111.0),
        )

        val distances = HealthConnectExport.records(workout(), samples).filterIsInstance<DistanceRecord>()

        assertEquals(
            listOf(
                start to start + 3_000,
                start + 3_000 to start + 6_000,
            ),
            distances.map { it.startTime.toEpochMilli() to it.endTime.toEpochMilli() },
        )
        assertEquals(listOf(51.0, 60.0), distances.map { it.distance.inMeters })
        assertEquals("radrower:workout:distance:1", distances.last().metadata.clientRecordId)
    }

    @Test
    fun excludesPausesAndCounterResetsFromDistanceWindows() {
        val samples = listOf(
            sample(0, 0, distanceM = 0.0),
            sample(1, 2_000, distanceM = 20.0),
            sample(2, 3_000, distanceM = 0.0, sessionState = SessionState.PAUSED.code),
            sample(3, 4_000, distanceM = 0.0),
            sample(4, 5_000, distanceM = 0.0, sessionState = SessionState.IN_PROGRESS.code),
            sample(5, 7_000, distanceM = 30.0),
        )

        val distances = HealthConnectExport.records(workout(), samples).filterIsInstance<DistanceRecord>()

        assertEquals(listOf(20.0, 30.0), distances.map { it.distance.inMeters })
        assertEquals(
            listOf(
                start to start + 2_000,
                start + 4_000 to start + 7_000,
            ),
            distances.map { it.startTime.toEpochMilli() to it.endTime.toEpochMilli() },
        )
    }

    @Test
    fun exportsWholeObservedDistanceAcrossConnectionGaps() {
        val samples = listOf(
            sample(0, 0, distanceM = 0.0),
            sample(1, 1_000, distanceM = 10.0),
            sample(2, 5_000, distanceM = 50.0),
            sample(3, 6_000, distanceM = 60.0),
        )
        val distances = HealthConnectExport.records(workout(), samples).filterIsInstance<DistanceRecord>()
        assertEquals(
            listOf(start to start + 6_000),
            distances.map { it.startTime.toEpochMilli() to it.endTime.toEpochMilli() },
        )
        assertEquals(listOf(60.0), distances.map { it.distance.inMeters })
    }

    @Test
    fun requiresDistancePermissionWhenOnlyIntervalCrossesGap() {
        val samples = listOf(
            sample(0, 0, distanceM = 0.0),
            sample(1, 5_000, distanceM = 10.0),
        )

        assertEquals(10.0, HealthConnectExport.records(workout(), samples)
            .filterIsInstance<DistanceRecord>().sumOf { it.distance.inMeters }, 1e-9)
        assertTrue("android.permission.health.WRITE_DISTANCE" in HealthConnectExport.permissionsFor(workout(), samples))
    }

    @Test
    fun requiresActiveDistanceSamplesRatherThanSummaryOnly() {
        val workout = workout(distanceM = 1_234.0)

        assertTrue(HealthConnectExport.records(workout).none { it is DistanceRecord })
        assertTrue(
            "android.permission.health.WRITE_DISTANCE" !in HealthConnectExport.permissionsFor(workout),
        )
    }

    @Test
    fun omitsZeroDurationSegmentsButRejectsInvalidSegments() {
        val workout = Workout(
            id = "test",
            startedAt = Instant.ofEpochMilli(100),
            endedAt = Instant.ofEpochMilli(300),
            lastSampleAt = Instant.ofEpochMilli(300),
            status = "completed",
            partial = false,
        )
        val session = HealthConnectExport.records(
            workout,
            segments = listOf(
                Segment("test", 0, "rowing", Instant.ofEpochMilli(100), Instant.ofEpochMilli(200)),
                Segment("test", 1, "pause", Instant.ofEpochMilli(200), Instant.ofEpochMilli(200)),
                Segment("test", 2, "rowing", Instant.ofEpochMilli(200), Instant.ofEpochMilli(300)),
            ),
        ).filterIsInstance<ExerciseSessionRecord>().single()
        assertEquals(2, session.segments.size)
        listOf(
            Segment("other", 0, "rowing", Instant.ofEpochMilli(100), Instant.ofEpochMilli(200)),
            Segment("test", 0, "rowing", Instant.ofEpochMilli(100), null),
            Segment("test", 0, "rowing", Instant.ofEpochMilli(99), Instant.ofEpochMilli(200)),
            Segment("test", 0, "rowing", Instant.ofEpochMilli(200), Instant.ofEpochMilli(301)),
            Segment("test", 0, "unknown", Instant.ofEpochMilli(100), Instant.ofEpochMilli(200)),
        ).forEach { segment ->
            try {
                HealthConnectExport.records(workout, segments = listOf(segment))
                org.junit.Assert.fail("Expected invalid segment to be rejected: $segment")
            } catch (_: IllegalArgumentException) {
            } catch (_: IllegalStateException) {
            }
        }
    }
}
