package io.radrower

import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerClient
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.bluetooth.WorkoutAction
import io.radrower.core.bluetooth.WorkoutCommandRequest
import io.radrower.core.bluetooth.WorkoutCommandResult
import io.radrower.core.data.Workout
import io.radrower.core.data.WorkoutSummary
import io.radrower.export.ExportViewModel
import io.radrower.history.list.HistoryListViewModel
import io.radrower.workout.RowerViewModel
import io.radrower.workout.StrokesGraphState
import io.radrower.workout.WorkoutControlState
import io.radrower.workout.completeWorkoutControl
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelsTest {
    private val dispatcher = StandardTestDispatcher()
    private val rower = FakeRower()
    private val workouts = MutableStateFlow<List<Workout>>(emptyList())
    private val summary = MutableStateFlow(WorkoutSummary(0, 0.0, 0.0, null))
    private val storageError = MutableStateFlow<String?>(null)
    private val exportEnabled = MutableStateFlow(true)
    private val store = ViewModelStore()

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
    }

    private fun createRowerViewModel(
        client: FakeRower = rower,
        now: () -> Long = { 1_000L },
    ) = RowerViewModel(now = now) { client }.also { store.put("rower", it) }

    private fun createHistoryViewModel(delete: suspend (String) -> Int = { 1 }) =
        HistoryListViewModel(workouts, summary, storageError, delete, dispatcher, { _, _ -> })
            .also { store.put("history", it) }

    private fun createExportViewModel(
        setEnabled: suspend (Boolean) -> Unit = { exportEnabled.value = it },
        enqueue: suspend () -> Unit = {},
    ) = ExportViewModel(
        exportEnabled = exportEnabled,
        setExportEnabled = setEnabled,
        enqueuePendingExports = enqueue,
        ioDispatcher = dispatcher,
        logError = { _, _ -> },
    ).also { store.put("export", it) }

    @Test fun observesDataAndRetainsIndependentViewModels() = runTest(dispatcher) {
        val rowerViewModel = createRowerViewModel()
        val historyViewModel = createHistoryViewModel()
        val exportViewModel = createExportViewModel()
        assertNull(historyViewModel.history.value.workouts)
        val historyCollection = backgroundScope.launch { historyViewModel.history.collect {} }
        val workout = Workout(
            id = "one",
            startedAt = Instant.ofEpochMilli(1),
            lastSampleAt = Instant.ofEpochMilli(1),
            partial = false,
        )
        workouts.value = listOf(workout)
        rower.state.value = RowerUiState(connection = ConnectionState.STREAMING)
        storageError.value = "Storage failed"
        advanceUntilIdle()

        assertEquals(listOf(workout), historyViewModel.history.value.workouts)
        assertEquals(ConnectionState.STREAMING, rowerViewModel.rowerState.value.connection)
        assertEquals("Storage failed", historyViewModel.storageError.value)
        assertEquals(rowerViewModel, store["rower"])
        assertEquals(historyViewModel, store["history"])
        assertEquals(exportViewModel, store["export"])

        createRowerViewModel(FakeRower())
        assertEquals(0, rower.disconnects)
        workouts.value = emptyList()
        exportViewModel.changeExportEnabled(false)
        advanceUntilIdle()
        assertEquals(emptyList<Workout>(), historyViewModel.history.value.workouts)
        assertEquals(false, exportViewModel.exportEnabled.value)
        store.clear()
        historyCollection.cancel()
        assertEquals(0, rower.disconnects)
    }

    @Test fun graphStateIsCollectedBeforeWorkoutScreenSubscribes() = runTest(dispatcher) {
        val viewModel = createRowerViewModel(now = { testScheduler.currentTime })
        fun publish(count: Double, cadence: Double, power: Double) {
            val now = testScheduler.currentTime
            rower.state.value = RowerUiState(
                connection = ConnectionState.STREAMING,
                workoutActive = true,
                readings = RowerReadings(
                    sessionState = MetricReading(SessionState.IN_PROGRESS, now),
                    strokesCount = MetricReading(count, now),
                    cadenceSpm = MetricReading(cadence, now),
                    powerW = MetricReading(power, now),
                ),
            )
        }
        publish(0.0, 20.0, 100.0)
        runCurrent()
        publish(1.0, 20.0, 100.0)
        runCurrent()
        publish(2.0, 40.0, 300.0)
        runCurrent()

        backgroundScope.launch { viewModel.workoutState.collect {} }
        runCurrent()
        val value = requireNotNull(viewModel.workoutState.value.regularityGraph.value)
        assertEquals(2f / 3f, value.x, 0.0001f)
        assertEquals(1f, value.y, 0.0001f)
    }

    @Test fun strokesGraphStartsOnItsOwnFirstSubscriptionAndFollowsTheParentLifecycle() = runTest(dispatcher) {
        val viewModel = createRowerViewModel(now = { testScheduler.currentTime })
        fun publish(power: Double, average: Double) {
            val now = testScheduler.currentTime
            rower.state.value = RowerUiState(
                connection = ConnectionState.STREAMING,
                workoutActive = true,
                readings = RowerReadings(
                    sessionState = MetricReading(SessionState.IN_PROGRESS, now),
                    powerW = MetricReading(power, now),
                    averageWatts = MetricReading(average, now),
                ),
            )
        }

        publish(100.0, 80.0)
        backgroundScope.launch { viewModel.workoutState.collect {} }
        runCurrent()
        val existingCollectors = rower.state.subscriptionCount.value
        assertTrue(existingCollectors > 0)
        val graphFlow = viewModel.strokesGraphState
        runCurrent()
        assertEquals(existingCollectors, rower.state.subscriptionCount.value)

        var graph: StrokesGraphState? = null
        val subscription = backgroundScope.launch { graphFlow.collect { graph = it } }
        runCurrent()
        assertEquals(existingCollectors + 1, rower.state.subscriptionCount.value)
        assertEquals(listOf(100f), requireNotNull(graph).strokes.map { it.powerWatts })
        assertEquals(80f, requireNotNull(graph).averagePowerWatts)

        subscription.cancel()
        runCurrent()
        advanceTimeBy(100)
        publish(200.0, 120.0)
        runCurrent()
        assertEquals(existingCollectors + 1, rower.state.subscriptionCount.value)
        assertEquals(listOf(100f, 200f), requireNotNull(graph).strokes.map { it.powerWatts })
        assertEquals(120f, requireNotNull(graph).averagePowerWatts)

        val sameState = graph
        backgroundScope.launch { graphFlow.collect { graph = it } }
        runCurrent()
        assertTrue(sameState === graph)
        assertEquals(existingCollectors + 1, rower.state.subscriptionCount.value)
        store.clear()
        runCurrent()
        assertEquals(0, rower.state.subscriptionCount.value)
    }

    @Test fun exposesWorkoutReadErrors() = runTest(dispatcher) {
        val viewModel = HistoryListViewModel(
            workoutsSource = flow { throw IllegalStateException("disk error") },
            summarySource = summary,
            storageError = storageError,
            deleteHistoryWorkout = { 1 },
        )
        store.put("history", viewModel)
        backgroundScope.launch { viewModel.history.collect {} }
        advanceUntilIdle()
        assertNull(viewModel.history.value.workouts)
        assertEquals("Unable to read workouts: disk error", viewModel.history.value.error)
        assertEquals(summary.value, viewModel.summary.value)
    }

    @Test fun historyCollectionStartsStopsAndRestartsWithoutStaleData() = runTest(dispatcher) {
        val viewModel = createHistoryViewModel()
        advanceUntilIdle()
        assertEquals(0, workouts.subscriptionCount.value)
        val first = backgroundScope.launch { viewModel.history.collect {} }
        runCurrent()
        assertEquals(1, workouts.subscriptionCount.value)
        assertEquals(emptyList<Workout>(), viewModel.history.value.workouts)
        first.cancel()
        runCurrent()
        assertEquals(0, workouts.subscriptionCount.value)
        assertNull(viewModel.history.value.workouts)
        val workout = Workout(
            id = "new",
            startedAt = Instant.ofEpochMilli(1),
            lastSampleAt = Instant.ofEpochMilli(1),
            partial = false,
        )
        workouts.value = listOf(workout)
        val second = backgroundScope.launch { viewModel.history.collect {} }
        runCurrent()
        assertEquals(listOf(workout), viewModel.history.value.workouts)
        second.cancel()
    }

    @Test fun summaryFailureDoesNotPreventReadingHistory() = runTest(dispatcher) {
        val viewModel = HistoryListViewModel(
            workoutsSource = workouts,
            summarySource = flow { throw IllegalStateException("summary failed") },
            storageError = storageError,
            deleteHistoryWorkout = { 1 },
        )
        store.put("history", viewModel)
        backgroundScope.launch { viewModel.history.collect {} }
        advanceUntilIdle()
        assertEquals("Unable to read workout summary: summary failed", viewModel.summaryError.value)
        assertNull(viewModel.summary.value)
        assertEquals(emptyList<Workout>(), viewModel.history.value.workouts)
    }

    @Test fun deletionReportsFailuresAndClearsErrorOnSuccess() = runTest(dispatcher) {
        var result = 0
        val deleted = mutableListOf<String>()
        val viewModel = createHistoryViewModel {
            deleted += it
            result
        }
        viewModel.deleteWorkout("one")
        advanceUntilIdle()
        assertEquals("Unable to delete workout: Workout is unavailable or still recording.", viewModel.deleteError.value)
        result = 1
        viewModel.deleteWorkout("two")
        advanceUntilIdle()
        assertEquals(listOf("one", "two"), deleted)
        assertNull(viewModel.deleteError.value)
    }

    @Test fun deletionReportsDatabaseErrorsAndRethrowsCancellation() = runTest(dispatcher) {
        var cancelled = false
        val viewModel = createHistoryViewModel {
            if (cancelled) throw CancellationException()
            throw IllegalStateException("disk error")
        }
        viewModel.deleteWorkout("one")
        advanceUntilIdle()
        assertEquals("Unable to delete workout: disk error", viewModel.deleteError.value)
        cancelled = true
        viewModel.deleteWorkout("one")
        advanceUntilIdle()
        assertEquals("Unable to delete workout: disk error", viewModel.deleteError.value)
    }

    @Test fun exportActionsReportFailuresAndClearMessageOnSuccess() = runTest(dispatcher) {
        var fail = true
        val viewModel = createExportViewModel(
            setEnabled = {
                if (fail) throw IllegalStateException("write failed")
                exportEnabled.value = it
            },
            enqueue = { throw IllegalStateException("queue failed") },
        )
        viewModel.schedulePendingExports()
        advanceUntilIdle()
        assertEquals("Unable to schedule workout exports: queue failed", viewModel.exportMessage.value)
        viewModel.changeExportEnabled(false)
        advanceUntilIdle()
        assertEquals("Unable to update workout export: write failed", viewModel.exportMessage.value)
        assertEquals(true, viewModel.exportEnabled.value)
        fail = false
        viewModel.changeExportEnabled(false)
        advanceUntilIdle()
        assertEquals(false, viewModel.exportEnabled.value)
        assertNull(viewModel.exportMessage.value)
    }

    @Test fun cancellationDoesNotBecomeAnExportError() = runTest(dispatcher) {
        val viewModel = createExportViewModel(setEnabled = { throw CancellationException() })
        viewModel.changeExportEnabled(false)
        advanceUntilIdle()
        assertNull(viewModel.exportMessage.value)
    }

    @Test fun forwardsConnectionAndSessionActions() = runTest(dispatcher) {
        val viewModel = createRowerViewModel()
        viewModel.connect()
        viewModel.toggleSession()
        viewModel.stopSession()
        viewModel.disconnect()
        assertEquals(1, rower.connects)
        assertEquals(listOf(false, true), rower.commands)
        assertEquals(1, rower.disconnects)
    }

    @Test fun pauseRequestAndResultSurviveWorkoutStateCollectionRestart() = runTest(dispatcher) {
        val now = 1_000L
        val client = FakeRower()
        val result = CompletableDeferred<WorkoutCommandResult>()
        val requestId = UUID.randomUUID()
        client.nextActionRequest = WorkoutCommandRequest.Accepted(requestId, result)
        client.state.value = activeWorkout(SessionState.IN_PROGRESS, now)
        val viewModel = createRowerViewModel(client) { now }
        viewModel.updateBluetoothAvailability(permissionGranted = true, enabled = true, available = true)

        val firstCollection = backgroundScope.launch { viewModel.workoutState.collect {} }
        runCurrent()
        assertTrue(viewModel.workoutState.value.canPause)
        viewModel.pauseWorkout()
        runCurrent()
        assertEquals(WorkoutAction.PAUSE, viewModel.workoutState.value.control.pending)
        assertEquals(requestId, viewModel.workoutState.value.control.requestId)

        firstCollection.cancel()
        runCurrent()
        backgroundScope.launch { viewModel.workoutState.collect {} }
        runCurrent()
        assertEquals(WorkoutAction.PAUSE, viewModel.workoutState.value.control.pending)

        result.complete(WorkoutCommandResult.Confirmed)
        runCurrent()
        assertNull(viewModel.workoutState.value.control.pending)
        assertNull(viewModel.workoutState.value.control.error)
        assertEquals(listOf(WorkoutAction.PAUSE), client.actions)
    }

    @Test fun rejectedAndFailedPauseRequestsRemainVisible() = runTest(dispatcher) {
        val now = 1_000L
        val client = FakeRower().apply {
            state.value = activeWorkout(SessionState.IN_PROGRESS, now)
            nextActionRequest = WorkoutCommandRequest.Rejected("The rower is disconnected.")
        }
        val viewModel = createRowerViewModel(client) { now }
        viewModel.updateBluetoothAvailability(true, true, true)
        backgroundScope.launch { viewModel.workoutState.collect {} }
        runCurrent()

        viewModel.pauseWorkout()
        runCurrent()
        assertEquals("The rower is disconnected.", viewModel.workoutState.value.control.error)
        assertNull(viewModel.workoutState.value.control.pending)

        val result = CompletableDeferred<WorkoutCommandResult>()
        client.nextActionRequest = WorkoutCommandRequest.Accepted(UUID.randomUUID(), result)
        viewModel.pauseWorkout()
        runCurrent()
        assertEquals(WorkoutAction.PAUSE, viewModel.workoutState.value.control.pending)
        result.complete(WorkoutCommandResult.Failed("The rower did not confirm the state change."))
        runCurrent()
        assertNull(viewModel.workoutState.value.control.pending)
        assertEquals("The rower did not confirm the state change.", viewModel.workoutState.value.control.error)

    }

    @Test fun repeatedPauseIsRejectedAndStaleTelemetryCannotStartACommand() = runTest(dispatcher) {
        var now = 1_000L
        val client = FakeRower().apply { state.value = activeWorkout(SessionState.IN_PROGRESS, now) }
        val result = CompletableDeferred<WorkoutCommandResult>()
        client.nextActionRequest = WorkoutCommandRequest.Accepted(UUID.randomUUID(), result)
        val viewModel = createRowerViewModel(client) { now }
        viewModel.updateBluetoothAvailability(true, true, true)
        backgroundScope.launch { viewModel.workoutState.collect {} }
        runCurrent()

        viewModel.pauseWorkout()
        runCurrent()
        val requestId = viewModel.workoutState.value.control.requestId
        viewModel.pauseWorkout()
        runCurrent()
        assertEquals(1, client.actions.size)
        assertEquals(WorkoutAction.PAUSE, viewModel.workoutState.value.control.pending)
        assertEquals(requestId, viewModel.workoutState.value.control.requestId)
        assertEquals("A rower command is already in progress.", viewModel.workoutState.value.control.error)

        now += 5_001L
        result.complete(WorkoutCommandResult.Confirmed)
        runCurrent()
        assertNull(viewModel.workoutState.value.control.pending)
        viewModel.pauseWorkout()
        runCurrent()
        assertEquals(1, client.actions.size)
        assertEquals("The rower state changed or is unavailable. Try again.", viewModel.workoutState.value.control.error)
    }

    @Test fun anOldCommandResultCannotCompleteANewerRequest() {
        val newerId = UUID.randomUUID()
        val current = WorkoutControlState(pending = WorkoutAction.RESUME, requestId = newerId)
        assertEquals(
            current,
            completeWorkoutControl(current, UUID.randomUUID(), WorkoutCommandResult.Confirmed),
        )
        assertEquals(
            current,
            completeWorkoutControl(current, UUID.randomUUID(), WorkoutCommandResult.Failed("old failure")),
        )
    }

    @Test fun disconnectFailureIsDisplayedAfterTheRequestWasAccepted() = runTest(dispatcher) {
        val now = 1_000L
        val client = FakeRower().apply { state.value = activeWorkout(SessionState.IN_PROGRESS, now) }
        val result = CompletableDeferred<WorkoutCommandResult>()
        client.nextActionRequest = WorkoutCommandRequest.Accepted(UUID.randomUUID(), result)
        val viewModel = createRowerViewModel(client) { now }
        viewModel.updateBluetoothAvailability(true, true, true)
        backgroundScope.launch { viewModel.workoutState.collect {} }
        runCurrent()
        viewModel.pauseWorkout()
        runCurrent()
        client.state.value = RowerUiState(connection = ConnectionState.DISCONNECTED)
        result.complete(WorkoutCommandResult.Failed("The rower disconnected before confirmation."))
        runCurrent()
        assertEquals("The rower disconnected before confirmation.", viewModel.workoutState.value.control.error)
        assertFalse(viewModel.workoutState.value.showOverlay)
    }

    @Test fun clearingViewModelCancelsPendingExportWork() = runTest(dispatcher) {
        var cancelled = false
        val viewModel = createExportViewModel(enqueue = {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        })
        viewModel.schedulePendingExports()
        advanceUntilIdle()
        store.clear()
        advanceUntilIdle()
        assertEquals(true, cancelled)
    }

    private class FakeRower : RowerClient {
        override val state = MutableStateFlow(RowerUiState())
        var connects = 0
        var disconnects = 0
        val commands = mutableListOf<Boolean>()
        val actions = mutableListOf<WorkoutAction>()
        var nextActionRequest: WorkoutCommandRequest =
            WorkoutCommandRequest.Rejected("No fake workout command configured.")
        override fun bluetoothEnabled() = true
        override fun bluetoothAvailable() = true
        override fun connect() { connects++ }
        override fun disconnect() { disconnects++ }
        override fun control(stop: Boolean) { commands.add(stop) }
        override fun requestWorkoutAction(action: WorkoutAction): WorkoutCommandRequest {
            actions += action
            return nextActionRequest
        }
    }

    private fun activeWorkout(session: SessionState, receivedAt: Long) =
        RowerUiState(
            connection = ConnectionState.STREAMING,
            readings = RowerReadings(sessionState = MetricReading(session, receivedAt)),
            workoutActive = true,
        )
}
