package io.radrower

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class WorkoutExportSettings(
    private val preferences: SharedPreferences,
    private val enqueuePending: suspend () -> Unit,
    private val cancelPending: suspend () -> Unit,
) {
    private val mutex = Mutex()
    private val mutableEnabled = MutableStateFlow(preferences.getBoolean(KEY, true))
    val enabled = mutableEnabled.asStateFlow()

    suspend fun enqueueIfEnabled() = mutex.withLock {
        if (enabled.value) enqueuePending()
    }

    suspend fun setEnabled(value: Boolean) = mutex.withLock {
        if (value == enabled.value) return@withLock
        check(preferences.edit().putBoolean(KEY, value).commit()) {
            "Unable to save the Health Connect export setting."
        }
        mutableEnabled.value = value
        if (value) enqueuePending() else cancelPending()
    }

    private companion object {
        const val KEY = "health_connect_export_enabled"
    }
}
