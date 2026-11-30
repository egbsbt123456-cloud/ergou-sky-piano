package dev.skypiano.app.debug

import dev.skypiano.app.music.*
import dev.skypiano.app.player.*
import org.junit.Assert.*
import org.junit.Test

class TestMeasurementTest {
    private fun score(vararg times:Long)=MusicScore("test",times.map { MusicEvent(it,listOf(MusicNote(0,it,60))) })
    private fun attempt(index:Int,at:Long,target:Long=at,kind:TraceKind=TraceKind.DISPATCHED)=
        PlaybackTrace(1,index,index*100L,kind,target*1_000_000,at*1_000_000,60)
    private fun touch(key:Int,at:Long,pointers:Int=1,action:PadAction=PadAction.DOWN)=
        PadTouch(key,50f,50f,0,pointers,action,0,1,at*1_000_000)

    @Test fun matchesActualChordAndMeasuresArrivalSeparately() {
        val score=MusicScore("chord",listOf(MusicEvent(0,listOf(MusicNote(0,0,60),MusicNote(4,0,60)))))
        val result=TestMeasurement.calculate(score,listOf(attempt(0,100,90)),
            listOf(touch(0,120),touch(4,120,2)),PlaybackState.COMPLETED)
        assertTrue(result.passed)
        assertEquals(2,result.matchedKeys)
        assertEquals(2,result.maxPointers)
        assertEquals(10.0,result.averageDispatchLatenessMs!!,0.0)
        assertEquals(30.0,result.averageReceiveLatenessMs!!,0.0)
    }
    @Test fun intentionalTrimmingAndCallbackOverheadAreReportedSeparately() {
        val score = MusicScore("trim", listOf(MusicEvent(0, listOf(MusicNote(0, 0, 60), MusicNote(4, 0, 60)))))
        val dispatched = attempt(0, 100).copy(playedKeys = listOf(4))
        val complete = attempt(0, 178, kind = TraceKind.COMPLETED)
        val result = TestMeasurement.calculate(score, listOf(dispatched, complete), listOf(touch(4, 110)), PlaybackState.COMPLETED)
        assertEquals(1, result.trimmedKeys)
        assertEquals(0, result.unattemptedKeys)
        assertEquals(0, result.missingDispatchedKeys)
        assertEquals(18.0, result.medianCallbackOverheadMs!!, 0.0)
        assertTrue(result.passed)
    }

    @Test fun missingReceivedIsDifferentFromUnattempted() {
        val result=TestMeasurement.calculate(score(0,100),listOf(attempt(0,100)),emptyList(),PlaybackState.ERROR)
        assertEquals(1,result.missingDispatchedKeys)
        assertEquals(1,result.unattemptedKeys)
        assertFalse(result.passed)
    }
    @Test fun skippedEventIsNotCountedAsAcceptedOrReceived() {
        val result=TestMeasurement.calculate(score(0),listOf(attempt(0,100,0,TraceKind.SKIPPED)),emptyList(),PlaybackState.COMPLETED)
        assertEquals(1,result.skippedEvents)
        assertEquals(0,result.dispatchedKeys)
        assertEquals(1,result.unattemptedKeys)
        assertNull(result.averageDispatchLatenessMs)
        assertFalse(result.passed)
    }
    @Test fun laterRepeatCannotCoverMissingEarlierKey() {
        val result=TestMeasurement.calculate(score(0,100),listOf(attempt(0,100),attempt(1,200)),
            listOf(touch(0,220)),PlaybackState.COMPLETED)
        assertEquals(1,result.matchedKeys)
        assertEquals(1,result.missingDispatchedKeys)
        assertFalse(result.passed)
    }
    @Test fun wrongAndExtraKeysAreNotSuccess() {
        val result=TestMeasurement.calculate(score(0),listOf(attempt(0,100)),
            listOf(touch(1,120),touch(0,130),touch(0,140)),PlaybackState.COMPLETED)
        assertEquals(1,result.matchedKeys)
        assertEquals(2,result.unexpectedDowns)
        assertFalse(result.passed)
    }
    @Test fun upEventsDoNotDoubleCountAndCancelledInputFails() {
        val traces=listOf(attempt(0,100),attempt(0,150,kind=TraceKind.CANCELLED))
        val result=TestMeasurement.calculate(score(0),traces,listOf(touch(0,120),touch(0,140,action=PadAction.UP),
            touch(0,145,action=PadAction.CANCEL)),PlaybackState.ERROR)
        assertEquals(1,result.receivedDowns)
        assertEquals(1,result.cancelledGestures)
        assertEquals(1,result.touchCancels)
        assertFalse(result.passed)
    }
    @Test fun noMetricsInventedWhenNothingArrives() {
        val result=TestMeasurement.calculate(score(0),emptyList(),emptyList(),PlaybackState.IDLE)
        assertNull(result.maxReceiveLatenessMs)
        assertNull(result.maxDispatchLatenessMs)
        assertFalse(result.passed)
    }
    @Test fun uptimeIsNotSubtractedFromElapsedClock() {
        val sample=touch(0,120).copy(eventUptimeNanos=9_999_999_999_999)
        val result=TestMeasurement.calculate(score(0),listOf(attempt(0,100)),listOf(sample),PlaybackState.COMPLETED)
        assertEquals(20.0,result.averageReceiveLatenessMs!!,0.0)
    }
    @Test fun receivedAfterWindowAndBeforeDispatchIsUnexpected() {
        val result=TestMeasurement.calculate(score(0),listOf(attempt(0,100)),
            listOf(touch(0,50),touch(0,1200)),PlaybackState.COMPLETED)
        assertEquals(0,result.matchedKeys)
        assertEquals(2,result.unexpectedDowns)
    }
    @Test fun stoppedRunCannotPassEvenWithAllKeys() {
        val result=TestMeasurement.calculate(score(0),listOf(attempt(0,100)),listOf(touch(0,120)),PlaybackState.IDLE)
        assertFalse(result.passed)
    }
    @Test fun generatedScoresCoverKeysAndIntervalsWithoutThirdPartyMaterial() {
        for(preset in TestPreset.entries) {
            val score=TestScores.create(preset)
            assertTrue(score.events.first().timeMs>=500)
            assertTrue(score.events.zipWithNext().all { it.first.timeMs<it.second.timeMs })
        }
        assertEquals((0..14).toSet(),TestScores.create(TestPreset.ALL_KEYS).events.flatMap { it.notes }.map { it.key }.toSet())
        assertEquals(20,TestScores.create(TestPreset.CHORDS).noteCount)
        assertEquals(3,TestScores.create(TestPreset.CHORDS).events.maxOf { it.notes.size })
        assertTrue(TestScores.create(TestPreset.REPEAT_50).events.zipWithNext().all { it.second.timeMs-it.first.timeMs==50L })
    }
}

