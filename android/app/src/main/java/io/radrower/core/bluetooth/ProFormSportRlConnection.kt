package io.radrower.core.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

internal data class NormalizedRowerMetrics(
    val update: RowerMetricUpdate,
    val resistanceLevel: Int,
)

private class WorkoutActionChangedException :
    IllegalStateException("The rower state changed or is unavailable. Try again.")

internal fun rowerMetricsUpdate(metrics: ProFormSportRlProtocol.Metrics): RowerMetricUpdate =
    when (metrics) {
        is ProFormSportRlProtocol.Telemetry -> RowerMetricUpdate(
            powerW = MetricUpdate(metrics.powerW.toDouble()),
            distanceM = MetricUpdate(metrics.distanceM.toDouble()),
            resistanceLevel = MetricUpdate(metrics.resistanceLevel),
            heartRateBpm = metrics.details?.let { MetricUpdate(it.heartRateBpm) },
            averageHeartRateBpm = metrics.details?.let { MetricUpdate(it.averageHeartRateBpm) },
            sessionState = metrics.details?.let { MetricUpdate(it.sessionState) },
            elapsedS = metrics.details?.let { MetricUpdate(it.elapsedS.toDouble()) },
            caloriesKcal = metrics.details?.let { MetricUpdate(it.caloriesKcal) },
            averageWatts = metrics.details?.let { MetricUpdate(it.averageWatts.toDouble()) },
            paused = metrics.details?.let { MetricUpdate(it.paused.toDouble()) },
            caloriesPerHour = metrics.details?.let { MetricUpdate(it.caloriesPerHour?.toDouble()) },
        )
        is ProFormSportRlProtocol.UnavailableTelemetry -> RowerMetricUpdate(
            powerW = MetricUpdate(null),
            distanceM = MetricUpdate(null),
            resistanceLevel = MetricUpdate(null),
            sessionState = MetricUpdate(null),
            elapsedS = MetricUpdate(null),
            caloriesKcal = MetricUpdate(null),
            averageWatts = MetricUpdate(null),
            paused = MetricUpdate(null),
            caloriesPerHour = MetricUpdate(null),
            heartRateBpm = if (metrics.includesHeartRate) MetricUpdate(null) else null,
            averageHeartRateBpm = if (metrics.includesHeartRate) MetricUpdate(null) else null,
        )
        is ProFormSportRlProtocol.Pace -> RowerMetricUpdate(
            paceSPer500M = MetricUpdate(metrics.paceSPer500M?.toDouble()),
            speedKmh = MetricUpdate(metrics.speedKmh),
        )
        is ProFormSportRlProtocol.Motion -> RowerMetricUpdate(
            strokesCount = MetricUpdate(metrics.strokesCount.toDouble()),
            cadenceSpm = MetricUpdate(metrics.cadenceSpm.toDouble()),
            averagePace = MetricUpdate(metrics.averagePace?.toDouble()),
            paceSPer500M = MetricUpdate(metrics.pace.paceSPer500M?.toDouble()),
            speedKmh = MetricUpdate(metrics.pace.speedKmh),
        )
    }

internal fun normalizeRowerMetrics(
    update: RowerMetricUpdate,
    previousResistanceLevel: Int,
    maxResistanceLevel: Int,
): NormalizedRowerMetrics {
    require(maxResistanceLevel >= 1) { "Maximum resistance level must be positive." }
    val resistanceLevel =
        update.resistanceLevel?.value
            ?.takeIf { it in 1..maxResistanceLevel }
            ?: previousResistanceLevel
    return NormalizedRowerMetrics(update.copy(resistanceLevel = MetricUpdate(resistanceLevel)), resistanceLevel)
}

/** Limits polling to 4 requests per second to save the phone's battery. */
internal const val MIN_POLL_INTERVAL_MS = 250L

internal suspend fun pollRower(
    nowMs: () -> Long = SystemClock::elapsedRealtime,
    send: suspend (List<ByteArray>) -> Unit,
) {
    val polls = ProFormSportRlProtocol.poll
    val cycle = listOf(polls[0], polls[0], polls[1])
    var index = 0
    var lastStartMs: Long? = null
    while (currentCoroutineContext().isActive) {
        lastStartMs?.let { delay(maxOf(0L, MIN_POLL_INTERVAL_MS - (nowMs() - it))) }
        lastStartMs = nowMs()
        send(cycle[index])
        index = (index + 1) % cycle.size
    }
}

@SuppressLint("MissingPermission")
internal class ProFormSportRlConnection(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onMetrics: (RowerMetricUpdate) -> Unit = {},
    private val onDisconnect: () -> Unit = {},
) : RowerDevice {
    override val maxResistanceLevel: Int = 24

    private val adapter: BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())
    private val mutableState = MutableStateFlow(RowerUiState())
    override val state: StateFlow<RowerUiState> = mutableState
    private var connectionJob: Job? = null
    private var controlJob: Job? = null
    private var session: GattSession? = null
    private var generation = 0

    override fun bluetoothEnabled(): Boolean = adapter?.isEnabled == true

    override fun bluetoothAvailable(): Boolean = adapter != null

    override fun connect() {
        if (connectionJob?.isActive == true) return
        if (!hasBluetoothPermissions(context)) {
            mutableState.value = mutableState.value.copy(message = "Bluetooth permission is required.")
            return
        }
        if (!bluetoothAvailable()) {
            mutableState.value = mutableState.value.copy(message = "Bluetooth is not available on this device.")
            return
        }
        if (!bluetoothEnabled()) {
            mutableState.value = mutableState.value.copy(message = "Turn on Bluetooth to connect.")
            return
        }
        mutableState.value = RowerUiState(connection = ConnectionState.SCANNING)
        val attempt = ++generation
        connectionJob =
            scope.launch {
                var current: GattSession? = null
                try {
                    val device = scan() ?: error("Rower not found. Turn it on and try again.")
                    mutableState.value = mutableState.value.copy(connection = ConnectionState.CONNECTING)
                    current = GattSession()
                    session = current
                    current.open(device)
                    mutableState.value = mutableState.value.copy(connection = ConnectionState.INITIALIZING)
                    current.initialize()
                    mutableState.value = mutableState.value.copy(connection = ConnectionState.STREAMING, message = null)
                    current.poll()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (attempt == generation) {
                        mutableState.value =
                            mutableState.value.copy(
                                message = error.message ?: "Bluetooth connection failed.",
                            )
                    }
                } finally {
                    current?.close()
                    if (attempt == generation) {
                        if (current != null) onDisconnect()
                        controlJob?.cancel()
                        controlJob = null
                        session = null
                        mutableState.value =
                            mutableState.value.copy(
                                connection = ConnectionState.DISCONNECTED,
                                controlling = false,
                            )
                    }
                }
            }
    }

    override fun disconnect() {
        generation++
        controlJob?.cancel()
        controlJob = null
        connectionJob?.cancel()
        connectionJob = null
        if (session != null) onDisconnect()
        session = null
        mutableState.value = mutableState.value.copy(connection = ConnectionState.DISCONNECTED, controlling = false)
    }

    override fun control(stop: Boolean) {
        startControl(stop, action = null)
    }

    override fun requestWorkoutAction(action: WorkoutAction): WorkoutCommandRequest =
        startControl(stop = false, action = action)

    private fun startControl(stop: Boolean, action: WorkoutAction?): WorkoutCommandRequest {
        val active = session ?: return WorkoutCommandRequest.Rejected("The rower is disconnected.")
        val snapshot = mutableState.value
        val rowerState = snapshot.sessionState(SystemClock.elapsedRealtime())
        val expectedState = action?.expectedState
        if (snapshot.connection != ConnectionState.STREAMING) {
            return WorkoutCommandRequest.Rejected("The rower is disconnected.")
        }
        if (snapshot.controlling) {
            return WorkoutCommandRequest.Rejected("A rower command is already in progress.")
        }
        if (expectedState != null && rowerState != expectedState) {
            return WorkoutCommandRequest.Rejected("The rower state changed or is unavailable. Try again.")
        }
        val steps = commandSteps(expectedState ?: rowerState, stop)
            ?: return WorkoutCommandRequest.Rejected("The rower state does not allow this command.")
        val result = CompletableDeferred<WorkoutCommandResult>()
        val requestId = UUID.randomUUID()
        mutableState.value = snapshot.copy(controlling = true, message = null)
        controlJob =
            scope.launch {
                try {
                    if (action != null && (
                        session !== active ||
                            !workoutActionStillValid(
                                action,
                                mutableState.value,
                                SystemClock.elapsedRealtime(),
                            )
                    )) {
                        val message = "The rower state changed or is unavailable. Try again."
                        result.complete(WorkoutCommandResult.Failed(message))
                        mutableState.value = mutableState.value.copy(message = message)
                        return@launch
                    }
                    runCommandSteps(steps) { step ->
                        active.command(
                            step.messages,
                            step.expectedState,
                            step.required,
                            validateBeforeSend = action?.let { requestedAction ->
                                {
                                    if (session !== active ||
                                        !workoutActionStillValid(
                                            requestedAction,
                                            mutableState.value,
                                            SystemClock.elapsedRealtime(),
                                        )
                                    ) {
                                        throw WorkoutActionChangedException()
                                    }
                                }
                            },
                        )
                    }
                    result.complete(WorkoutCommandResult.Confirmed)
                } catch (cancelled: CancellationException) {
                    result.complete(WorkoutCommandResult.Failed("The rower command was interrupted."))
                    throw cancelled
                } catch (error: Exception) {
                    val message = error.message ?: "Session command failed."
                    result.complete(WorkoutCommandResult.Failed(message))
                    if (session === active) {
                        mutableState.value =
                            mutableState.value.copy(
                                message = message,
                            )
                        if (error !is WorkoutActionChangedException) connectionJob?.cancel()
                    }
                } finally {
                    if (session === active) {
                        mutableState.value = mutableState.value.copy(controlling = false)
                    }
                }
            }
        controlJob?.invokeOnCompletion { cause ->
            if (!result.isCompleted) {
                result.complete(WorkoutCommandResult.Failed(
                    if (cause is CancellationException) "The rower command was interrupted."
                    else "The rower command did not complete.",
                ))
            }
        }
        return WorkoutCommandRequest.Accepted(requestId, result)
    }

    override suspend fun stopAndConfirm(): Boolean {
        val active = session ?: return false
        val snapshot = mutableState.value
        val steps = commandSteps(snapshot.sessionState(SystemClock.elapsedRealtime()), true) ?: return false
        if (snapshot.connection != ConnectionState.STREAMING || snapshot.controlling) return false
        mutableState.value = snapshot.copy(controlling = true, message = null)
        return try {
            runCommandSteps(steps) { step -> active.command(step.messages, step.expectedState, step.required) }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            mutableState.value = mutableState.value.copy(message = error.message ?: "Session stop was not confirmed.")
            false
        } finally {
            mutableState.value = mutableState.value.copy(controlling = false)
        }
    }

    private suspend fun scan(): BluetoothDevice? =
        withTimeoutOrNull(12_000.milliseconds) {
            val scanner = adapter?.bluetoothLeScanner ?: error("Bluetooth scanner is unavailable.")
            val found = CompletableDeferred<BluetoothDevice>()
            val callback =
                object : ScanCallback() {
                    override fun onScanResult(
                        callbackType: Int,
                        result: ScanResult,
                    ) {
                        main.post { found.complete(result.device) }
                    }

                    override fun onScanFailed(errorCode: Int) {
                        main.post { found.completeExceptionally(IllegalStateException("Bluetooth scan failed ($errorCode).")) }
                    }
                }
            val filter = ScanFilter.Builder().setDeviceName("I_RW").build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            try {
                scanner.startScan(listOf(filter), settings, callback)
                found.await()
            } finally {
                scanner.stopScan(callback)
            }
        }

    private inner class GattSession {
        private val assembler = ProFormSportRlProtocol.MessageAssembler()
        private val derivedMetrics = DerivedRowerMetrics()
        private val writes = Mutex()
        private val connected = CompletableDeferred<Unit>()
        private val disconnected = CompletableDeferred<String>()
        private var pending: CompletableDeferred<Unit>? = null
        private var pendingType: String? = null
        private var gatt: BluetoothGatt? = null
        private var writer: BluetoothGattCharacteristic? = null
        private var lastNotification = 0L
        private var version = 0L
        private var resistanceLevel = 1
        private val sessionUpdates = MutableStateFlow(0L)

        private val callback =
            object : BluetoothGattCallback() {
                override fun onConnectionStateChange(
                    gatt: BluetoothGatt,
                    status: Int,
                    newState: Int,
                ) {
                    main.post {
                        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                            connected.complete(Unit)
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                            val message = "Rower disconnected (Bluetooth status $status)."
                            disconnected.complete(message)
                            connected.completeExceptionally(IllegalStateException(message))
                            pending?.completeExceptionally(IllegalStateException(message))
                        }
                    }
                }

                override fun onServicesDiscovered(
                    gatt: BluetoothGatt,
                    status: Int,
                ) = complete("services", status)

                override fun onDescriptorWrite(
                    gatt: BluetoothGatt,
                    descriptor: BluetoothGattDescriptor,
                    status: Int,
                ) = complete("descriptor", status)

                @Deprecated("Deprecated in Android 13")
                override fun onCharacteristicWrite(
                    gatt: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                    status: Int,
                ) = complete("write", status)

                @Deprecated("Deprecated in Android 13")
                override fun onCharacteristicChanged(
                    gatt: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                ) {
                    if (Build.VERSION.SDK_INT < 33) receive(characteristic.value?.clone() ?: return)
                }

                override fun onCharacteristicChanged(
                    gatt: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                    value: ByteArray,
                ) {
                    receive(value.clone())
                }
            }

        private fun complete(
            type: String,
            status: Int,
        ) {
            main.post {
                if (pendingType == type) {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        pending?.complete(Unit)
                    } else {
                        pending?.completeExceptionally(IllegalStateException("Bluetooth $type failed ($status)."))
                    }
                }
            }
        }

        private fun receive(frame: ByteArray) {
            main.post {
                if (session !== this) return@post
                lastNotification = SystemClock.elapsedRealtime()
                if (frame.size != 20) {
                    assembler.reset()
                    mutableState.value = mutableState.value.copy(message = "Ignored an invalid Bluetooth notification.")
                    return@post
                }
                ProFormSportRlProtocol.decodeMotionFrame(frame)?.let(::updateMetrics)
                val result = assembler.feed(frame) ?: return@post
                if (!result.checksumOk) {
                    mutableState.value = mutableState.value.copy(message = "Ignored a message with an invalid checksum.")
                    return@post
                }
                ProFormSportRlProtocol.decodeMessage(result.body)?.let(::updateMetrics)
            }
        }

        private fun updateMetrics(metrics: ProFormSportRlProtocol.Metrics) {
            val update = derivedMetrics.complete(metrics, rowerMetricsUpdate(metrics), SystemClock.elapsedRealtime())
            val normalized = normalizeRowerMetrics(update, resistanceLevel, maxResistanceLevel)
            resistanceLevel = normalized.resistanceLevel
            onMetrics(normalized.update)
            val now = SystemClock.elapsedRealtime()
            mutableState.value =
                mutableState.value.copy(
                    readings = mutableState.value.readings.apply(normalized.update, now),
                )
            if (normalized.update.sessionState != null) {
                version++
                sessionUpdates.value = version
            }
        }

        suspend fun open(device: BluetoothDevice) {
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: error("Could not start the Bluetooth connection.")
            if (withTimeoutOrNull(15_000.milliseconds) {
                    connected.await()
                    true
                } == null
            ) {
                error("Bluetooth connection timed out.")
            }
            val connection = requireNotNull(gatt)
            operation("services") { connection.discoverServices() }
            val service =
                connection.getService(ProFormSportRlProtocol.service)
                    ?: error("Rower service not found.")
            writer = service.getCharacteristic(ProFormSportRlProtocol.write)
                ?: error("Rower write characteristic not found.")
            val notify =
                service.getCharacteristic(ProFormSportRlProtocol.notify)
                    ?: error("Rower notification characteristic not found.")
            if (!connection.setCharacteristicNotification(notify, true)) {
                error("Could not enable rower notifications.")
            }
            val descriptor =
                notify.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
                    ?: error("Rower notification descriptor not found.")
            operation("descriptor") {
                if (Build.VERSION.SDK_INT >= 33) {
                    connection.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                        BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    connection.writeDescriptor(descriptor)
                }
            }
        }

        private suspend fun operation(
            type: String,
            start: () -> Boolean,
        ) {
            check(!disconnected.isCompleted) { "The rower disconnected." }
            val result = CompletableDeferred<Unit>()
            pending = result
            pendingType = type
            try {
                check(start()) { "Could not start Bluetooth $type." }
                if (withTimeoutOrNull(5_000.milliseconds) {
                        result.await()
                        true
                    } == null
                ) {
                    error("Bluetooth $type timed out.")
                }
            } finally {
                pending = null
                pendingType = null
            }
        }

        private suspend fun send(frames: List<ByteArray>, validateBeforeSend: (() -> Unit)? = null) =
            writes.withLock {
                validateBeforeSend?.invoke()
                val connection = requireNotNull(gatt)
                val characteristic = requireNotNull(writer)
                for (frame in frames) {
                    operation("write") {
                        if (Build.VERSION.SDK_INT >= 33) {
                            connection.writeCharacteristic(
                                characteristic,
                                frame,
                                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
                            ) == BluetoothStatusCodes.SUCCESS
                        } else {
                            @Suppress("DEPRECATION")
                            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                            @Suppress("DEPRECATION")
                            characteristic.value = frame
                            @Suppress("DEPRECATION")
                            connection.writeCharacteristic(characteristic)
                        }
                    }
                }
            }

        suspend fun initialize() {
            for (frames in ProFormSportRlProtocol.setup) {
                send(frames)
                val deadline = SystemClock.elapsedRealtime() + 1_500
                delay(150.milliseconds)
                while (SystemClock.elapsedRealtime() < deadline &&
                    SystemClock.elapsedRealtime() - lastNotification < 150
                ) {
                    delay(50.milliseconds)
                }
            }
        }

        suspend fun poll() {
            pollRower { frames ->
                if (disconnected.isCompleted) error(disconnected.await())
                send(frames)
            }
        }

        suspend fun command(
            messages: List<List<ByteArray>>,
            expected: SessionState,
            required: Boolean = true,
            validateBeforeSend: (() -> Unit)? = null,
        ) {
            val before = version
            send(messages.flatten(), validateBeforeSend)
            val confirmed =
                withTimeoutOrNull(5_000.milliseconds) {
                    sessionUpdates.first { update ->
                        update > before && mutableState.value.readings.sessionState?.value == expected
                    }
                }
            if (confirmed == null && required) {
                error("The rower did not confirm the state change. Check its console before trying again.")
            }
        }

        fun close() {
            gatt?.disconnect()
            gatt?.close()
            gatt = null
        }
    }
}
