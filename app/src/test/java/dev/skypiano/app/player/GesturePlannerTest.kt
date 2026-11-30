package dev.skypiano.app.player

import dev.skypiano.app.music.*
import dev.skypiano.app.touch.*
import org.junit.Assert.*
import org.junit.Test

class GesturePlannerTest {
    private val layout = KeyLayout(500, 300, (0..14).map { TouchPoint(50f + (it % 5) * 100, 50f + (it / 5) * 100) })
    private val limits = TouchLimits(20, 60_000)
    @Test fun plansOneChordWithIndependentDurations() {
        val event = MusicEvent(0, listOf(MusicNote(0,0,40), MusicNote(4,0,80)))
        val plan = GesturePlanner().plan(event, layout, 1.0, null, limits)
        assertEquals(listOf(40L,80L), plan.strokes.map { it.durationMs })
        assertEquals(layout.points[4], plan.strokes[1].point)
        assertEquals(500, plan.viewportWidthPx)
    }
    @Test fun capsDurationToNextEventAndPolicy() {
        val event = MusicEvent(0, listOf(MusicNote(0,0,1000)))
        assertEquals(25, GesturePlanner().plan(event, layout, 1.0,50,limits).durationMs)
        assertEquals(200, GesturePlanner().plan(event, layout, 1.0,null,limits).durationMs)
        assertEquals(12, GesturePlanner().plan(event, layout, 2.0,50,limits).durationMs)
        assertEquals(1, GesturePlanner().plan(event, layout, 4.0,1,limits).durationMs)
    }
    @Test fun scalesAndRespectsPlatformDuration() {
        val event = MusicEvent(0, listOf(MusicNote(0,0,60)))
        assertEquals(30, GesturePlanner().plan(event, layout,2.0,null,limits).durationMs)
        assertEquals(20, GesturePlanner().plan(event, layout,1.0,null,TouchLimits(20,20)).durationMs)
    }
    @Test fun trimsOversizedChordsByVelocityThenKey() {
        val event = MusicEvent(0, (14 downTo 0).map { MusicNote(it, 0, 60, if (it < 5) 40 else 100) })
        val plan = GesturePlanner().plan(event, layout, 1.0, null, TouchLimits(6, 1000))
        assertEquals((5..10).toList(), plan.strokes.map { it.key })
        assertEquals(15, event.notes.size)
    }

    @Test fun rejectsInvalidLayouts() {
        assertThrows(IllegalArgumentException::class.java) { KeyLayout(500,300,emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { KeyLayout(500,300,List(15){TouchPoint(1f,1f)}) }
        assertThrows(IllegalArgumentException::class.java) { TouchPoint(Float.NaN, 0f) }
        assertThrows(IllegalArgumentException::class.java) { layout.copy(widthPx=100) }
    }
}

