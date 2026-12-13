package io.radrower.export

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.radrower.RadRowerApplication
import io.radrower.core.data.Segment
import io.radrower.core.data.Workout
import io.radrower.core.data.WorkoutDao
import io.radrower.core.data.WorkoutSample
import io.radrower.export.healthconnect.HealthConnectExport
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class ExportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong(WORKOUT_ID, NO_ID)
        if (id == NO_ID) {
            Log.e(TAG, "Cannot export a workout without an ID")
            return Result.failure()
        }
        val app = applicationContext as RadRowerApplication
        if (!app.exportSettings.enabled.value) return Result.success()
        try {
            val dao = app.database.workouts()
            val exported = exportPendingWorkout(dao, id) { workout, samples, segments ->
                if (!app.exportSettings.enabled.value) return@exportPendingWorkout false
                check(HealthConnectClient.getSdkStatus(applicationContext) == HealthConnectClient.SDK_AVAILABLE) {
                    "Health Connect is unavailable or needs an update."
                }
                val client = HealthConnectClient.getOrCreate(applicationContext)
                HealthConnectExport.export(client, workout, samples, segments)
                true
            }
            if (exported) app.toastEvents.tryEmit("Workout exported to Health Connect.")
            return Result.success()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Log.e(TAG, "Workout export failed; it will be retried", error)
            app.toastEvents.tryEmit("Workout export pending. Check Health Connect availability and permissions.")
            return Result.retry()
        }
    }

    companion object {
        private const val TAG = "ExportWorker"
        private const val WORKOUT_ID = "localId"
        private const val NO_ID = -1L

        fun enqueue(context: Context, id: Long) {
            val request = OneTimeWorkRequestBuilder<ExportWorker>()
                .setInputData(workDataOf(WORKOUT_ID to id))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("workout-export:$id", ExistingWorkPolicy.KEEP, request)
                .result.get()
        }

        internal suspend fun exportPendingWorkout(
            dao: WorkoutDao,
            id: Long,
            write: suspend (Workout, List<WorkoutSample>, List<Segment>) -> Boolean,
        ): Boolean {
            val workout = dao.workout(id) ?: return false
            if (workout.exported || !HealthConnectExport.isEligible(workout)) return false
            if (!write(workout, dao.samples(id), dao.segments(id))) return false
            dao.markExported(id)
            return true
        }
    }
}
