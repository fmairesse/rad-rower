package io.radrower

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.bluetoothPermissions
import io.radrower.core.bluetooth.hasBluetoothPermissions
import io.radrower.ui.theme.RadRowerTheme
import io.radrower.export.ExportViewModel
import io.radrower.export.healthconnect.HealthConnectExport
import io.radrower.history.list.HistoryListViewModel
import io.radrower.navigation.RadRowerScreens
import io.radrower.workout.RowerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val rowerViewModel: RowerViewModel by viewModels {
        RowerViewModel.factory(application as RadRowerApplication)
    }
    private val historyViewModel: HistoryListViewModel by viewModels {
        HistoryListViewModel.factory(application as RadRowerApplication)
    }
    private val exportViewModel: ExportViewModel by viewModels {
        ExportViewModel.factory(application as RadRowerApplication)
    }
    private var foreground = false
    private var permissionRequested = false
    private var bluetoothPermissionPending = false
    private var startupHealthChecked = false
    private var checkingStartupHealth = false
    private var startupNotificationChecked = false
    private var notificationPermissionPending = false
    private var permissionGranted by mutableStateOf(false)
    private var bluetoothEnabled by mutableStateOf(false)

    private val startupHealthPermissions: Set<String>
        get() = if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            HealthConnectExport.allWritePermissions + HealthPermission.PERMISSION_WRITE_EXERCISE_ROUTE
        } else {
            HealthConnectExport.allWritePermissions
        }

    private val permissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            bluetoothPermissionPending = false
            refreshAvailability()
            if (foreground && permissionGranted && bluetoothEnabled) {
                rowerViewModel.connect()
            }
            requestStartupPermissions()
        }
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            notificationPermissionPending = false
            requestStartupHealthPermissions()
        }
    private val healthConnectPermissions =
        registerForActivityResult(
            PermissionController.createRequestPermissionResultContract(),
        ) { grantedPermissions ->
            exportViewModel.setExportMessage(if (!grantedPermissions.containsAll(HealthConnectExport.allWritePermissions)) {
                "Some Health Connect permissions were not granted. Reopen the app or change Health Connect permissions to enable exports."
            } else {
                null
            })
        }
    private val enableBluetooth =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshAvailability()
            if (foreground && permissionGranted && bluetoothEnabled) {
                rowerViewModel.connect()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionRequested = savedInstanceState?.getBoolean("permissionRequested") ?: false
        bluetoothPermissionPending = savedInstanceState?.getBoolean("bluetoothPermissionPending") ?: false
        startupHealthChecked = savedInstanceState?.getBoolean("startupHealthChecked") ?: false
        startupNotificationChecked = savedInstanceState?.getBoolean("startupNotificationChecked") ?: false
        notificationPermissionPending = savedInstanceState?.getBoolean("notificationPermissionPending") ?: false
        val app = application as RadRowerApplication
        enableEdgeToEdge()
        lifecycleScope.launch {
            keepScreenOnWhileActive(window, rowerViewModel.rowerState)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.toastEvents.collect { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show() }
            }
        }
        setContent {
            val workoutState by rowerViewModel.workoutState.collectAsStateWithLifecycle()
            val storageError by historyViewModel.storageError.collectAsStateWithLifecycle()
            val exportEnabled by exportViewModel.exportEnabled.collectAsStateWithLifecycle()
            val summary by historyViewModel.summary.collectAsStateWithLifecycle()
            val summaryError by historyViewModel.summaryError.collectAsStateWithLifecycle()
            val deleteError by historyViewModel.deleteError.collectAsStateWithLifecycle()
            val exportMessage by exportViewModel.exportMessage.collectAsStateWithLifecycle()
            RadRowerTheme {
                RadRowerScreens(
                    state = workoutState.rower,
                    workoutState = workoutState,
                    strokesGraphState = rowerViewModel.strokesGraphState,
                    permissionGranted = permissionGranted,
                    bluetoothEnabled = bluetoothEnabled,
                    bluetoothAvailable = rowerViewModel.bluetoothAvailable(),
                    onPermission = ::requestPermissions,
                    onEnableBluetooth = { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) },
                    onRetry = {
                        refreshAvailability()
                        if (permissionGranted && bluetoothEnabled) rowerViewModel.connect()
                    },
                    onToggle = rowerViewModel::toggleSession,
                    onPause = rowerViewModel::pauseWorkout,
                    onResume = rowerViewModel::resumeWorkout,
                    onStop = rowerViewModel::stopSession,
                    summary = summary,
                    history = historyViewModel.history,
                    storageError = storageError,
                    summaryError = summaryError,
                    deleteError = deleteError,
                    exportMessage = exportMessage,
                    exportEnabled = exportEnabled,
                    onExportEnabledChange = exportViewModel::changeExportEnabled,
                    onDeleteWorkout = historyViewModel::deleteWorkout,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        exportViewModel.schedulePendingExports()
        refreshAvailability()
        if (permissionGranted && bluetoothEnabled) {
            (application as RadRowerApplication).rowerService.connectAutomatically()
        } else if (!permissionGranted && !permissionRequested) {
            requestPermissions()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAvailability()
        if (permissionGranted && bluetoothEnabled) {
            (application as RadRowerApplication).rowerService.connectAutomatically()
        }
        requestStartupPermissions()
    }

    override fun onStop() {
        foreground = false
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("permissionRequested", permissionRequested)
        outState.putBoolean("bluetoothPermissionPending", bluetoothPermissionPending)
        outState.putBoolean("startupHealthChecked", startupHealthChecked)
        outState.putBoolean("startupNotificationChecked", startupNotificationChecked)
        outState.putBoolean("notificationPermissionPending", notificationPermissionPending)
        super.onSaveInstanceState(outState)
    }

    private fun requestStartupPermissions() {
        if (bluetoothPermissionPending || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (!startupNotificationChecked) {
            startupNotificationChecked = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionPending = true
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        requestStartupHealthPermissions()
    }

    private fun refreshAvailability() {
        permissionGranted = hasBluetoothPermissions(this)
        bluetoothEnabled = permissionGranted && rowerViewModel.bluetoothEnabled()
        rowerViewModel.updateBluetoothAvailability(
            permissionGranted,
            bluetoothEnabled,
            rowerViewModel.bluetoothAvailable(),
        )
    }

    private fun requestPermissions() {
        if (permissionRequested && bluetoothPermissions().none { shouldShowRequestPermissionRationale(it) }) {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    "package:$packageName".toUri(),
                ),
            )
        } else {
            permissionRequested = true
            bluetoothPermissionPending = true
            permissions.launch(bluetoothPermissions())
        }
    }

    private fun requestStartupHealthPermissions() {
        if (startupHealthChecked || checkingStartupHealth || bluetoothPermissionPending || notificationPermissionPending ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        ) return
        if (HealthConnectClient.getSdkStatus(this) != HealthConnectClient.SDK_AVAILABLE) {
            startupHealthChecked = true
            return
        }
        checkingStartupHealth = true
        lifecycleScope.launch {
            try {
                val client = HealthConnectClient.getOrCreate(applicationContext)
                val granted = client.permissionController.getGrantedPermissions()
                if (startupHealthChecked || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                startupHealthChecked = true
                if (!granted.containsAll(startupHealthPermissions)) {
                    healthConnectPermissions.launch(startupHealthPermissions)
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                startupHealthChecked = true
                exportViewModel.setExportMessage("Unable to access Health Connect: ${error.message ?: "request failed"}")
            } finally {
                checkingStartupHealth = false
            }
        }
    }
}

internal suspend fun keepScreenOnWhileActive(
    window: Window,
    states: Flow<RowerUiState>,
) {
    states.collect { state ->
        if (state.connection == ConnectionState.STREAMING &&
            state.readings.sessionState?.value == io.radrower.core.bluetooth.SessionState.IN_PROGRESS
        ) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
