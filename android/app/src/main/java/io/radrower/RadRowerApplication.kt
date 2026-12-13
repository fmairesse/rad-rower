package io.radrower

import android.app.Application
import androidx.work.WorkManager
import io.radrower.core.data.RadRowerDatabase
import io.radrower.export.ExportSettings
import io.radrower.export.ExportWorker
import io.radrower.workout.WorkoutRecorder
import io.radrower.workout.service.RowerServiceClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow

internal class RadRowerApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val database by lazy { RadRowerDatabase.create(this) }
    val rowerService by lazy { RowerServiceClient(this) }
    val exportSettings by lazy {
        ExportSettings(
            getSharedPreferences("workout_export", MODE_PRIVATE),
            enqueuePending = {
                database.workouts().pendingExports().forEach { ExportWorker.enqueue(this, it.localId) }
            },
            cancelPending = {
                WorkManager.getInstance(this)
                    .cancelAllWorkByTag(ExportWorker::class.java.name).result.get()
            },
        )
    }
    val recorder by lazy {
        WorkoutRecorder(
            database.workouts(),
            scope,
            onShortWorkout = { toastEvents.tryEmit("Short workout not saved") },
            onCompleted = { enqueuePendingExports() },
        )
    }

    suspend fun enqueuePendingExports() {
        exportSettings.enqueueIfEnabled()
    }
}
