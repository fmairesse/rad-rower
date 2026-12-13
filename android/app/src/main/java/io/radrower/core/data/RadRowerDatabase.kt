package io.radrower.core.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.Instant
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "workouts", indices = [Index("remoteId", unique = true)])
internal data class Workout(
    @PrimaryKey val localId: Long,
    /** Stable identifier shared with remote systems such as Health Connect. */
    val remoteId: String,
    @ColumnInfo(name = "startedAtEpochMs") val startedAt: Instant,
    @ColumnInfo(name = "endedAtEpochMs") val endedAt: Instant? = null,
    val status: String = "recording",
    val partial: Boolean,
    val sampleCount: Int = 0,
    val distanceM: Double? = null,
    val caloriesKcal: Double? = null,
    val strokesCount: Double? = null,
    val elapsedS: Double? = null,
    val averageCadenceSpm: Double? = null,
    val averagePowerW: Double? = null,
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
        parentColumns = ["localId"],
        childColumns = ["workoutId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal data class WorkoutSample(
    val workoutId: Long,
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
        parentColumns = ["localId"],
        childColumns = ["workoutId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("workoutId")],
)
internal data class Segment(
    val workoutId: Long,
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

    /** Inserts a sample, or replaces the stored one with the same workout and sequence. */
    @Upsert
    abstract suspend fun upsertSample(sample: WorkoutSample)

    @Upsert
    abstract suspend fun upsertSegment(segment: Segment)

    @Transaction
    open suspend fun save(workout: Workout, sample: WorkoutSample?, segments: List<Segment> = emptyList()) {
        upsertWorkout(workout)
        if (sample != null) upsertSample(sample)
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

    @Query("SELECT COALESCE(MAX(localId), 0) + 1 FROM workouts")
    abstract suspend fun nextLocalId(): Long

    @Query("SELECT * FROM workouts WHERE localId = :id")
    abstract suspend fun workout(id: Long): Workout?

    @Query("DELETE FROM workouts WHERE localId = :id")
    abstract suspend fun deleteWorkout(id: Long): Int

    @Query("DELETE FROM workouts WHERE localId = :id AND status != 'recording'")
    abstract suspend fun deleteHistoryWorkout(id: Long): Int

    @Query("""
        SELECT * FROM workouts WHERE exported = 0 AND status = 'completed' AND partial = 0
        AND endedAtEpochMs > startedAtEpochMs
    """)
    abstract suspend fun pendingExports(): List<Workout>

    @Query("UPDATE workouts SET exported = 1 WHERE localId = :id")
    abstract suspend fun markExported(id: Long)

    @Query("SELECT * FROM samples WHERE workoutId = :id ORDER BY sequence")
    abstract suspend fun samples(id: Long): List<WorkoutSample>

    @Query("SELECT * FROM segments WHERE workoutId = :id ORDER BY sequence")
    abstract suspend fun segments(id: Long): List<Segment>

    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM workouts
            WHERE status = 'recording'
            AND NOT EXISTS (SELECT 1 FROM samples WHERE samples.workoutId = workouts.localId)
        )
    """)
    abstract suspend fun hasRecordingWithoutSamples(): Boolean

    @Query("""
        UPDATE segments SET endedAtEpochMs = (
            SELECT MAX(timestampEpochMs) FROM samples WHERE samples.workoutId = segments.workoutId
        )
        WHERE endedAtEpochMs IS NULL AND workoutId IN (SELECT localId FROM workouts WHERE status = 'recording')
    """)
    abstract suspend fun closeRecoveredSegments()

    @Query("""
        UPDATE workouts SET status = 'interrupted', endedAtEpochMs = MAX(
            (SELECT MAX(timestampEpochMs) FROM samples WHERE samples.workoutId = workouts.localId),
            COALESCE(
                (SELECT MAX(endedAtEpochMs) FROM segments WHERE segments.workoutId = workouts.localId),
                (SELECT MAX(timestampEpochMs) FROM samples WHERE samples.workoutId = workouts.localId)
            )
        )
        WHERE status = 'recording'
    """)
    abstract suspend fun markInterrupted()

    @Transaction
    open suspend fun recoverInterrupted() {
        check(!hasRecordingWithoutSamples()) { "Cannot recover a recording workout without samples." }
        closeRecoveredSegments()
        markInterrupted()
    }
}

internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val identity = db.query("SELECT identity_hash FROM room_master_table WHERE id = 42").use {
            check(it.moveToFirst()) { "Missing Room v1 schema identity." }
            it.getString(0)
        }
        when (identity) {
            "8602a96713910adee4cd382339b52784" -> return
            "c1105f1df2c08544bcbe1463e0b7167e" -> Unit
            else -> error("Unsupported Room v1 schema identity: $identity")
        }
        db.query("PRAGMA foreign_key_check").use {
            check(!it.moveToFirst()) { "Cannot migrate a database with foreign-key violations." }
        }
        db.execSQL("CREATE TEMP TABLE `migration_samples` AS SELECT * FROM `samples`")
        db.execSQL("CREATE TEMP TABLE `migration_segments` AS SELECT * FROM `segments`")
        db.execSQL("DROP TABLE `samples`")
        db.execSQL("DROP TABLE `segments`")
        db.execSQL("""
            CREATE TABLE `workouts_v2` (
                `id` TEXT NOT NULL, `startedAtEpochMs` INTEGER NOT NULL, `endedAtEpochMs` INTEGER,
                `status` TEXT NOT NULL, `partial` INTEGER NOT NULL, `sampleCount` INTEGER NOT NULL,
                `distanceM` REAL, `caloriesKcal` REAL, `strokesCount` REAL, `elapsedS` REAL,
                `averageCadenceSpm` REAL, `averagePowerW` REAL, `caloriesPerHour` REAL,
                `averageHeartRateBpm` INTEGER, `averageSpeedKmh` REAL, `averagePaceSPer500M` REAL,
                `exported` INTEGER NOT NULL DEFAULT 1, PRIMARY KEY(`id`)
            )
        """.trimIndent())
        db.execSQL("""
            INSERT INTO `workouts_v2` (
                `id`, `startedAtEpochMs`, `endedAtEpochMs`, `status`, `partial`, `sampleCount`,
                `distanceM`, `caloriesKcal`, `strokesCount`, `elapsedS`, `averageCadenceSpm`,
                `averagePowerW`, `caloriesPerHour`, `averageHeartRateBpm`, `averageSpeedKmh`,
                `averagePaceSPer500M`, `exported`
            )
            SELECT `id`, `startedAtEpochMs`, `endedAtEpochMs`, `status`, `partial`, `sampleCount`,
                `distanceM`, `caloriesKcal`, `strokesCount`, `elapsedS`, `averageCadenceSpm`,
                `averagePowerW`, `caloriesPerHour`, `averageHeartRateBpm`, `averageSpeedKmh`,
                `rowerAveragePaceSPer500M`, `exported`
            FROM `workouts`
        """.trimIndent())
        db.execSQL("DROP TABLE `workouts`")
        db.execSQL("ALTER TABLE `workouts_v2` RENAME TO `workouts`")
        db.execSQL("""
            CREATE TABLE `samples` (
                `workoutId` TEXT NOT NULL, `sequence` INTEGER NOT NULL, `timestampEpochMs` INTEGER NOT NULL,
                `sessionState` INTEGER NOT NULL, `powerW` REAL, `distanceM` REAL, `resistanceLevel` INTEGER NOT NULL,
                `elapsedS` REAL, `caloriesKcal` REAL, `strokesCount` REAL, `cadenceSpm` REAL,
                `paceSPer500M` REAL, `speedKmh` REAL, `heartBeatBpm` INTEGER,
                PRIMARY KEY(`workoutId`, `sequence`),
                FOREIGN KEY(`workoutId`) REFERENCES `workouts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX `index_samples_workoutId` ON `samples` (`workoutId`)")
        db.execSQL("""
            INSERT INTO `samples` (
                `workoutId`, `sequence`, `timestampEpochMs`, `sessionState`, `powerW`, `distanceM`,
                `resistanceLevel`, `elapsedS`, `caloriesKcal`, `strokesCount`, `cadenceSpm`,
                `paceSPer500M`, `speedKmh`, `heartBeatBpm`
            )
            SELECT `workoutId`, `sequence`, `timestampEpochMs`, `sessionState`, `powerW`, `distanceM`,
                `resistanceLevel`, `elapsedS`, `caloriesKcal`, `strokesCount`, `cadenceSpm`,
                `paceSPer500M`, `speedKmh`, `heartBeatBpm`
            FROM `migration_samples`
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE `segments` (
                `workoutId` TEXT NOT NULL, `sequence` INTEGER NOT NULL, `type` TEXT NOT NULL,
                `startedAtEpochMs` INTEGER NOT NULL, `endedAtEpochMs` INTEGER,
                PRIMARY KEY(`workoutId`, `sequence`),
                FOREIGN KEY(`workoutId`) REFERENCES `workouts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX `index_segments_workoutId` ON `segments` (`workoutId`)")
        db.execSQL("""
            INSERT INTO `segments` (`workoutId`, `sequence`, `type`, `startedAtEpochMs`, `endedAtEpochMs`)
            SELECT `workoutId`, `sequence`, `type`, `startedAtEpochMs`, `endedAtEpochMs`
            FROM `migration_segments`
        """.trimIndent())
        db.execSQL("DROP TABLE `migration_samples`")
        db.execSQL("DROP TABLE `migration_segments`")
    }
}

internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP INDEX `index_samples_workoutId`")
    }
}

internal val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.query("PRAGMA foreign_key_check").use {
            check(!it.moveToFirst()) { "Cannot migrate a database with foreign-key violations." }
        }
        db.execSQL("""
            CREATE TEMP TABLE `migration_ids` AS
            SELECT `id` AS `remoteId`, ROW_NUMBER() OVER (ORDER BY `startedAtEpochMs`, `id`) AS `localId`
            FROM `workouts`
        """.trimIndent())
        db.execSQL("CREATE TEMP TABLE `migration_workouts` AS SELECT * FROM `workouts`")
        db.execSQL("CREATE TEMP TABLE `migration_samples` AS SELECT * FROM `samples`")
        db.execSQL("CREATE TEMP TABLE `migration_segments` AS SELECT * FROM `segments`")
        db.execSQL("DROP TABLE `samples`")
        db.execSQL("DROP TABLE `segments`")
        db.execSQL("DROP TABLE `workouts`")
        db.execSQL("""
            CREATE TABLE `workouts` (
                `localId` INTEGER NOT NULL, `remoteId` TEXT NOT NULL,
                `startedAtEpochMs` INTEGER NOT NULL, `endedAtEpochMs` INTEGER,
                `status` TEXT NOT NULL, `partial` INTEGER NOT NULL, `sampleCount` INTEGER NOT NULL,
                `distanceM` REAL, `caloriesKcal` REAL, `strokesCount` REAL, `elapsedS` REAL,
                `averageCadenceSpm` REAL, `averagePowerW` REAL, `caloriesPerHour` REAL,
                `averageHeartRateBpm` INTEGER, `averageSpeedKmh` REAL, `averagePaceSPer500M` REAL,
                `exported` INTEGER NOT NULL DEFAULT 1, PRIMARY KEY(`localId`)
            )
        """.trimIndent())
        db.execSQL("CREATE UNIQUE INDEX `index_workouts_remoteId` ON `workouts` (`remoteId`)")
        db.execSQL("""
            INSERT INTO `workouts` (
                `localId`, `remoteId`, `startedAtEpochMs`, `endedAtEpochMs`, `status`, `partial`, `sampleCount`,
                `distanceM`, `caloriesKcal`, `strokesCount`, `elapsedS`, `averageCadenceSpm`,
                `averagePowerW`, `caloriesPerHour`, `averageHeartRateBpm`, `averageSpeedKmh`,
                `averagePaceSPer500M`, `exported`
            )
            SELECT i.`localId`, w.`id`, w.`startedAtEpochMs`, w.`endedAtEpochMs`, w.`status`, w.`partial`,
                w.`sampleCount`, w.`distanceM`, w.`caloriesKcal`, w.`strokesCount`, w.`elapsedS`,
                w.`averageCadenceSpm`, w.`averagePowerW`, w.`caloriesPerHour`, w.`averageHeartRateBpm`,
                w.`averageSpeedKmh`, w.`averagePaceSPer500M`, w.`exported`
            FROM `migration_workouts` w JOIN `migration_ids` i ON i.`remoteId` = w.`id`
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE `samples` (
                `workoutId` INTEGER NOT NULL, `sequence` INTEGER NOT NULL, `timestampEpochMs` INTEGER NOT NULL,
                `sessionState` INTEGER NOT NULL, `powerW` REAL, `distanceM` REAL, `resistanceLevel` INTEGER NOT NULL,
                `elapsedS` REAL, `caloriesKcal` REAL, `strokesCount` REAL, `cadenceSpm` REAL,
                `paceSPer500M` REAL, `speedKmh` REAL, `heartBeatBpm` INTEGER,
                PRIMARY KEY(`workoutId`, `sequence`),
                FOREIGN KEY(`workoutId`) REFERENCES `workouts`(`localId`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("""
            INSERT INTO `samples` (
                `workoutId`, `sequence`, `timestampEpochMs`, `sessionState`, `powerW`, `distanceM`,
                `resistanceLevel`, `elapsedS`, `caloriesKcal`, `strokesCount`, `cadenceSpm`,
                `paceSPer500M`, `speedKmh`, `heartBeatBpm`
            )
            SELECT i.`localId`, s.`sequence`, s.`timestampEpochMs`, s.`sessionState`, s.`powerW`, s.`distanceM`,
                s.`resistanceLevel`, s.`elapsedS`, s.`caloriesKcal`, s.`strokesCount`, s.`cadenceSpm`,
                s.`paceSPer500M`, s.`speedKmh`, s.`heartBeatBpm`
            FROM `migration_samples` s JOIN `migration_ids` i ON i.`remoteId` = s.`workoutId`
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE `segments` (
                `workoutId` INTEGER NOT NULL, `sequence` INTEGER NOT NULL, `type` TEXT NOT NULL,
                `startedAtEpochMs` INTEGER NOT NULL, `endedAtEpochMs` INTEGER,
                PRIMARY KEY(`workoutId`, `sequence`),
                FOREIGN KEY(`workoutId`) REFERENCES `workouts`(`localId`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX `index_segments_workoutId` ON `segments` (`workoutId`)")
        db.execSQL("""
            INSERT INTO `segments` (`workoutId`, `sequence`, `type`, `startedAtEpochMs`, `endedAtEpochMs`)
            SELECT i.`localId`, s.`sequence`, s.`type`, s.`startedAtEpochMs`, s.`endedAtEpochMs`
            FROM `migration_segments` s JOIN `migration_ids` i ON i.`remoteId` = s.`workoutId`
        """.trimIndent())
        db.execSQL("DROP TABLE `migration_ids`")
        db.execSQL("DROP TABLE `migration_workouts`")
        db.execSQL("DROP TABLE `migration_samples`")
        db.execSQL("DROP TABLE `migration_segments`")
    }
}

@Database(entities = [Workout::class, WorkoutSample::class, Segment::class], version = 4, exportSchema = true)
@TypeConverters(InstantConverters::class)
internal abstract class RadRowerDatabase : RoomDatabase() {
    abstract fun workouts(): WorkoutDao

    companion object {
        fun create(context: Context): RadRowerDatabase =
            Room.databaseBuilder(context.applicationContext, RadRowerDatabase::class.java, "workouts.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}
