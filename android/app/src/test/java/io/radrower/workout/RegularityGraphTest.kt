package io.radrower.workout

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularityGraphTest {
    private val center = Offset(100f, 150f)

    @Test fun mapsOriginAndPositiveCoordinates() {
        assertEquals(center, regularityGraphPoint(Offset.Zero, center, 80f))
        assertEquals(Offset(140f, 130f), regularityGraphPoint(Offset(0.5f, 0.25f), center, 80f))
    }

    @Test fun clampsCoordinatesAtEachVisibleEdge() {
        assertEquals(Offset(180f, 230f), regularityGraphPoint(Offset(1.1f, -1.2f), center, 80f))
        assertEquals(Offset(20f, 70f), regularityGraphPoint(Offset(-2f, 3f), center, 80f))
    }

    @Test fun nullValueHasNoPoint() {
        assertNull(regularityGraphPoint(null, center, 80f))
    }

    @Test fun rejectsUndefinedCoordinates() {
        assertThrows(IllegalArgumentException::class.java) {
            regularityGraphPoint(Offset(Float.NaN, 0f), center, 80f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            regularityGraphPoint(Offset.Unspecified, center, 80f)
        }
    }

    @Test fun animationDurationIsHalfTheIntervalBetweenUpdates() {
        val timing = RegularityGraphAnimationTiming()
        assertNull(timing.onUpdate(1_000))
        assertEquals(500, timing.onUpdate(2_000))
        assertEquals(125, timing.onUpdate(2_250))
        assertEquals(0, timing.onUpdate(2_251))
        timing.reset()
        assertNull(timing.onUpdate(8_000))
        assertEquals(Int.MAX_VALUE, timing.onUpdate(8_000L + 2L * Int.MAX_VALUE + 2))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun animatesBetweenClampedPoints() = runTest {
        val clock = BroadcastFrameClock()
        val position = Animatable(Offset(-1f, 0f), Offset.VectorConverter)
        val animation = backgroundScope.launch(clock) {
            animateRegularityGraphPosition(position, Offset(2f, 1f), durationMillis = 350)
        }
        runCurrent()
        clock.sendFrame(0)
        runCurrent()
        clock.sendFrame(175_000_000)
        runCurrent()
        val halfway = position.value
        assertTrue(halfway.x > -1f && halfway.x < 1f)
        assertTrue(halfway.y > 0f && halfway.y < 1f)
        clock.sendFrame(400_000_000)
        runCurrent()
        assertEquals(Offset(1f, 1f), position.value)
        assertTrue(animation.isCompleted)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun aNewTargetContinuesFromTheCurrentPosition() = runTest {
        val clock = BroadcastFrameClock()
        val position = Animatable(Offset.Zero, Offset.VectorConverter)
        val first = backgroundScope.launch(clock) {
            animateRegularityGraphPosition(position, Offset(1f, 1f), durationMillis = 350)
        }
        runCurrent()
        clock.sendFrame(0)
        runCurrent()
        clock.sendFrame(175_000_000)
        runCurrent()
        val interrupted = position.value
        first.cancel()
        runCurrent()

        backgroundScope.launch(clock) {
            animateRegularityGraphPosition(position, Offset(-1f, -1f), durationMillis = 350)
        }
        runCurrent()
        clock.sendFrame(200_000_000)
        runCurrent()
        assertEquals(interrupted, position.value)
        clock.sendFrame(375_000_000)
        runCurrent()
        assertTrue(position.value.x < interrupted.x)
        assertTrue(position.value.y < interrupted.y)
        clock.sendFrame(600_000_000)
        runCurrent()
        assertEquals(Offset(-1f, -1f), position.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun animationFinishesAfterHalfTheUpdateInterval() = runTest {
        val timing = RegularityGraphAnimationTiming()
        timing.onUpdate(1_000)
        val duration = requireNotNull(timing.onUpdate(2_200))
        val clock = BroadcastFrameClock()
        val position = Animatable(Offset.Zero, Offset.VectorConverter)
        backgroundScope.launch(clock) {
            animateRegularityGraphPosition(position, Offset(1f, 1f), duration)
        }
        runCurrent()
        clock.sendFrame(0)
        runCurrent()
        clock.sendFrame(599_000_000)
        runCurrent()
        assertTrue(position.value.x < 1f)
        clock.sendFrame(600_000_000)
        runCurrent()
        assertEquals(Offset(1f, 1f), position.value)
    }
}
