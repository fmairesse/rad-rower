package io.radrower.workout

import android.os.SystemClock
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.RowerClient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

internal enum class TrackingEnd { INITIAL_FAILURE, RECONNECTION_TIMEOUT }

internal suspend fun runRowerTracking(
    rower: RowerClient,
    onConnected: () -> Unit,
    now: () -> Long = SystemClock::elapsedRealtime,
): TrackingEnd {
    var deadline: Long? = null
    while (true) {
        val remaining = deadline?.let { it - now() }
        if (remaining != null && remaining <= 0) return TrackingEnd.RECONNECTION_TIMEOUT
        val connected = if (remaining == null) attemptConnection(rower) else
            withTimeoutOrNull(remaining) { attemptConnection(rower) }
                ?: return TrackingEnd.RECONNECTION_TIMEOUT
        if (!connected) {
            if (deadline == null) return TrackingEnd.INITIAL_FAILURE
            yield()
            continue
        }
        onConnected()
        deadline = null
        rower.state.first { it.connection == ConnectionState.DISCONNECTED }
        deadline = now() + 30_000
    }
}

private suspend fun attemptConnection(rower: RowerClient): Boolean {
    rower.connect()
    return rower.state.first {
        it.connection == ConnectionState.STREAMING || it.connection == ConnectionState.DISCONNECTED
    }.connection == ConnectionState.STREAMING
}
