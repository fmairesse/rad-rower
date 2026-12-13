package io.radrower

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.radrower.core.data.MIGRATION_3_4
import io.radrower.core.data.RadRowerDatabase
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomV3MigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val name = "room-v3-to-v4-test.db"

    @After fun cleanup() {
        context.deleteDatabase(name)
    }

    @Test fun assignsLocalIdsInStartOrderAndRekeysChildrenWithCascade() = runBlocking {
        context.deleteDatabase(name)
        val schema = context.assets.open("io.radrower.core.data.RadRowerDatabase/3.json")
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
                VALUES ('earlier-z', 1000, 3000, 'completed', 0, 2, 0),
                       ('later-a', 4000, 5000, 'completed', 0, 1, 0)
            """.trimIndent())
            original.execSQL("""
                INSERT INTO samples (workoutId, sequence, timestampEpochMs, sessionState, resistanceLevel, powerW)
                VALUES ('earlier-z', 0, 1500, 2, 3, 111.5), ('earlier-z', 1, 2500, 2, 4, 125.0),
                       ('later-a', 0, 4500, 2, 5, 135.0)
            """.trimIndent())
            original.execSQL("""
                INSERT INTO segments (workoutId, sequence, type, startedAtEpochMs, endedAtEpochMs)
                VALUES ('earlier-z', 0, 'rowing', 1000, 3000), ('later-a', 0, 'pause', 4000, 5000)
            """.trimIndent())
            original.version = 3
        } finally {
            original.close()
        }

        val database = Room.databaseBuilder(context, RadRowerDatabase::class.java, name)
            .addMigrations(MIGRATION_3_4)
            .allowMainThreadQueries()
            .build()
        try {
            assertEquals(4, database.openHelper.writableDatabase.version)
            val dao = database.workouts()
            val earlier = requireNotNull(dao.workout(1L))
            val later = requireNotNull(dao.workout(2L))
            assertEquals("earlier-z", earlier.remoteId)
            assertEquals("later-a", later.remoteId)
            assertEquals(2, earlier.sampleCount)
            assertEquals(1, later.sampleCount)
            assertEquals(listOf(1L, 1L), dao.samples(1L).map { it.workoutId })
            assertEquals(listOf(111.5, 125.0), dao.samples(1L).map { it.powerW })
            assertEquals(listOf(2L), dao.samples(2L).map { it.workoutId })
            assertEquals(135.0, dao.samples(2L).single().powerW!!, 0.0)
            assertEquals(1L, dao.segments(1L).single().workoutId)
            assertEquals("rowing", dao.segments(1L).single().type)
            assertEquals(2L, dao.segments(2L).single().workoutId)
            assertEquals("pause", dao.segments(2L).single().type)
            assertEquals(1, dao.deleteWorkout(1L))
            assertNull(dao.workout(1L))
            assertTrue(dao.samples(1L).isEmpty())
            assertTrue(dao.segments(1L).isEmpty())
            assertEquals(1, dao.samples(2L).size)
            assertEquals(1, dao.segments(2L).size)
        } finally {
            database.close()
        }
    }
}
