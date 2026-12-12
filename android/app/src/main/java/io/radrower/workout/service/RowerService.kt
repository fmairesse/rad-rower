package io.radrower.workout.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.radrower.MainActivity
import io.radrower.RadRowerApplication
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.RowerClient
import io.radrower.core.bluetooth.RowerDevice
import io.radrower.core.bluetooth.RowerMetricUpdate
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.bluetooth.WorkoutAction
import io.radrower.core.bluetooth.WorkoutCommandRequest
import io.radrower.core.bluetooth.createRowerDevice
import io.radrower.workout.TrackingEnd
import io.radrower.workout.WorkoutRecorder
import io.radrower.workout.runRowerTracking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

internal class RowerServiceClient(private val app: RadRowerApplication) : RowerClient {
    private val preferences = app.getSharedPreferences("rower_service", Context.MODE_PRIVATE)
    private val mutableState = MutableStateFlow(RowerUiState(message = preferences.getString("last_error", null)))
    override val state: StateFlow<RowerUiState> = mutableState
    internal var service: RowerService? = null

    fun connectAutomatically() {
        if (preferences.getBoolean("auto_start", true)) connect()
    }

    override fun bluetoothAvailable() =
        app.getSystemService(BluetoothManager::class.java)?.adapter != null

    override fun bluetoothEnabled() =
        app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    override fun connect() {
        if (service != null || state.value.connection != ConnectionState.DISCONNECTED) return
        preferences.edit().putBoolean("auto_start", false).remove("last_error").apply()
        mutableState.value = RowerUiState(connection = ConnectionState.SCANNING)
        try {
            ContextCompat.startForegroundService(app, Intent(app, RowerService::class.java))
        } catch (error: IllegalStateException) {
            failed(error)
        } catch (error: SecurityException) {
            failed(error)
        }
    }

    override fun disconnect() {
        service?.stopTracking()
    }

    override fun control(stop: Boolean) {
        if (stop) service?.stopWorkout() else service?.toggleWorkout()
    }

    override fun requestWorkoutAction(action: WorkoutAction): WorkoutCommandRequest =
        service?.requestWorkoutAction(action)
            ?: WorkoutCommandRequest.Rejected("The rower service is unavailable.")

    internal fun publish(state: RowerUiState) {
        mutableState.value = state
    }

    internal fun failed(error: Exception) {
        Log.e("RowerService", "Unable to start or stop tracking", error)
        stopped("Tracking failed: ${error.message ?: "service error"}")
    }

    internal fun stopped(message: String?) {
        preferences.edit().putString("last_error", message).apply()
        mutableState.value = RowerUiState(message = message)
    }
}

internal class RowerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var client: RowerServiceClient
    private lateinit var recorder: WorkoutRecorder
    private lateinit var rower: RowerDevice
    private var connectionLoop: Job? = null
    private var stopping = false
    private var connectedOnce = false
    private var workoutActive = false
    private var gapPending = false
    private var acceptingMetrics = true
    private var promoted = false
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    override fun onCreate() {
        super.onCreate()
        val app = application as RadRowerApplication
        client = app.rowerService
        client.service = this
        recorder = app.recorder
        rower = createRowerDevice(this, scope, onMetrics = { metrics: RowerMetricUpdate ->
            if (acceptingMetrics) {
                when (metrics.sessionState?.value) {
                    SessionState.IN_PROGRESS, SessionState.PAUSED -> workoutActive = true
                    SessionState.IDLE, SessionState.FINISHED -> workoutActive = false
                    SessionState.UNKNOWN, null -> Unit
                }
                recorder.record(metrics, rower.maxResistanceLevel)
                updateNotification()
            }
        }, onDisconnect = {
            if (connectedOnce && !gapPending && !stopping) {
                try {
                    recorder.pauseForReconnect()
                    gapPending = true
                } catch (error: IllegalStateException) {
                    client.failed(error)
                    stopTracking("Unable to record the connection loss: ${error.message ?: "storage error"}")
                }
            }
        })
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Rower tracking", NotificationManager.IMPORTANCE_LOW),
        )
        scope.launch {
            // Skip the replayed initial DISCONNECTED so it does not overwrite the client's SCANNING state.
            rower.state.drop(1).collect {
                if (!stopping) {
                    client.publish(it.copy(workoutActive = workoutActive, maxResistanceLevel = rower.maxResistanceLevel))
                    updateNotification()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
            promoted = true
        } catch (error: SecurityException) {
            client.failed(error)
            stopSelf()
            return START_NOT_STICKY
        } catch (error: IllegalStateException) {
            client.failed(error)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            stopWorkout()
        } else if (connectionLoop == null && !stopping) {
            connectionLoop = scope.launch { runConnections() }
        }
        return START_NOT_STICKY
    }

    private suspend fun runConnections() {
        val result = runRowerTracking(rower, onConnected = {
            connectedOnce = true
            gapPending = false
        })
        if (!stopping) when (result) {
            TrackingEnd.INITIAL_FAILURE -> stopTracking()
            TrackingEnd.RECONNECTION_TIMEOUT -> stopTracking("Rower disconnected; reconnection timed out.")
        }
    }

    fun toggleWorkout() = rower.control(false)

    fun requestWorkoutAction(action: WorkoutAction): WorkoutCommandRequest =
        if (stopping) WorkoutCommandRequest.Rejected("The workout is stopping.")
        else rower.requestWorkoutAction(action)

    fun stopWorkout() {
        if (stopping || !workoutActive) return
        stopping = true
        connectionLoop?.cancel()
        scope.launch {
            val confirmed = rower.stopAndConfirm()
            try {
                acceptingMetrics = false
                rower.disconnect()
                recorder.finish(completed = true)
                val message = if (confirmed) null else "Workout saved, but the rower did not confirm stopping."
                shutdown(message)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                client.failed(error)
                shutdown("Unable to save workout: ${error.message ?: "storage error"}")
            }
        }
    }

    fun stopTracking(message: String? = null) {
        if (stopping) return
        stopping = true
        connectionLoop?.cancel()
        scope.launch {
            try {
                acceptingMetrics = false
                rower.disconnect()
                recorder.finish(completed = false)
                shutdown(message ?: rower.state.value.message)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                client.failed(error)
                shutdown("Unable to save workout: ${error.message ?: "storage error"}")
            }
        }
    }

    private fun shutdown(message: String?) {
        client.stopped(message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
        .setContentTitle("RadRower")
        .setContentText(if (rower.state.value.connection == ConnectionState.STREAMING) "Rower tracking active" else "Connecting to rower")
        .setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ))
        .apply {
            if (workoutActive) addAction(
                0, "Stop workout", PendingIntent.getService(
                    this@RowerService, 0, Intent(this@RowerService, RowerService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        .build()

    private fun updateNotification() {
        if (promoted && ::rower.isInitialized) notifications.notify(NOTIFICATION_ID, notification())
    }

    override fun onDestroy() {
        val unexpected = !stopping
        stopping = true
        acceptingMetrics = false
        if (::rower.isInitialized) rower.disconnect()
        if (unexpected && ::recorder.isInitialized) recorder.disconnect()
        if (unexpected && ::client.isInitialized) {
            client.stopped(client.state.value.message ?: "Tracking stopped unexpectedly.")
        }
        if (::client.isInitialized && client.service === this) client.service = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "rower_tracking"
        private const val NOTIFICATION_ID = 101
        private const val ACTION_STOP = "io.radrower.STOP_WORKOUT"
    }
}
