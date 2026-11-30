package dev.skypiano.app.music.recording

import dev.skypiano.app.storage.ScoreLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScoreRecorderTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun groupsNearbyKeysFromFirstPressAndPreservesRhythmAndHolds() {
        val recorder = ScoreRecorder()
        recorder.press(2, 1000)
        recorder.press(5, 1017)
        recorder.press(7, 1030)
        recorder.release(5, 1090)
        recorder.release(2, 1120)
        val score = recorder.finish(1160)!!
        assertEquals(listOf(0L, 30L), score.events.map { it.timeMs })
        assertEquals(listOf(2, 5), score.events[0].notes.map { it.key })
        assertEquals(listOf(120L, 73L), score.events[0].notes.map { it.durationMs })
        assertEquals(130L, score.events[1].notes.single().durationMs)
    }

    @Test fun keepsRapidRepeatsSeparateAndIgnoresDuplicateDownAndStrayUp() {
        val recorder = ScoreRecorder()
        recorder.release(3, 99)
        recorder.press(3, 100)
        recorder.press(3, 101)
        recorder.release(3, 101)
        recorder.press(3, 102)
        recorder.release(3, 103)
        val score = recorder.finish(103)!!
        assertEquals(listOf(0L, 2L), score.events.map { it.timeMs })
        assertEquals(listOf(1L, 1L), score.events.map { it.notes.single().durationMs })
        assertNull(ScoreRecorder().finish(100))
    }

    @Test fun recordingSavesAndReopensAsSelectedStandardScore() {
        val recorder = ScoreRecorder()
        recorder.press(0, 500)
        recorder.release(0, 550)
        recorder.press(14, 700)
        recorder.release(14, 780)
        val score = recorder.finish(780)!!.copy(name = "录谱回读")
        val dir = folder.newFolder()
        val saved = ScoreLibrary(dir).importConverted(score)
        val selected = ScoreLibrary(dir).selectedWithId()
        assertNotNull(selected)
        assertEquals(saved.id, selected!!.id)
        assertEquals(score, selected.parsed.score)
    }
}
