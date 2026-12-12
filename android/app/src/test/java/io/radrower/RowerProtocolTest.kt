package io.radrower

import io.radrower.core.bluetooth.ProFormSportRlProtocol
import io.radrower.core.bluetooth.MetricUpdate
import io.radrower.core.bluetooth.RowerMetricUpdate
import io.radrower.core.bluetooth.SessionState
import io.radrower.core.bluetooth.normalizeRowerMetrics
import io.radrower.core.bluetooth.pollRower
import io.radrower.core.bluetooth.rowerMetricsUpdate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class RowerProtocolTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun pollingSendsOneMotionPollPerThreeAndContinuesImmediatelyAfterEachCompletedWrite() = runTest {
        val starts = mutableListOf<Pair<Long, List<ByteArray>>>()
        val job = backgroundScope.launch {
            pollRower(nowMs = { testScheduler.currentTime }) { frames ->
                starts += testScheduler.currentTime to frames
                delay(250)
            }
        }
        runCurrent()
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals((0L..1_500L step 250L).toList(), starts.map { it.first })
        assertEquals(
            List(7) { index ->
                if (index % 3 == 2) ProFormSportRlProtocol.poll[1] else ProFormSportRlProtocol.poll[0]
            },
            starts.map { it.second },
        )
        job.cancel()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(7, starts.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun pollingNeverStartsMoreThanFourPollsPerSecond() = runTest {
        val starts = mutableListOf<Long>()
        val job = backgroundScope.launch {
            pollRower(nowMs = { testScheduler.currentTime }) {
                starts += testScheduler.currentTime
                delay(100)
            }
        }
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf(0L, 250L, 500L, 750L, 1_000L), starts)
        job.cancel()
    }

    private fun telemetry(): ByteArray =
        ByteArray(50).apply {
            intArrayOf(1, 4, 2, 0x2e, 0x14, 0x2e, 2, 2).forEachIndexed { index, value ->
                this[index] = value.toByte()
            }
            this[9] = 0x26
            this[10] = 0x2c
            this[11] = 1
            this[12] = 0xd2.toByte()
            this[13] = 4
            this[17] = 132.toByte()
            this[18] = 121
            this[21] = 0x2c
            this[22] = 1
            this[25] = 3
            this[34] = 0xa0.toByte()
            this[35] = 0x86.toByte()
            this[36] = 1
            this[40] = 85
            this[45] = 12
            this[49] = (slice(4 until 49).sumOf { it.toInt() and 0xff } and 0xff).toByte()
        }

    private fun frames(body: ByteArray): List<ByteArray> {
        val result =
            mutableListOf(
                ByteArray(20).apply {
                    this[0] = 0xfe.toByte()
                    this[1] = 2
                    this[2] = body.size.toByte()
                    this[3] = ((body.size + 17) / 18 + 1).toByte()
                },
            )
        body.asList().chunked(18).forEachIndexed { index, chunk ->
            val last = index == (body.size - 1) / 18
            result +=
                ByteArray(20).apply {
                    this[0] = if (last) 0xff.toByte() else index.toByte()
                    this[1] = if (last) chunk.size.toByte() else 0x12
                    chunk.forEachIndexed { offset, byte -> this[offset + 2] = byte }
                }
        }
        return result
    }

    @Test fun assemblesAndDecodesTelemetry() {
        val assembler = ProFormSportRlProtocol.MessageAssembler()
        val frames = frames(telemetry())
        frames.dropLast(1).forEach { assertNull(assembler.feed(it)) }
        val result = requireNotNull(assembler.feed(frames.last()))
        assertTrue(result.checksumOk)
        val metrics = ProFormSportRlProtocol.decodeMessage(result.body) as ProFormSportRlProtocol.Telemetry
        assertEquals(300, metrics.powerW)
        assertEquals(1234, metrics.distanceM)
        assertEquals(24, metrics.resistanceLevel)
        val details = requireNotNull(metrics.details)
        assertEquals(SessionState.PAUSED, details.sessionState)
        assertEquals(132, details.heartRateBpm)
        assertEquals(121, details.averageHeartRateBpm)
        assertEquals(300, details.elapsedS)
        assertEquals(1.0, details.caloriesKcal, 0.0)
        assertEquals(85, details.averageWatts)
        assertEquals(12, details.paused)
        assertEquals(1148, details.caloriesPerHour)
        assertEquals(
            RowerMetricUpdate(
                powerW = MetricUpdate(300.0),
                distanceM = MetricUpdate(1234.0),
                resistanceLevel = MetricUpdate(24),
                sessionState = MetricUpdate(SessionState.PAUSED),
                heartRateBpm = MetricUpdate(132),
                averageHeartRateBpm = MetricUpdate(121),
                elapsedS = MetricUpdate(300.0),
                caloriesKcal = MetricUpdate(1.0),
                averageWatts = MetricUpdate(85.0),
                paused = MetricUpdate(12.0),
                caloriesPerHour = MetricUpdate(1148.0),
            ),
            rowerMetricsUpdate(metrics),
        )
    }

    @Test fun decodesAveragePowerAsLittleEndian16Bit() {
        for ((watts, low, high) in listOf(
            Triple(0, 0, 0),
            Triple(255, 255, 0),
            Triple(256, 0, 1),
            Triple(362, 106, 1),
            Triple(513, 1, 2),
        )) {
            val body = telemetry().apply {
                this[40] = low.toByte()
                this[41] = high.toByte()
            }
            val metrics = ProFormSportRlProtocol.decodeMessage(body) as ProFormSportRlProtocol.Telemetry
            assertEquals(watts, requireNotNull(metrics.details).averageWatts)
            assertEquals(MetricUpdate(watts.toDouble()), rowerMetricsUpdate(metrics).averageWatts)
        }
    }

    @Test fun decodesSessionStatesIncludingUnknownAndProFormIdle() {
        for ((code, expected) in listOf(
            1 to SessionState.IDLE,
            2 to SessionState.IN_PROGRESS,
            3 to SessionState.PAUSED,
            4 to SessionState.FINISHED,
            10 to SessionState.IDLE,
            0 to SessionState.UNKNOWN,
            255 to SessionState.UNKNOWN,
        )) {
            val body = telemetry().apply { this[25] = code.toByte() }
            val telemetry = ProFormSportRlProtocol.decodeMessage(body) as ProFormSportRlProtocol.Telemetry
            val details = requireNotNull(telemetry.details)
            assertEquals(expected, details.sessionState)
            val update = rowerMetricsUpdate(telemetry)
            assertEquals(MetricUpdate(expected), update.sessionState)
            assertEquals(expected, normalizeRowerMetrics(
                update, previousResistanceLevel = 1, maxResistanceLevel = 24,
            ).update.sessionState?.value)
        }
    }

    @Test fun rejectsCorruptAndOutOfOrderFramesAndRecovers() {
        val frames = frames(telemetry())
        val assembler = ProFormSportRlProtocol.MessageAssembler()
        assertNull(assembler.feed(frames[0]))
        assertNull(assembler.feed(frames[2]))
        assertNull(assembler.feed(frames[3]))
        val corrupt = frames.map { it.clone() }
        corrupt[1][12] = (corrupt[1][12].toInt() xor 1).toByte()
        corrupt.dropLast(1).forEach { assertNull(assembler.feed(it)) }
        assertFalse(requireNotNull(assembler.feed(corrupt.last())).checksumOk)
        frames.dropLast(1).forEach { assertNull(assembler.feed(it)) }
        assertTrue(requireNotNull(assembler.feed(frames.last())).checksumOk)
    }

    @Test fun decodesMotionAndUnknownResistance() {
        val motion =
            ByteArray(20).apply {
                this[0] = 0xff.toByte()
                this[1] = 0x11
                this[10] = 37
                this[11] = 1
                this[12] = 24
                this[13] = 0x13
                this[14] = 1
            }
        val values = requireNotNull(ProFormSportRlProtocol.decodeMotionFrame(motion))
        assertEquals(293, values.strokesCount)
        assertEquals(24, values.cadenceSpm)
        assertEquals(275, values.pace.paceSPer500M)
        assertEquals(1800.0 / 275, values.pace.speedKmh, 0.0)
        assertNull(values.averagePace)
        assertEquals(
            RowerMetricUpdate(
                strokesCount = MetricUpdate(293.0),
                cadenceSpm = MetricUpdate(24.0),
                averagePace = MetricUpdate(null),
                paceSPer500M = MetricUpdate(275.0),
                speedKmh = MetricUpdate(1800.0 / 275),
            ),
            rowerMetricsUpdate(values),
        )
        val body = telemetry()
        body[9] = 0xff.toByte()
        assertNull((ProFormSportRlProtocol.decodeMessage(body) as ProFormSportRlProtocol.Telemetry).resistanceLevel)
        body[9] = 0
        assertEquals(1, (ProFormSportRlProtocol.decodeMessage(body) as ProFormSportRlProtocol.Telemetry).resistanceLevel)
        body.fill(0xff.toByte(), 10, 18)
        val unavailable = ProFormSportRlProtocol.decodeMessage(body) as ProFormSportRlProtocol.UnavailableTelemetry
        assertTrue(unavailable.includesHeartRate)
        assertEquals(
            RowerMetricUpdate(
                powerW = MetricUpdate(null),
                distanceM = MetricUpdate(null),
                resistanceLevel = MetricUpdate(null),
                sessionState = MetricUpdate(null),
                elapsedS = MetricUpdate(null),
                caloriesKcal = MetricUpdate(null),
                averageWatts = MetricUpdate(null),
                paused = MetricUpdate(null),
                caloriesPerHour = MetricUpdate(null),
                heartRateBpm = MetricUpdate(null),
                averageHeartRateBpm = MetricUpdate(null),
            ),
            rowerMetricsUpdate(unavailable),
        )
    }

    @Test fun shortTelemetryPreservesPresentAndUnavailableFields() {
        for (length in listOf(0x30, 0x31)) {
            val body = telemetry().copyOf(length + 4)
            body[3] = length.toByte()
            val telemetry = ProFormSportRlProtocol.decodeMessage(body) as ProFormSportRlProtocol.Telemetry
            assertNull(telemetry.details)
            assertEquals(
                RowerMetricUpdate(
                    powerW = MetricUpdate(300.0),
                    distanceM = MetricUpdate(1234.0),
                    resistanceLevel = MetricUpdate(24),
                ),
                rowerMetricsUpdate(telemetry),
            )
            body.fill(0xff.toByte(), 10, 18)
            val unavailable = ProFormSportRlProtocol.decodeMessage(body) as ProFormSportRlProtocol.UnavailableTelemetry
            assertFalse(unavailable.includesHeartRate)
            assertEquals(
                RowerMetricUpdate(
                    powerW = MetricUpdate(null),
                    distanceM = MetricUpdate(null),
                    resistanceLevel = MetricUpdate(null),
                    sessionState = MetricUpdate(null),
                    elapsedS = MetricUpdate(null),
                    caloriesKcal = MetricUpdate(null),
                    averageWatts = MetricUpdate(null),
                    paused = MetricUpdate(null),
                    caloriesPerHour = MetricUpdate(null),
                ),
                rowerMetricsUpdate(unavailable),
            )
        }
    }

    @Test fun paceAndZeroPowerRetainNullAndZeroValues() {
        val body = ByteArray(33)
        intArrayOf(1, 4, 2, 0x1d, 0x14, 0x1d, 2, 2).forEachIndexed { index, value ->
            body[index] = value.toByte()
        }
        val zeroPace = ProFormSportRlProtocol.decodeMessage(body) as ProFormSportRlProtocol.Pace
        assertEquals(
            RowerMetricUpdate(paceSPer500M = MetricUpdate(null), speedKmh = MetricUpdate(0.0)),
            rowerMetricsUpdate(zeroPace),
        )
        body[27] = 0x13
        body[28] = 1
        val pace = ProFormSportRlProtocol.decodeMessage(body) as ProFormSportRlProtocol.Pace
        assertEquals(
            RowerMetricUpdate(paceSPer500M = MetricUpdate(275.0), speedKmh = MetricUpdate(1800.0 / 275)),
            rowerMetricsUpdate(pace),
        )

        val noPower = telemetry().apply { this[10] = 0; this[11] = 0 }
        val telemetry = ProFormSportRlProtocol.decodeMessage(noPower) as ProFormSportRlProtocol.Telemetry
        assertNull(requireNotNull(telemetry.details).caloriesPerHour)
        assertEquals(MetricUpdate(null), rowerMetricsUpdate(telemetry).caloriesPerHour)

        assertNull(ProFormSportRlProtocol.decodeMessage(ByteArray(50)))
        assertNull(ProFormSportRlProtocol.decodeMessage(body.copyOf(32)))
        assertNull(ProFormSportRlProtocol.decodeMotionFrame(ByteArray(20)))
    }

    @Test fun commandsHaveExpectedFrameCounts() {
        assertEquals(25, ProFormSportRlProtocol.setup.sumOf { it.size })
        assertEquals(listOf(3, 3), ProFormSportRlProtocol.poll.map { it.size })
        assertEquals(listOf(3, 2), ProFormSportRlProtocol.start.map { it.size })
        assertEquals(listOf(2), ProFormSportRlProtocol.pause.map { it.size })
        assertEquals(listOf(2), ProFormSportRlProtocol.end.map { it.size })
        assertEquals(listOf(3, 2), ProFormSportRlProtocol.idle.map { it.size })
    }

    @Test fun commandBytesMatchWebReference() {
        val references =
            listOf(
                ProFormSportRlProtocol.setup to "260ed343d5734b3a019cd6005aed3cd9aab1f1638afc3fbf95efc471c6ff8fe2",
                ProFormSportRlProtocol.poll to "16a42cbc2d25a265bb245606e19246c9812595d859499858be75aeb78b0030fe",
                ProFormSportRlProtocol.start to "1b12a355af174e1d779be4f0a24cb2fb4f32fb93d7ba1bdfdc360efb311aeddd",
                ProFormSportRlProtocol.pause to "76ba32784c5f20c5438a5efbc988126a3039742034d38a5eca6d4d7871c509b2",
                ProFormSportRlProtocol.end to "03beafd1041c57d81b546b323d7e9aad167da12e4c0f3a02f8e79f2c60183751",
                ProFormSportRlProtocol.idle to "37b5387b490dea9f142112d8f20d015e9a597178f30cb35e11d0fe1600a59902",
            )
        references.forEach { (messages, expected) ->
            val digest = MessageDigest.getInstance("SHA-256")
            messages.flatten().forEach { digest.update(it) }
            assertEquals(expected, digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) })
        }
    }
}
