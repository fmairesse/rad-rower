package io.radrower

import io.radrower.core.data.InstantConverters
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstantConvertersTest {
    private val converter = InstantConverters()

    @Test
    fun convertsNullableEpochMillisecondsToInstantsAndBack() {
        val epochMillis = 1_700_000_000_123L
        val instant = Instant.ofEpochMilli(epochMillis)

        assertNull(converter.fromEpochMillis(null))
        assertNull(converter.toEpochMillis(null))
        assertEquals(instant, converter.fromEpochMillis(epochMillis))
        assertEquals(epochMillis, converter.toEpochMillis(instant)!!)
        assertEquals(instant, converter.fromEpochMillis(converter.toEpochMillis(instant)))
    }

    @Test
    fun preservesNegativeEpochMilliseconds() {
        val instant = Instant.ofEpochMilli(-1)

        assertEquals(instant, converter.fromEpochMillis(-1))
        assertEquals(-1L, converter.toEpochMillis(instant)!!)
    }

    @Test
    fun rejectsInstantsWithSubMillisecondPrecision() {
        try {
            converter.toEpochMillis(Instant.ofEpochSecond(1, 1))
            throw AssertionError("Expected sub-millisecond precision to be rejected.")
        } catch (_: IllegalArgumentException) {
        }
    }
}
