package io.radrower

import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.RowerClient
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.data.Workout
import io.radrower.core.data.WorkoutSummary
import io.radrower.export.ExportViewModel
import io.radrower.history.list.HistoryListViewModel
import io.radrower.workout.RowerViewModel
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.time.Instant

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

    private fun createRowerViewModel(client: FakeRower = rower) =
        RowerViewModel { client }.also { store.put("rower", it) }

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
        override fun bluetoothEnabled() = true
        override fun bluetoothAvailable() = true
        override fun connect() { connects++ }
        override fun disconnect() { disconnects++ }
        override fun control(stop: Boolean) { commands.add(stop) }
    }
}
