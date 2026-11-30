package io.radrower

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
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject

@Entity(tableName = "workouts")
internal data class Workout(
    @PrimaryKey val id: String,
    val startedAtEpochMs: Long,
    val startedOffsetS: Int,
    val endedAtEpochMs: Long? = null,
    val endedOffsetS: Int? = null,
    val lastSampleAtEpochMs: Long,
    val lastSampleOffsetS: Int,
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
    val timestampEpochMs: Long,
    val offsetS: Int,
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
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long? = null,
)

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
            COALESCE((SELECT MAX(endedAtEpochMs) FROM segments WHERE segments.workoutId = workouts.id), lastSampleAtEpochMs)),
            endedOffsetS = lastSampleOffsetS
        WHERE status = 'recording'
    """)
    abstract suspend fun markInterrupted()

    @Transaction
    open suspend fun recoverInterrupted() {
        closeRecoveredSegments()
        markInterrupted()
    }
}

@Database(entities = [Workout::class, WorkoutSample::class, Segment::class], version = 7, exportSchema = true)
internal abstract class WorkoutDatabase : RoomDatabase() {
    abstract fun workouts(): WorkoutDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE workouts ADD COLUMN exported INTEGER NOT NULL DEFAULT 1")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE samples ADD COLUMN heartBeatBpm INTEGER")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE samples ADD COLUMN gapBefore INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE samples_new (
                        workoutId TEXT NOT NULL, sequence INTEGER NOT NULL,
                        timestampEpochMs INTEGER NOT NULL, offsetS INTEGER NOT NULL,
                        sessionState INTEGER NOT NULL, powerW REAL, distanceM REAL,
                        resistanceLevel INTEGER NOT NULL, elapsedS REAL, caloriesKcal REAL,
                        strokesCount REAL, cadenceSpm REAL, paceSPer500M REAL, speedKmh REAL,
                        unvalidatedMetricsJson TEXT, heartBeatBpm INTEGER,
                        PRIMARY KEY(workoutId, sequence),
                        FOREIGN KEY(workoutId) REFERENCES workouts(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("""
                    INSERT INTO samples_new (
                        workoutId, sequence, timestampEpochMs, offsetS, sessionState, powerW,
                        distanceM, resistanceLevel, elapsedS, caloriesKcal, strokesCount,
                        cadenceSpm, paceSPer500M, speedKmh, unvalidatedMetricsJson, heartBeatBpm
                    )
                    SELECT workoutId, sequence, timestampEpochMs, offsetS, sessionState, powerW,
                        distanceM, resistanceLevel, elapsedS, caloriesKcal, strokesCount,
                        cadenceSpm, paceSPer500M, speedKmh, unvalidatedMetricsJson, heartBeatBpm
                    FROM samples
                """)
                db.execSQL("DROP TABLE samples")
                db.execSQL("ALTER TABLE samples_new RENAME TO samples")
                db.execSQL("CREATE INDEX index_samples_workoutId ON samples(workoutId)")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE workouts ADD COLUMN averagePowerW REAL")
                db.execSQL("ALTER TABLE workouts ADD COLUMN rowerAveragePaceSPer500M REAL")
                db.execSQL("ALTER TABLE workouts ADD COLUMN caloriesPerHour REAL")

                val metricsByWorkout = mutableMapOf<String, MutableMap<String, Double>>()
                db.query("""
                    SELECT workoutId, unvalidatedMetricsJson FROM samples
                    WHERE unvalidatedMetricsJson IS NOT NULL ORDER BY workoutId, sequence
                """).use { cursor ->
                    while (cursor.moveToNext()) {
                        val workoutId = cursor.getString(0)
                        val metrics = JSONObject(cursor.getString(1))
                        val summary = metricsByWorkout.getOrPut(workoutId) { mutableMapOf() }
                        listOf(
                            "averageWatts" to "averagePowerW",
                            "averagePace" to "rowerAveragePaceSPer500M",
                            "caloriesPerHour" to "caloriesPerHour",
                        ).forEach { (key, column) ->
                            if (metrics.has(key) && !metrics.isNull(key)) {
                                val value = (metrics.get(key) as? Number)?.toDouble()
                                    ?: error("Invalid legacy workout metric: $key")
                                require(value.isFinite()) { "Invalid legacy workout metric: $key" }
                                summary[column] = value
                            }
                        }
                    }
                }
                metricsByWorkout.forEach { (workoutId, metrics) ->
                    db.execSQL(
                        """UPDATE workouts SET
                            averagePowerW = ?,
                            rowerAveragePaceSPer500M = ?,
                            caloriesPerHour = ?
                            WHERE id = ?""",
                        arrayOf<Any?>(
                            metrics["averagePowerW"], metrics["rowerAveragePaceSPer500M"],
                            metrics["caloriesPerHour"], workoutId,
                        ),
                    )
                }

                db.execSQL("""
                    CREATE TABLE samples_new (
                        workoutId TEXT NOT NULL, sequence INTEGER NOT NULL,
                        timestampEpochMs INTEGER NOT NULL, offsetS INTEGER NOT NULL,
                        sessionState INTEGER NOT NULL, powerW REAL, distanceM REAL,
                        resistanceLevel INTEGER NOT NULL, elapsedS REAL, caloriesKcal REAL,
                        strokesCount REAL, cadenceSpm REAL, paceSPer500M REAL, speedKmh REAL,
                        heartBeatBpm INTEGER,
                        PRIMARY KEY(workoutId, sequence),
                        FOREIGN KEY(workoutId) REFERENCES workouts(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """)
                db.execSQL("""
                    INSERT INTO samples_new (
                        workoutId, sequence, timestampEpochMs, offsetS, sessionState, powerW,
                        distanceM, resistanceLevel, elapsedS, caloriesKcal, strokesCount,
                        cadenceSpm, paceSPer500M, speedKmh, heartBeatBpm
                    )
                    SELECT workoutId, sequence, timestampEpochMs, offsetS, sessionState, powerW,
                        distanceM, resistanceLevel, elapsedS, caloriesKcal, strokesCount,
                        cadenceSpm, paceSPer500M, speedKmh, heartBeatBpm
                    FROM samples
                """)
                db.execSQL("DROP TABLE samples")
                db.execSQL("ALTER TABLE samples_new RENAME TO samples")
                db.execSQL("CREATE INDEX index_samples_workoutId ON samples(workoutId)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE workouts ADD COLUMN averageHeartRateBpm INTEGER")
            }
        }

        fun create(context: Context): WorkoutDatabase =
            Room.databaseBuilder(context.applicationContext, WorkoutDatabase::class.java, "workouts.db")
                .addMigrations(
                    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
                    MIGRATION_5_6, MIGRATION_6_7,
                )
                .build()
    }
}
