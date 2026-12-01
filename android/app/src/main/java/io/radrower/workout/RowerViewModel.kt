package io.radrower.workout

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.radrower.RadRowerApplication
import io.radrower.core.bluetooth.RowerClient
import kotlinx.coroutines.CoroutineScope

internal class RowerViewModel(createRower: (CoroutineScope) -> RowerClient) : ViewModel() {
    private val rower = createRower(viewModelScope)
    val rowerState = rower.state

    fun bluetoothAvailable() = rower.bluetoothAvailable()
    fun bluetoothEnabled() = rower.bluetoothEnabled()
    fun connect() = rower.connect()
    fun disconnect() = rower.disconnect()
    fun toggleSession() = rower.control(false)
    fun stopSession() = rower.control(true)

    companion object {
        fun factory(app: RadRowerApplication) = viewModelFactory {
            initializer {
                RowerViewModel { app.rowerService }
            }
        }
    }
}
