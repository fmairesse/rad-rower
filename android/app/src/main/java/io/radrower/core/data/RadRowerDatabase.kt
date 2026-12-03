package io.radrower.core.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import java.time.Instant
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "workouts")
internal data class Workout(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "startedAtEpochMs") val startedAt: Instant,
    @ColumnInfo(name = "endedAtEpochMs") val endedAt: Instant? = null,
    @ColumnInfo(name = "lastSampleAtEpochMs") val lastSampleAt: Instant,
    val status: String = "recording",
    val partial: Boolean,
    val sampleCount: Int = 0,
    val activeMs: Long = 0,
    val distanceM: Double? = null,
    val caloriesKcal: Double? = null,
    val strokesCount: Double? = null,
    val elapsedS: Double? = null,
    val cadenceTotalSpm: Double = 0.0,
    val cadenceSampleCount: Int = 0,
    val averageCadenceSpm: Double? = null,
    val averagePowerW: Double? = null,
    val rowerAveragePaceSPer500M: Double? = null,
    val caloriesPerHour: Double? = null,
    val averageHeartRateBpm: Int? = null,
    val averageSpeedKmh: Double? = null,
    val averagePaceSPer500M: Double? = null,
    @ColumnInfo(defaultValue = "1") val exported: Boolean = false,
)

internal data class WorkoutSummary(
    val workoutCount: Int,
    val distanceM: Double,
    val workoutDurationS: Double,
    @ColumnInfo(name = "firstWorkoutAtEpochMs") val firstWorkoutAt: Instant?,
)

@Entity(
    tableName = "samples",
    primaryKeys = ["workoutId", "sequence"],
    foreignKeys = [ForeignKey(
        entity = Workout::class,
        parentColumns = ["id"],
        childColumns = ["workoutId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("workoutId")],
)
internal data class WorkoutSample(
    val workoutId: String,
    val sequence: Int,
    @ColumnInfo(name = "timestampEpochMs") val timestamp: Instant,
    val sessionState: Int,
    val powerW: Double? = null,
    val distanceM: Double? = null,
    val resistanceLevel: Int,
    val elapsedS: Double? = null,
    val caloriesKcal: Double? = null,
    val strokesCount: Double? = null,
    val cadenceSpm: Double? = null,
    val paceSPer500M: Double? = null,
    val speedKmh: Double? = null,
    val heartBeatBpm: Int? = null,
)

@Entity(
    tableName = "segments",
    primaryKeys = ["workoutId", "sequence"],
    foreignKeys = [ForeignKey(
        entity = Workout::class,
        parentColumns = ["id"],
        childColumns = ["workoutId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("workoutId")],
)
internal data class Segment(
    val workoutId: String,
    val sequence: Int,
    val type: String,
    @ColumnInfo(name = "startedAtEpochMs") val startedAt: Instant,
    @ColumnInfo(name = "endedAtEpochMs") val endedAt: Instant? = null,
)

internal class InstantConverters {
    @TypeConverter
    fun fromEpochMillis(value: Long?): Instant? = value?.let(Instant::ofEpochMilli)

    @TypeConverter
    fun toEpochMillis(value: Instant?): Long? {
        require(value == null || value.nano % 1_000_000 == 0) { "Instant must have millisecond precision." }
        return value?.toEpochMilli()
    }
}

@Dao
internal abstract class WorkoutDao {
    @Upsert
    abstract suspend fun upsertWorkout(workout: Workout)

    @Insert
    abstract suspend fun insertSample(sample: WorkoutSample)

    @Upsert
    abstract suspend fun upsertSegment(segment: Segment)

    @Transaction
    open suspend fun save(workout: Workout, sample: WorkoutSample?, segments: List<Segment> = emptyList()) {
        upsertWorkout(workout)
        if (sample != null) insertSample(sample)
        segments.forEach { upsertSegment(it) }
    }

    @Query("SELECT * FROM workouts ORDER BY startedAtEpochMs DESC")
    abstract fun observeWorkouts(): Flow<List<Workout>>

    @Query("""
        SELECT COUNT(*) AS workoutCount,
            COALESCE(SUM(MAX(0, distanceM)), 0.0) AS distanceM,
            COALESCE(SUM(MAX(0, elapsedS)), 0.0) AS workoutDurationS,
            MIN(startedAtEpochMs) AS firstWorkoutAtEpochMs
        FROM workouts WHERE status = 'completed'
    """)
    abstract fun observeSummary(): Flow<WorkoutSummary>

    @Query("SELECT * FROM workouts ORDER BY startedAtEpochMs DESC")
    abstract suspend fun workouts(): List<Workout>

    @Query("SELECT * FROM workouts WHERE id = :id")
    abstract suspend fun workout(id: String): Workout?

    @Query("DELETE FROM workouts WHERE id = :id")
    abstract suspend fun deleteWorkout(id: String): Int

    @Query("DELETE FROM workouts WHERE id = :id AND status != 'recording'")
    abstract suspend fun deleteHistoryWorkout(id: String): Int

    @Query("""
        SELECT * FROM workouts WHERE exported = 0 AND status = 'completed' AND partial = 0
        AND endedAtEpochMs > startedAtEpochMs
    """)
    abstract suspend fun pendingExports(): List<Workout>

    @Query("UPDATE workouts SET exported = 1 WHERE id = :id")
    abstract suspend fun markExported(id: String)

    @Query("SELECT * FROM samples WHERE workoutId = :id ORDER BY sequence")
    abstract suspend fun samples(id: String): List<WorkoutSample>

    @Query("SELECT * FROM segments WHERE workoutId = :id ORDER BY sequence")
    abstract suspend fun segments(id: String): List<Segment>

    @Query("""
        UPDATE segments SET endedAtEpochMs = (
            SELECT lastSampleAtEpochMs FROM workouts WHERE workouts.id = segments.workoutId
        )
        WHERE endedAtEpochMs IS NULL AND workoutId IN (SELECT id FROM workouts WHERE status = 'recording')
    """)
    abstract suspend fun closeRecoveredSegments()

    @Query("""
        UPDATE workouts SET status = 'interrupted', endedAtEpochMs = MAX(lastSampleAtEpochMs,
            COALESCE((SELECT MAX(endedAtEpochMs) FROM segments WHERE segments.workoutId = workouts.id), lastSampleAtEpochMs))
        WHERE status = 'recording'
    """)
    abstract suspend fun markInterrupted()

    @Transaction
    open suspend fun recoverInterrupted() {
        closeRecoveredSegments()
        markInterrupted()
    }
}

@Database(entities = [Workout::class, WorkoutSample::class, Segment::class], version = 1, exportSchema = true)
@TypeConverters(InstantConverters::class)
internal abstract class RadRowerDatabase : RoomDatabase() {
    abstract fun workouts(): WorkoutDao

    companion object {
        fun create(context: Context): RadRowerDatabase =
            Room.databaseBuilder(context.applicationContext, RadRowerDatabase::class.java, "workouts.db")
                .build()
    }
}
