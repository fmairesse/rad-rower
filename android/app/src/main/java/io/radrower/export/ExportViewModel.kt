package io.radrower.export

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.radrower.RadRowerApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ExportViewModel(
    val exportEnabled: StateFlow<Boolean>,
    private val setExportEnabled: suspend (Boolean) -> Unit,
    private val enqueuePendingExports: suspend () -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logError: (String, Exception) -> Unit = { message, error ->
        Log.e("ExportViewModel", message, error)
    },
) : ViewModel() {
    private val mutableExportMessage = MutableStateFlow<String?>(null)
    val exportMessage = mutableExportMessage.asStateFlow()

    fun setExportMessage(message: String?) {
        mutableExportMessage.value = message
    }

    fun changeExportEnabled(enabled: Boolean) {
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) { setExportEnabled(enabled) }
                mutableExportMessage.value = null
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                logError("Unable to update workout export setting", error)
                mutableExportMessage.value = "Unable to update workout export: ${error.message ?: "unknown error"}"
            }
        }
    }

    fun schedulePendingExports() {
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) { enqueuePendingExports() }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                logError("Unable to schedule pending workout exports", error)
                mutableExportMessage.value = "Unable to schedule workout exports: ${error.message ?: "database error"}"
            }
        }
    }

    companion object {
        fun factory(app: RadRowerApplication) = viewModelFactory {
            initializer {
                ExportViewModel(
                    exportEnabled = app.exportSettings.enabled,
                    setExportEnabled = app.exportSettings::setEnabled,
                    enqueuePendingExports = app::enqueuePendingExports,
                )
            }
        }
    }
}
