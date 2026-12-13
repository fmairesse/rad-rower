package io.radrower

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.radrower.core.data.MIGRATION_1_2
import io.radrower.core.data.MIGRATION_2_3
import io.radrower.core.data.MIGRATION_3_4
import io.radrower.core.data.RadRowerDatabase
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomV1MigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val name = "room-v1-to-v2-test.db"

    @After fun cleanup() {
        context.deleteDatabase(name)
    }

    private fun createV1(identityOverride: String? = null) {
        context.deleteDatabase(name)
        val schema = context.assets.open("io.radrower.core.data.RadRowerDatabase/1.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        val db = context.openOrCreateDatabase(name, 0, null)
        try {
            db.setForeignKeyConstraintsEnabled(true)
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val queries = schema.getJSONArray("setupQueries")
            for (i in 0 until queries.length()) db.execSQL(queries.getString(i))
            if (identityOverride != null) {
                db.execSQL("UPDATE room_master_table SET identity_hash = ? WHERE id = 42", arrayOf(identityOverride))
            }
            db.execSQL("""
                INSERT INTO workouts (
                    id, startedAtEpochMs, endedAtEpochMs, lastSampleAtEpochMs, status, partial, sampleCount,
                    activeMs, cadenceTotalSpm, cadenceSampleCount, rowerAveragePaceSPer500M, averagePaceSPer500M
                ) VALUES ('rower', 1000, 3000, 2500, 'completed', 0, 1, 1500, 24.0, 1, 145.0, 120.0)
            """.trimIndent())
            db.execSQL("""
                INSERT INTO workouts (
                    id, startedAtEpochMs, endedAtEpochMs, lastSampleAtEpochMs, status, partial, sampleCount,
                    activeMs, cadenceTotalSpm, cadenceSampleCount, averagePaceSPer500M
                ) VALUES ('imported', 4000, 5000, 5000, 'completed', 0, 0, 1000, 0.0, 0, 150.0)
            """.trimIndent())
            db.execSQL("""
                INSERT INTO samples (workoutId, sequence, timestampEpochMs, sessionState, resistanceLevel, powerW)
                VALUES ('rower', 0, 2500, 2, 3, 111.5)
            """.trimIndent())
            db.execSQL("""
                INSERT INTO segments (workoutId, sequence, type, startedAtEpochMs, endedAtEpochMs)
                VALUES ('rower', 0, 'rowing', 1000, 3000)
            """.trimIndent())
            db.version = 1
        } finally {
            db.close()
        }
    }

    @Test fun migratesRowerPaceAndPreservesSamplesSegmentsAndForeignKeys() = runBlocking {
        createV1()
        val db = Room.databaseBuilder(context, RadRowerDatabase::class.java, name)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build()
        try {
            val dao = db.workouts()
            assertEquals(4, db.openHelper.writableDatabase.version)
            assertEquals("rower", dao.workout(1L)!!.remoteId)
            assertEquals("imported", dao.workout(2L)!!.remoteId)
            assertEquals(145.0, dao.workout(1L)!!.averagePaceSPer500M!!, 0.0)
            assertNull(dao.workout(2L)!!.averagePaceSPer500M)
            assertEquals(111.5, dao.samples(1L).single().powerW!!, 0.0)
            assertEquals(1L, dao.samples(1L).single().workoutId)
            assertEquals(1L, dao.segments(1L).single().workoutId)
            assertEquals("rowing", dao.segments(1L).single().type)
            assertEquals(1, dao.deleteWorkout(1L))
            assertTrue(dao.samples(1L).isEmpty())
            assertTrue(dao.segments(1L).isEmpty())
        } finally {
            db.close()
        }
    }

    @Test fun rejectsUnknownSchemaWithoutChangingVersionOrRows() {
        createV1(identityOverride = "unknown")
        val db = Room.databaseBuilder(context, RadRowerDatabase::class.java, name)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).allowMainThreadQueries().build()
        try {
            try {
                db.openHelper.writableDatabase
                fail("Expected an unsupported v1 schema error")
            } catch (error: IllegalStateException) {
                assertTrue(error.message!!.contains("Unsupported Room v1 schema"))
            }
        } finally {
            db.close()
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use {
            assertEquals(1, it.version)
            it.rawQuery("SELECT COUNT(*) FROM workouts", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(2, cursor.getInt(0))
            }
        }
    }

    @Test fun migratesCurrentSchemaAlreadyLabeledVersionOne() {
        context.deleteDatabase(name)
        context.assets.open("migrated-room-v1.db").use { input ->
            context.getDatabasePath(name).apply { parentFile!!.mkdirs() }.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        val db = Room.databaseBuilder(context, RadRowerDatabase::class.java, name)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).allowMainThreadQueries().build()
        try {
            val sqlite = db.openHelper.writableDatabase
            for (table in listOf("workouts", "samples", "segments")) {
                sqlite.query("SELECT COUNT(*) FROM `$table`").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(2, it.getInt(0))
                }
            }
        } finally {
            db.close()
        }
    }
}
