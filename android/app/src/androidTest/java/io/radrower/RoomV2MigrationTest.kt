package io.radrower

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.radrower.core.data.MIGRATION_1_2
import io.radrower.core.data.MIGRATION_2_3
import io.radrower.core.data.MIGRATION_3_4
import io.radrower.core.data.RadRowerDatabase
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomV2MigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val name = "room-v2-to-v3-test.db"

    @After fun cleanup() {
        context.deleteDatabase(name)
    }

    @Test fun removesRedundantIndexAndPreservesWorkoutDataAndCascade() = runBlocking {
        context.deleteDatabase(name)
        val schema = context.assets.open("io.radrower.core.data.RadRowerDatabase/2.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        val original = context.openOrCreateDatabase(name, 0, null)
        try {
            original.setForeignKeyConstraintsEnabled(true)
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                original.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) {
                    original.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val queries = schema.getJSONArray("setupQueries")
            for (i in 0 until queries.length()) original.execSQL(queries.getString(i))
            original.execSQL("""
                INSERT INTO workouts (id, startedAtEpochMs, endedAtEpochMs, status, partial, sampleCount, exported)
                VALUES ('rower', 1000, 3000, 'completed', 0, 2, 0)
            """.trimIndent())
            original.execSQL("""
                INSERT INTO samples (workoutId, sequence, timestampEpochMs, sessionState, resistanceLevel, powerW)
                VALUES ('rower', 0, 1500, 2, 3, 111.5), ('rower', 1, 2500, 2, 4, 125.0)
            """.trimIndent())
            original.execSQL("""
                INSERT INTO segments (workoutId, sequence, type, startedAtEpochMs, endedAtEpochMs)
                VALUES ('rower', 0, 'rowing', 1000, 3000)
            """.trimIndent())
            original.version = 2
        } finally {
            original.close()
        }

        fun open() = Room.databaseBuilder(context, RadRowerDatabase::class.java, name)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
            .allowMainThreadQueries()
            .build()

        val database = open()
        try {
            val sqlite = database.openHelper.writableDatabase
            assertEquals(4, sqlite.version)
            sqlite.query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'samples'").use {
                val names = mutableSetOf<String>()
                while (it.moveToNext()) names += it.getString(0)
                assertEquals(setOf("sqlite_autoindex_samples_1"), names)
            }
            val dao = database.workouts()
            assertEquals("rower", dao.workout(1L)!!.remoteId)
            assertEquals(2, requireNotNull(dao.workout(1L)).sampleCount)
            val samples = dao.samples(1L)
            assertEquals(listOf(0, 1), samples.map { it.sequence })
            assertEquals(listOf(1L, 1L), samples.map { it.workoutId })
            assertEquals(1L, dao.segments(1L).single().workoutId)
            assertEquals(listOf(Instant.ofEpochMilli(1_500), Instant.ofEpochMilli(2_500)), samples.map { it.timestamp })
            assertEquals(listOf(111.5, 125.0), samples.map { it.powerW })
            assertEquals("rowing", dao.segments(1L).single().type)
        } finally {
            database.close()
        }

        val reopened = open()
        try {
            val dao = reopened.workouts()
            assertEquals(2, dao.samples(1L).size)
            assertEquals(1, dao.deleteWorkout(1L))
            assertTrue(dao.samples(1L).isEmpty())
            assertTrue(dao.segments(1L).isEmpty())
        } finally {
            reopened.close()
        }
    }
}
