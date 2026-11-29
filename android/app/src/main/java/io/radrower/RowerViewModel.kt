package io.radrower

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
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

    override fun onCleared() {
        rower.disconnect()
    }

    companion object {
        fun factory(app: RadrowerApplication) = viewModelFactory {
            initializer {
                val recorder = app.recorder
                RowerViewModel { scope ->
                    RowerConnection(app.applicationContext, scope, recorder::record, recorder::disconnect)
                }
            }
        }
    }
}
