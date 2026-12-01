package io.radrower

import io.radrower.export.ExportSettings
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExportSettingsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences = context.getSharedPreferences("export-settings-test", Context.MODE_PRIVATE)

    @After fun cleanup() {
        preferences.edit().clear().commit()
    }

    @Test fun settingPersistsAndControlsScheduling() = runBlocking {
        var enqueued = 0
        var cancelled = 0
        fun settings() = ExportSettings(
            preferences,
            enqueuePending = { enqueued++ },
            cancelPending = { cancelled++ },
        )

        val initial = settings()
        assertTrue(initial.enabled.value)
        initial.enqueueIfEnabled()
        initial.setEnabled(false)
        initial.enqueueIfEnabled()
        assertEquals(1, enqueued)
        assertEquals(1, cancelled)

        val reopened = settings()
        assertFalse(reopened.enabled.value)
        reopened.enqueueIfEnabled()
        reopened.setEnabled(true)
        assertTrue(settings().enabled.value)
        assertEquals(2, enqueued)
        reopened.setEnabled(true)
        assertEquals(2, enqueued)
    }
}
