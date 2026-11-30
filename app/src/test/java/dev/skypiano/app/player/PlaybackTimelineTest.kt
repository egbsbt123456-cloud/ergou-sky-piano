package dev.skypiano.app.player

import org.junit.Assert.*
import org.junit.Test

class PlaybackTimelineTest {
    private class Clock(var nanos: Long = 0) : MonotonicClock {
        override fun nowNanos() = nanos
        fun ms(value: Long) { nanos = value * 1_000_000 }
    }
    @Test fun usesAbsoluteTargetsRatherThanAccumulatedWaits() {
        val clock = Clock()
        val timeline = PlaybackTimeline(clock)
        timeline.reset()
        clock.ms(123)
        assertEquals(123.0, timeline.positionMs(), 0.0001)
        assertEquals(1_000_000_000L, timeline.targetNanos(1000))
    }
    @Test fun pauseAndResumeExcludePausedTime() {
        val clock = Clock()
        val timeline = PlaybackTimeline(clock)
        timeline.reset()
        clock.ms(250)
        timeline.pause()
        clock.ms(1250)
        assertEquals(250.0, timeline.positionMs(), 0.0001)
        assertThrows(IllegalStateException::class.java) { timeline.targetNanos(1000) }
        timeline.resume()
        assertEquals(2_000_000_000L, timeline.targetNanos(1000))
    }
    @Test fun changingSpeedReanchorsWithoutJumping() {
        val clock = Clock()
        val timeline = PlaybackTimeline(clock)
        timeline.reset()
        clock.ms(250)
        timeline.setSpeed(2.0)
        assertEquals(250.0, timeline.positionMs(), 0.0001)
        assertEquals(625_000_000L, timeline.targetNanos(1000))
        clock.ms(350)
        assertEquals(450.0, timeline.positionMs(), 0.0001)
        timeline.setSpeed(0.5)
        assertEquals(1_450_000_000L, timeline.targetNanos(1000))
    }
    @Test fun speedCanChangeWhilePaused() {
        val clock = Clock()
        val timeline = PlaybackTimeline(clock)
        timeline.reset()
        clock.ms(100)
        timeline.pause()
        timeline.setSpeed(2.0)
        clock.ms(1100)
        assertEquals(100.0, timeline.positionMs(), 0.0001)
        timeline.resume()
        assertEquals(1_150_000_000L, timeline.targetNanos(200))
    }
    @Test fun invalidSpeedAndResetAreHandled() {
        val clock = Clock()
        val timeline = PlaybackTimeline(clock)
        for (speed in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { timeline.reset(speed) }
        }
        timeline.reset(2.0)
        clock.ms(100)
        assertEquals(200.0, timeline.positionMs(), 0.0001)
        timeline.reset()
        assertEquals(0.0, timeline.positionMs(), 0.0001)
    }
}

