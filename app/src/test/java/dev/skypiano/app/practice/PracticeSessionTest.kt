package dev.skypiano.app.practice

import dev.skypiano.app.music.MusicEvent
import dev.skypiano.app.music.MusicNote
import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.player.MonotonicClock
import org.junit.Assert.*
import org.junit.Test

class PracticeSessionTest {
    private var now = 0L
    private val score = MusicScore("Practice", listOf(
        MusicEvent(200, listOf(MusicNote(0, 200, 60), MusicNote(4, 200, 60))),
        MusicEvent(500, listOf(MusicNote(7, 500, 60))),
        MusicEvent(800, listOf(MusicNote(13, 800, 100)))
    ))
    private val session = PracticeSession(score, MonotonicClock { now * 1_000_000 })

    @Test fun startsAtChosenStepAndContinuesToTheEndWithoutLooping() {
        assertTrue(session.start(startAtMs = 500))
        assertEquals(500L, session.frame().positionMs)
        assertEquals(listOf(7), session.frame().nextKeys)
        now = 3000
        assertEquals(listOf(7), session.frame().currentKeys)
        assertEquals(listOf(13), session.frame().nextKeys)
        now = 3300
        assertEquals(listOf(13), session.frame().currentKeys)
        now = 3400
        assertEquals(PracticePhase.FINISHED, session.frame().phase)
    }

    @Test fun startsAtFinalStepAndRejectsPositionsWithNoNotes() {
        assertFalse(session.start(startAtMs = 801))
        assertTrue(session.start(startAtMs = 800))
        assertEquals(listOf(13), session.frame().nextKeys)
    }

    @Test fun countdownRespectsIntroSilenceAndHighlightsChordAndNextNote() {
        assertTrue(session.start())
        assertEquals(3, session.frame().countdownSeconds)
        assertEquals(listOf(0, 4), session.frame().nextKeys)
        now = 2999
        assertEquals(PracticePhase.COUNTDOWN, session.frame().phase)
        now = 3100
        assertEquals(100L, session.frame().positionMs)
        assertEquals(emptyList<Int>(), session.frame().currentKeys)
        now = 3200
        assertEquals(listOf(0, 4), session.frame().currentKeys)
        assertEquals(listOf(7), session.frame().nextKeys)
        now = 3301
        assertEquals(emptyList<Int>(), session.frame().currentKeys)
    }

    @Test fun pausesCountdownAndContinuesWithoutCountingBackgroundTime() {
        session.start()
        now = 1_500
        session.pause()
        now = 20_000
        assertEquals(PracticePhase.PAUSED, session.frame().phase)
        assertEquals(2, session.frame().countdownSeconds)
        session.resume()
        now += 1_499
        assertEquals(1, session.frame().countdownSeconds)
        now += 1
        assertEquals(PracticePhase.PLAYING, session.frame().phase)
        assertEquals(0L, session.frame().positionMs)
    }

    @Test fun quarterSpeedKeepsCountdownAndSpreadsTheMusicByFour() {
        assertTrue(0.25 in PRACTICE_SPEEDS)
        session.setSpeed(0.25)
        session.start()
        now = 2_999
        assertEquals(1, session.frame().countdownSeconds)
        now = 3_800
        assertEquals(200L, session.frame().positionMs)
        assertEquals(listOf(0, 4), session.frame().currentKeys)
        now = 5_000
        assertEquals(500L, session.frame().positionMs)
        assertEquals(listOf(7), session.frame().currentKeys)
    }

    @Test fun changingSpeedAndPausingPreserveProgress() {
        session.setSpeed(0.5)
        session.start()
        now = 3_400
        assertEquals(listOf(0, 4), session.frame().currentKeys)
        session.pause()
        now = 9_000
        session.setSpeed(1.0)
        assertEquals(200L, session.frame().positionMs)
        session.resume()
        now = 9_300
        assertEquals(listOf(7), session.frame().currentKeys)
        now = 9_800
        assertEquals(PracticePhase.FINISHED, session.frame().phase)
        assertEquals(900L, session.frame().positionMs)
    }

    @Test fun loopsAtSectionEndAndCarriesOvershootFromMissedFrames() {
        assertTrue(session.start(200L..800L))
        now = 3_310
        assertEquals(510L, session.frame().positionMs)
        assertEquals(listOf(7), session.frame().currentKeys)
        assertEquals(listOf(0, 4), session.frame().nextKeys)
        now = 4_820
        assertEquals(220L, session.frame().positionMs)
        assertEquals(listOf(0, 4), session.frame().currentKeys)
        assertEquals(listOf(7), session.frame().nextKeys)
    }

    @Test fun rejectsEmptyLoopAndStopAllowsRestart() {
        assertFalse(session.canLoop(201L, 500L))
        assertFalse(session.start(201L..500L))
        assertFalse(session.start(800L..901L))
        assertTrue(session.start(800L..900L))
        assertFalse(session.start())
        session.stop()
        assertEquals(PracticePhase.READY, session.frame().phase)
        assertTrue(session.start())
        assertEquals(3, session.frame().countdownSeconds)
    }
}
