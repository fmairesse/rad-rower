package io.radrower

import io.radrower.core.bluetooth.CommandStep
import io.radrower.core.bluetooth.Reading
import io.radrower.core.bluetooth.ProFormSportRlProtocol
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.bluetooth.commandSteps
import io.radrower.core.bluetooth.normalizeRowerMetrics
import io.radrower.core.bluetooth.runCommandSteps
import io.radrower.ui.formatMetric
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class SessionControlTest {
    @Test fun stateMustBeRecentAndAvailable() {
        val state = RowerUiState(readings = mapOf("sessionState" to Reading(2, 1_000)))
        assertEquals(SessionState.IN_PROGRESS, state.sessionState(6_000))
        assertNull(state.sessionState(6_001))
        assertNull(RowerUiState().sessionState(1_000))
        assertNull(RowerUiState(readings = mapOf("sessionState" to Reading(null, 1_000))).sessionState(1_000))
        assertEquals(SessionState.IDLE, RowerUiState(readings = mapOf("sessionState" to Reading(10, 1_000))).sessionState(1_000))
    }

    @Test fun bluetoothNormalizationAlwaysProvidesResistanceAndMapsStateTenToIdle() {
        val normalized = normalizeRowerMetrics(
            values = mapOf("sessionState" to 10, "resistanceLevel" to null),
            previousResistanceLevel = 12,
            maxResistanceLevel = 24,
        )
        assertEquals(12, normalized.resistanceLevel)
        assertEquals(12, normalized.values["resistanceLevel"])
        assertEquals(SessionState.IDLE.code, normalized.values["sessionState"])

        val initial = normalizeRowerMetrics(emptyMap(), previousResistanceLevel = 1, maxResistanceLevel = 24)
        assertEquals(1, initial.values["resistanceLevel"])
    }

    @Test fun bluetoothNormalizationUsesTheDeviceMaximum() {
        val valid = normalizeRowerMetrics(
            mapOf("resistanceLevel" to 32), previousResistanceLevel = 1, maxResistanceLevel = 32,
        )
        assertEquals(32, valid.resistanceLevel)
        val invalid = normalizeRowerMetrics(
            mapOf("resistanceLevel" to 9), previousResistanceLevel = 5, maxResistanceLevel = 8,
        )
        assertEquals(5, invalid.resistanceLevel)
    }

    @Test fun commandsOnlyExistForValidStates() {
        for (state in listOf(null, SessionState.FINISHED)) {
            assertNull(commandSteps(state, stop = false))
            assertNull(commandSteps(state, stop = true))
        }
        assertNull(commandSteps(SessionState.IDLE, stop = true))
        assertEquals(ProFormSportRlProtocol.start, requireNotNull(commandSteps(SessionState.IDLE, false)).single().messages)
        assertEquals(ProFormSportRlProtocol.start, requireNotNull(commandSteps(SessionState.PAUSED, false)).single().messages)
        assertEquals(ProFormSportRlProtocol.pause, requireNotNull(commandSteps(SessionState.IN_PROGRESS, false)).single().messages)
    }

    @Test fun stopSequencesPauseEndAndIdle() =
        runBlocking {
            for ((state, expected) in listOf(
                SessionState.IN_PROGRESS to listOf(SessionState.PAUSED, SessionState.FINISHED, SessionState.IDLE),
                SessionState.PAUSED to listOf(SessionState.FINISHED, SessionState.IDLE),
            )) {
                val sent = mutableListOf<CommandStep>()
                runCommandSteps(requireNotNull(commandSteps(state, true))) { sent += it }
                assertEquals(expected, sent.map { it.expectedState })
                assertEquals(false, sent.first { it.expectedState == SessionState.FINISHED }.required)
                assertEquals(ProFormSportRlProtocol.idle, sent.last().messages)
            }
        }

    @Test fun failedPausePreventsEndAndIdle() =
        runBlocking {
            val sent = mutableListOf<SessionState>()
            try {
                runCommandSteps(requireNotNull(commandSteps(SessionState.IN_PROGRESS, true))) {
                    sent += it.expectedState
                    error("No confirmation")
                }
                fail("Expected the command failure")
            } catch (error: IllegalStateException) {
                assertEquals("No confirmation", error.message)
            }
            assertEquals(listOf(SessionState.PAUSED), sent)
        }

    @Test fun formatsTimeAndUnavailableValues() {
        assertEquals("5:03", formatMetric("paceSPer500M", 303))
        assertEquals("—", formatMetric("powerW", null))
        assertEquals("1", formatMetric("resistanceLevel", 1))
    }
}
