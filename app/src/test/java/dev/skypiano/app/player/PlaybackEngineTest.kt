package dev.skypiano.app.player

import dev.skypiano.app.music.*
import dev.skypiano.app.touch.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackEngineTest {
    private data class Call(val atMs: Long, val plan: GesturePlan, val finish: (TouchResult)->Unit)
    private class Backend(private val test: TestScope) : TouchDispatcher {
        override var isAvailable = true
        override var limits = TouchLimits(20,60_000)
        val calls = mutableListOf<Call>()
        var automatic = true
        var extraLagMs = 0L
        var reject = false
        override fun dispatch(plan: GesturePlan, onResult: (TouchResult)->Unit): Boolean {
            if (reject || !isAvailable) return false
            calls += Call(test.testScheduler.currentTime, plan, onResult)
            if (automatic) test.backgroundScope.launch {
                delay(plan.durationMs + extraLagMs)
                onResult(TouchResult.COMPLETED)
            }
            return true
        }
    }
    private class Fixture(val test: TestScope, policy: PlaybackPolicy = PlaybackPolicy()) {
        val backend = Backend(test)
        val gate = SerializedTouchDispatcher(backend)
        val clock = MonotonicClock { test.testScheduler.currentTime * 1_000_000 }
        val dispatcher = StandardTestDispatcher(test.testScheduler)
        val engine = PlaybackEngine(test.backgroundScope,clock,gate,policy,dispatcher)
        val layout = KeyLayout(500,300,(0..14).map { TouchPoint(50f+(it%5)*100,50f+(it/5)*100) })
        fun score(vararg times: Long, duration: Long = 10) = MusicScore(
            "test", times.map { MusicEvent(it,listOf(MusicNote(0,it,duration))) }
        )
    }

    @Test fun runsCompleteScoreAndEmitsTrace() = runTest {
        val f=Fixture(this)
        val traces=mutableListOf<PlaybackTrace>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { f.engine.traces.collect { traces += it } }
        assertTrue(f.engine.start(f.score(0,100,200),f.layout))
        advanceTimeBy(300); runCurrent()
        assertEquals(PlaybackState.COMPLETED,f.engine.state.value.state)
        assertEquals(3,f.engine.state.value.dispatchedEvents)
        assertEquals(210,f.engine.state.value.positionMs)
        assertEquals(3,traces.count { it.kind==TraceKind.DISPATCHED })
        assertEquals(3,traces.count { it.kind==TraceKind.COMPLETED })
    }

    @Test fun callbackOverheadDoesNotAccumulateIntoSongTime() = runTest {
        val f=Fixture(this)
        f.backend.extraLagMs=7
        val times=(0..299).map { it*100L }
        f.engine.start(f.score(*times.toLongArray()),f.layout)
        advanceTimeBy(30_100); runCurrent()
        assertEquals(300,f.backend.calls.size)
        f.backend.calls.zip(times).forEach { (call,target) -> assertTrue("late at $target: ${call.atMs}",call.atMs-target in 0..10) }
        assertEquals(PlaybackState.COMPLETED,f.engine.state.value.state)
    }

    @Test fun pauseFreezesAtRequestAndWaitsForInFlightGesture() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        f.engine.start(f.score(0,200),f.layout); runCurrent()
        advanceTimeBy(50)
        assertTrue(f.engine.pause())
        assertEquals(PlaybackState.PAUSING,f.engine.state.value.state)
        advanceTimeBy(500); runCurrent()
        assertEquals(50,f.engine.state.value.positionMs)
        f.backend.calls[0].finish(TouchResult.COMPLETED); runCurrent()
        assertEquals(PlaybackState.PAUSED,f.engine.state.value.state)
        advanceTimeBy(500)
        assertTrue(f.engine.resume())
        advanceTimeBy(149); runCurrent()
        assertEquals(1,f.backend.calls.size)
        advanceTimeBy(1); runCurrent()
        assertEquals(2,f.backend.calls.size)
        assertEquals(1200,f.backend.calls[1].atMs)
    }

    @Test fun pausedSpeedChangeDoesNotMovePosition() = runTest {
        val f=Fixture(this)
        f.engine.start(f.score(1000),f.layout)
        advanceTimeBy(200)
        f.engine.pause()
        assertEquals(PlaybackState.PAUSED,f.engine.state.value.state)
        assertTrue(f.engine.setSpeed(2.0))
        advanceTimeBy(1000)
        assertEquals(200,f.engine.state.value.positionMs)
        f.engine.resume()
        advanceTimeBy(410); runCurrent()
        assertEquals(1,f.backend.calls.size)
        assertEquals(1600,f.backend.calls[0].atMs)
    }

    @Test fun liveSpeedChangeReanchorsFutureTargets() = runTest {
        val f=Fixture(this)
        f.engine.start(f.score(1000),f.layout)
        advanceTimeBy(250)
        f.engine.setSpeed(2.0)
        assertEquals(250,f.engine.state.value.positionMs)
        advanceTimeBy(400); runCurrent()
        assertEquals(1,f.backend.calls.size)
        assertTrue(f.backend.calls[0].atMs in 625..635)
    }

    @Test fun stopRejectsRestartUntilDrainAndIgnoresOldCallbacks() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        val score=f.score(0,100)
        f.engine.start(score,f.layout); runCurrent()
        val old=f.backend.calls[0].finish
        f.engine.stop()
        assertEquals(PlaybackState.STOPPING,f.engine.state.value.state)
        assertFalse(f.engine.start(score,f.layout))
        old(TouchResult.COMPLETED); runCurrent()
        assertEquals(PlaybackState.IDLE,f.engine.state.value.state)
        assertTrue(f.engine.start(score,f.layout)); runCurrent()
        assertEquals(2,f.engine.state.value.sessionId)
        old(TouchResult.CANCELLED); runCurrent()
        assertEquals(PlaybackState.PLAYING,f.engine.state.value.state)
        assertTrue(f.engine.state.value.inFlight)
        assertTrue(f.gate.isBusy)
    }

    @Test fun stopBeforeFutureEventPreventsAnyInjection() = runTest {
        val f=Fixture(this)
        f.engine.start(f.score(100),f.layout)
        f.engine.stop()
        advanceTimeBy(1000); runCurrent()
        assertEquals(PlaybackState.IDLE,f.engine.state.value.state)
        assertTrue(f.backend.calls.isEmpty())
    }

    @Test fun simultaneousStartsAdmitExactlyOneSession() = runTest {
        val f=Fixture(this)
        val results=awaitAll(
            async { f.engine.start(f.score(1000),f.layout) },
            async { f.engine.start(f.score(1000),f.layout) }
        )
        assertEquals(1,results.count { it })
        assertEquals(1,f.engine.state.value.sessionId)
    }

    @Test fun cancelledGestureStopsRemainingScore() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        f.engine.start(f.score(0,100),f.layout); runCurrent()
        f.backend.calls[0].finish(TouchResult.CANCELLED); runCurrent()
        advanceTimeBy(500); runCurrent()
        assertEquals(PlaybackState.ERROR,f.engine.state.value.state)
        assertEquals(PlaybackError.GESTURE_CANCELLED,f.engine.state.value.failure?.kind)
        assertFalse(f.engine.state.value.inFlight)
        assertEquals(1,f.backend.calls.size)
    }

    @Test fun missingCallbackErrorsAndRetainsGateUntilLateTerminalResult() = runTest {
        val f=Fixture(this,PlaybackPolicy(callbackGraceMs=30))
        f.backend.automatic=false
        f.engine.start(f.score(0,100),f.layout); runCurrent()
        advanceTimeBy(50); runCurrent()
        assertEquals(PlaybackError.CALLBACK_TIMEOUT,f.engine.state.value.failure?.kind)
        assertTrue(f.engine.state.value.inFlight)
        assertFalse(f.engine.start(f.score(0),f.layout))
        assertTrue(f.gate.isBusy)
        f.backend.calls[0].finish(TouchResult.COMPLETED); runCurrent()
        assertFalse(f.engine.state.value.inFlight)
        assertEquals(PlaybackState.ERROR,f.engine.state.value.state)
        assertTrue(f.engine.start(f.score(0),f.layout))
    }

    @Test fun serviceLossWithUnknownGestureCannotBeBypassedByNewEngine() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        f.engine.start(f.score(0),f.layout); runCurrent()
        f.backend.calls[0].finish(TouchResult.SERVICE_LOST); runCurrent()
        assertEquals(PlaybackState.ERROR,f.engine.state.value.state)
        assertTrue(f.engine.state.value.inFlight)
        val another=PlaybackEngine(backgroundScope,f.clock,f.gate,dispatcher=f.dispatcher)
        another.start(f.score(0),f.layout); runCurrent()
        assertEquals(PlaybackError.DISPATCH_REJECTED,another.state.value.failure?.kind)
        assertEquals(1,f.backend.calls.size)
    }

    @Test fun unavailableServiceFailsBeforeInjectionAndWhileWaiting() = runTest {
        val f=Fixture(this)
        f.backend.isAvailable=false
        assertFalse(f.engine.start(f.score(100),f.layout))
        assertEquals(PlaybackError.UNAVAILABLE,f.engine.state.value.failure?.kind)
        f.backend.isAvailable=true
        f.engine.start(f.score(100),f.layout)
        advanceTimeBy(20)
        f.backend.isAvailable=false
        advanceTimeBy(20); runCurrent()
        assertEquals(PlaybackState.ERROR,f.engine.state.value.state)
        assertTrue(f.backend.calls.isEmpty())
    }

    @Test fun resumeWithRevokedPermissionFails() = runTest {
        val f=Fixture(this)
        f.engine.start(f.score(100),f.layout)
        f.engine.pause()
        f.backend.isAvailable=false
        assertFalse(f.engine.resume())
        assertEquals(PlaybackError.UNAVAILABLE,f.engine.state.value.failure?.kind)
    }

    @Test fun rejectedSubmissionDoesNotAdvanceOrContinue() = runTest {
        val f=Fixture(this)
        f.backend.reject=true
        f.engine.start(f.score(0,100),f.layout); runCurrent()
        assertEquals(PlaybackError.DISPATCH_REJECTED,f.engine.state.value.failure?.kind)
        assertEquals(0,f.engine.state.value.dispatchedEvents)
        assertFalse(f.engine.state.value.inFlight)
        advanceTimeBy(500); runCurrent()
        assertTrue(f.backend.calls.isEmpty())
    }

    @Test fun skipsEventsOutsideLatenessBudgetRatherThanBursting() = runTest {
        val f=Fixture(this)
        f.backend.extraLagMs=150
        f.engine.start(f.score(0,100,200),f.layout)
        advanceTimeBy(400); runCurrent()
        assertEquals(listOf(0L,200L),f.backend.calls.map { it.atMs })
        assertEquals(1,f.engine.state.value.skippedEvents)
        assertEquals(PlaybackState.COMPLETED,f.engine.state.value.state)
    }

    @Test fun chordTrimmingDoesNotBlockSubsequentNotes() = runTest {
        val f = Fixture(this)
        f.backend.limits = TouchLimits(2, 1000)
        val traces = mutableListOf<PlaybackTrace>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { f.engine.traces.collect { traces += it } }
        val score = MusicScore("chord", listOf(
            MusicEvent(0, listOf(MusicNote(0, 0, 60, 15), MusicNote(1, 0, 60, 70), MusicNote(2, 0, 60, 100))),
            MusicEvent(100, listOf(MusicNote(0, 100, 60)))
        ))
        assertTrue(f.engine.start(score, f.layout))
        advanceTimeBy(300); runCurrent()
        assertEquals(listOf(listOf(1, 2), listOf(0)), f.backend.calls.map { call -> call.plan.strokes.map { it.key } })
        assertEquals(listOf(1, 2), traces.first { it.kind == TraceKind.DISPATCHED }.playedKeys)
        assertEquals(1, f.engine.state.value.trimmedNotes)
        assertEquals(PlaybackState.COMPLETED, f.engine.state.value.state)
    }

    @Test fun denseNotesKeepTheirPlaceWithMeasuredCallbackOverhead() = runTest {
        val f = Fixture(this)
        f.backend.extraLagMs = 26L
        val times = (0 until 20).map { 50L * it }
        assertTrue(f.engine.start(f.score(*times.toLongArray(), duration = 60), f.layout))
        advanceTimeBy(1200); runCurrent()
        assertEquals(20, f.backend.calls.size)
        assertTrue(f.backend.calls.dropLast(1).all { it.plan.durationMs == 25L })
        assertTrue(f.backend.calls.zip(times).all { (call, target) -> call.atMs - target in 0..30L })
        assertEquals(0, f.engine.state.value.skippedEvents)
        assertEquals(PlaybackState.COMPLETED, f.engine.state.value.state)
    }

    @Test fun safetyStopRetainsInFlightAndPreventsFurtherScheduling() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        f.engine.start(f.score(0,100),f.layout); runCurrent()
        f.engine.stopForSafety("屏幕方向改变")
        assertEquals(PlaybackError.SAFETY_STOP,f.engine.state.value.failure?.kind)
        assertTrue(f.engine.state.value.inFlight)
        advanceTimeBy(500); runCurrent()
        assertEquals(1,f.backend.calls.size)
    }

    @Test fun closeDrainsAndRejectsNewCommands() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        f.engine.start(f.score(0,100),f.layout); runCurrent()
        assertTrue(f.engine.close())
        assertEquals(PlaybackState.STOPPING,f.engine.state.value.state)
        assertFalse(f.engine.start(f.score(0),f.layout))
        f.backend.calls[0].finish(TouchResult.COMPLETED); runCurrent()
        f.engine.awaitClosed()
        assertFalse(f.engine.resume())
        assertEquals(PlaybackState.IDLE,f.engine.state.value.state)
    }

    @Test fun callerListMutationCannotChangeActiveSession() = runTest {
        val f=Fixture(this)
        val notes=mutableListOf(MusicNote(0,100,10))
        val events=mutableListOf(MusicEvent(100,notes))
        val points=f.layout.points.toMutableList()
        f.engine.start(MusicScore("mutable",events),f.layout.copy(points=points))
        notes.clear(); events.clear(); points.clear()
        advanceTimeBy(200); runCurrent()
        assertEquals(1,f.backend.calls.size)
        assertEquals(PlaybackState.COMPLETED,f.engine.state.value.state)
    }

    @Test fun cancelledOwnerStopsSchedulingButDoesNotReleasePlatformLease() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        val ownerJob=SupervisorJob(backgroundScope.coroutineContext[Job])
        val owner=CoroutineScope(ownerJob+f.dispatcher)
        val engine=PlaybackEngine(owner,f.clock,f.gate,dispatcher=f.dispatcher)
        engine.start(f.score(0,100),f.layout); runCurrent()
        ownerJob.cancel(); runCurrent()
        assertEquals(PlaybackState.ERROR,engine.state.value.state)
        assertTrue(engine.state.value.inFlight)
        assertTrue(f.gate.isBusy)
        assertFalse(engine.start(f.score(0),f.layout))
        advanceTimeBy(500); runCurrent()
        assertEquals(1,f.backend.calls.size)
        f.backend.calls[0].finish(TouchResult.COMPLETED)
        assertFalse(f.gate.isBusy)
    }

    @Test fun closeCompletesQueuedRepliesEvenBehindDuplicateCallbacks() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        // A deliberately raw fake tests engine cleanup independently of the shared gate.
        val engine=PlaybackEngine(backgroundScope,f.clock,f.backend,dispatcher=f.dispatcher)
        engine.start(f.score(0),f.layout); runCurrent()
        engine.close()
        f.backend.calls[0].finish(TouchResult.COMPLETED)
        f.backend.calls[0].finish(TouchResult.COMPLETED)
        val reply=async(start=CoroutineStart.UNDISPATCHED) { engine.resume() }
        runCurrent()
        assertFalse(withTimeout(100) { reply.await() })
        engine.awaitClosed()
    }

    @Test fun chordUsesOneBackendSubmission() = runTest {
        val f=Fixture(this)
        val score=MusicScore("chord",listOf(MusicEvent(0,listOf(MusicNote(0,0,40),MusicNote(4,0,60)))))
        f.engine.start(score,f.layout); runCurrent()
        assertEquals(1,f.backend.calls.size)
        assertEquals(listOf(0,4),f.backend.calls[0].plan.strokes.map { it.key })
        advanceTimeBy(100); runCurrent()
        assertEquals(PlaybackState.COMPLETED,f.engine.state.value.state)
    }

    @Test fun changingSpeedDoesNotCancelAlreadySubmittedGesture() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        f.engine.start(f.score(0,100,duration=60),f.layout); runCurrent()
        advanceTimeBy(20)
        f.engine.setSpeed(2.0)
        assertEquals(60,f.backend.calls[0].plan.durationMs)
        advanceTimeBy(40)
        f.backend.calls[0].finish(TouchResult.COMPLETED); runCurrent()
        assertEquals(listOf(0L,60L),f.backend.calls.map { it.atMs })
        assertEquals(30,f.backend.calls[1].plan.durationMs)
    }

    @Test fun invalidControlTransitionsDoNotCreateSession() = runTest {
        val f=Fixture(this)
        assertFalse(f.engine.pause())
        assertFalse(f.engine.resume())
        assertFalse(f.engine.setSpeed(2.0))
        assertFalse(f.engine.start(f.score(0),f.layout,Double.NaN))
        assertEquals(PlaybackError.INVALID_REQUEST,f.engine.state.value.failure?.kind)
        assertEquals(0,f.engine.state.value.sessionId)
        f.engine.start(f.score(100),f.layout)
        for (speed in listOf(0.0,5.0,Double.NaN)) assertFalse(f.engine.setSpeed(speed))
        assertEquals(1.0,f.engine.state.value.speed,0.0)
    }

    // CLAUDE_TASK_MAIN_NAV_AND_SEEK:进度条跳转的边界覆盖——未开始拒绝、裁剪到曲目范围、
    // 在途手势拒绝、暂停/完成态可跳转、向前跳过中间音符后从新位置继续派发。
    @Test fun seekRejectedBeforeFirstStart() = runTest {
        val f=Fixture(this)
        assertFalse(f.engine.seek(50))
        assertEquals(0,f.engine.state.value.positionMs)
    }

    @Test fun seekClampsToScoreRange() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        f.engine.start(f.score(0,100,200,duration=10),f.layout); runCurrent()
        // 手动完成第一个手势,确保pause()能直接落到PAUSED而不是卡在PAUSING,
        // 避免依赖自动完成的虚拟时间估算(容易因GesturePlanner的实际耗时计算产生偏差)。
        f.backend.calls[0].finish(TouchResult.COMPLETED); runCurrent()
        f.engine.pause(); runCurrent()
        assertEquals(PlaybackState.PAUSED, f.engine.state.value.state)
        assertTrue(f.engine.seek(-50))
        assertEquals(0,f.engine.state.value.positionMs)
        assertTrue(f.engine.seek(999_999))
        assertEquals(f.engine.state.value.totalMs,f.engine.state.value.positionMs)
    }

    @Test fun seekWaitsForGestureAndUsesLatestTarget() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        f.engine.start(f.score(0,100,200),f.layout); runCurrent()
        assertTrue(f.engine.state.value.inFlight)
        assertTrue(f.engine.seek(50))
        assertTrue(f.engine.seek(150))
        assertEquals(1,f.backend.calls.size)
        f.backend.calls[0].finish(TouchResult.COMPLETED)
        runCurrent()
        assertEquals(150L,f.engine.state.value.positionMs)
        advanceTimeBy(60); runCurrent()
        assertEquals(2,f.backend.calls.size)
    }

    @Test fun startFromSelectedPositionSkipsTheEarlierEvents() = runTest {
        val f=Fixture(this)
        f.engine.start(f.score(0,100,300),f.layout,positionMs=250); runCurrent()
        assertEquals(250L,f.engine.state.value.positionMs)
        assertTrue(f.backend.calls.isEmpty())
        advanceTimeBy(60); runCurrent()
        assertEquals(1,f.backend.calls.size)
    }

    @Test fun selectionChangeInvalidatesQueuedSeekBeforeCallback() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        var selectionMatches = true
        f.engine.start(f.score(0,100,200),f.layout); runCurrent()
        assertTrue(f.engine.seek(150) { selectionMatches })
        selectionMatches = false
        f.backend.calls[0].finish(TouchResult.COMPLETED)
        runCurrent()
        assertEquals(0L,f.engine.state.value.positionMs)
        assertEquals(1,f.backend.calls.size)
    }

    @Test fun safetyStopDiscardsQueuedSeek() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        f.engine.start(f.score(0,100,200),f.layout); runCurrent()
        assertTrue(f.engine.seek(150))
        assertTrue(f.engine.stopForSafety("离开演奏窗口"))
        f.backend.calls[0].finish(TouchResult.COMPLETED)
        advanceTimeBy(200); runCurrent()
        assertEquals(PlaybackState.ERROR,f.engine.state.value.state)
        assertEquals(1,f.backend.calls.size)
    }

    @Test fun seekFromCompletedReactivatesToPausedAndResumeContinues() = runTest {
        val f=Fixture(this)
        f.engine.start(f.score(0,50),f.layout)
        advanceTimeBy(200); runCurrent()
        assertEquals(PlaybackState.COMPLETED,f.engine.state.value.state)
        // 修复:原断言写成绝对值1,但backend.calls是整个测试累计的,首次自然播放完成已经
        // 产生2次派发(0ms和50ms各一次)；这里改成相对增量,只校验seek后多派发了1次。
        val callsBeforeSeek = f.backend.calls.size
        assertTrue(f.engine.seek(10))
        assertEquals(PlaybackState.PAUSED,f.engine.state.value.state)
        assertEquals(10,f.engine.state.value.positionMs)
        assertTrue(f.engine.resume())
        advanceTimeBy(91); runCurrent()
        // seeking to 10ms skips the event at time 0; only the event at time 50 is dispatched.
        assertEquals(callsBeforeSeek + 1,f.backend.calls.size)
    }

    @Test fun seekForwardSkipsPassedEventsBackwardReplaysThem() = runTest {
        val f=Fixture(this)
        f.backend.automatic=false
        f.engine.start(f.score(0,100,200,duration=10),f.layout); runCurrent()
        f.backend.calls[0].finish(TouchResult.COMPLETED); runCurrent()
        f.engine.pause(); runCurrent()
        // forward past the 100ms event: resuming should only dispatch the 200ms event next.
        assertTrue(f.engine.seek(150))
        assertTrue(f.engine.resume())
        advanceTimeBy(60); runCurrent()
        assertEquals(2,f.backend.calls.size)
        f.backend.calls[1].finish(TouchResult.COMPLETED); runCurrent()
        // backward before the 100ms event: it becomes eligible to dispatch again. The score just
        // finished (COMPLETED); seek() also accepts COMPLETED and reactivates it to PAUSED.
        assertTrue(f.engine.seek(90))
        assertEquals(PlaybackState.PAUSED,f.engine.state.value.state)
        assertTrue(f.engine.resume())
        advanceTimeBy(20); runCurrent()
        assertEquals(3,f.backend.calls.size)
    }
}


