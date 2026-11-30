package dev.skypiano.app.player

import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.touch.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

/** One actor owns all state. Android injection must be wrapped in a shared SerializedTouchDispatcher. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackEngine(
    scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val touch: TouchDispatcher,
    private val policy: PlaybackPolicy = PlaybackPolicy(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private sealed interface Command {
        data class Start(val score: MusicScore, val layout: KeyLayout, val speed: Double, val positionMs: Long) : Command
        data object Pause : Command
        data object Resume : Command
        data object Stop : Command
        data class Speed(val value: Double) : Command
        data class SafetyStop(val reason: String) : Command
        data object Close : Command
        /** A seek supersedes any previously queued seek in the same session. */
        data class Seek(val positionMs: Long, val isCurrent: () -> Boolean) : Command
        data class Finished(val token: Long, val result: TouchResult, val receivedNanos: Long) : Command
    }
    private data class Envelope(val command: Command, val reply: CompletableDeferred<Boolean>? = null)
    private data class Flight(
        val token: Long, val index: Int, val songTime: Long, val target: Long,
        val deadline: Long, val duration: Long, val playedKeys: List<Int>?, val timedOut: Boolean = false
    )
    private val commands = Channel<Envelope>(Channel.UNLIMITED)
    private val mutableState = MutableStateFlow(PlaybackSnapshot())
    val state: StateFlow<PlaybackSnapshot> = mutableState.asStateFlow()
    private val mutableTraces = MutableSharedFlow<PlaybackTrace>(
        extraBufferCapacity = 128, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    /** Bounded diagnostic stream; consumers must persist it if they need a full session history. */
    val traces: SharedFlow<PlaybackTrace> = mutableTraces.asSharedFlow()
    private val timeline = PlaybackTimeline(clock)
    private val planner = GesturePlanner(policy.maxTouchDurationMs)
    private var status = PlaybackState.IDLE
    private var score: MusicScore? = null
    private var layout: KeyLayout? = null
    private var nextIndex = 0
    private var session = 0L
    private var token = 0L
    private var flight: Flight? = null
    private var queuedSeek: Command.Seek? = null
    private var dispatched = 0
    private var skipped = 0
    private var trimmedNotes = 0
    private var failure: PlaybackFailure? = null
    private var closeRequested = false
    @Volatile private var closed = false

    private val runner = scope.launch(dispatcher) {
        try {
            while (isActive) {
                tick()
                if (closeRequested && flight == null) break
                val needsTick = status == PlaybackState.PLAYING || flight?.timedOut == false
                if (needsTick) {
                    select<Unit> {
                        commands.onReceive { handle(it) }
                        onTimeout(policy.tickMs) { }
                    }
                } else handle(commands.receive())
            }
        } finally {
            closed = true
            commands.close()
            if (!closeRequested) {
                fail(PlaybackError.SAFETY_STOP, "播放任务已退出，未确认结束的手势仍被隔离")
                publish()
            }
            while (true) {
                val pending = commands.tryReceive().getOrNull() ?: break
                pending.reply?.complete(false)
            }
        }
    }

    suspend fun start(score: MusicScore, layout: KeyLayout, speed: Double = 1.0, positionMs: Long = 0): Boolean =
        ask(Command.Start(score, layout, speed, positionMs))
    suspend fun pause(): Boolean = ask(Command.Pause)
    suspend fun resume(): Boolean = ask(Command.Resume)
    suspend fun stop(): Boolean = ask(Command.Stop)
    suspend fun setSpeed(value: Double): Boolean = ask(Command.Speed(value))
    /** Host calls this for rotation, leaving the allowed target or other safety events. */
    suspend fun stopForSafety(reason: String): Boolean = ask(Command.SafetyStop(reason))
    /** CLAUDE_TASK_MAIN_NAV_AND_SEEK:跳转到曲目内的新位置(毫秒),由调用方保证在曲目范围内。 */
    suspend fun seek(positionMs: Long, isCurrent: () -> Boolean = { true }): Boolean =
        ask(Command.Seek(positionMs, isCurrent))
    /** Stop scheduling and reject new commands. Does not pretend to cancel an Android gesture. */
    suspend fun close(): Boolean = ask(Command.Close)
    suspend fun awaitClosed() { runner.join() }

    private suspend fun ask(command: Command): Boolean {
        if (closed || !runner.isActive) return false
        val reply = CompletableDeferred<Boolean>()
        return try {
            commands.send(Envelope(command, reply))
            reply.await()
        } catch (_: ClosedSendChannelException) { false }
    }

    private fun handle(envelope: Envelope) {
        val command = envelope.command
        if (command is Command.Finished) {
            finish(command.token, command.result, command.receivedNanos)
            return
        }
        if (closeRequested) {
            envelope.reply?.complete(false)
            return
        }
        val accepted = when (command) {
            is Command.Start -> startInternal(command)
            Command.Pause -> if (status == PlaybackState.PLAYING) {
                timeline.pause()
                status = if (flight == null) PlaybackState.PAUSED else PlaybackState.PAUSING
                true
            } else false
            Command.Resume -> if (status == PlaybackState.PAUSED) {
                if (!touch.isAvailable) {
                    fail(PlaybackError.UNAVAILABLE, "无障碍服务不可用")
                    false
                } else {
                    timeline.resume()
                    status = PlaybackState.PLAYING
                    true
                }
            } else false
            Command.Stop -> {
                queuedSeek = null
                timeline.pause()
                status = if (flight == null) PlaybackState.IDLE else PlaybackState.STOPPING
                failure = null
                true
            }
            is Command.Speed -> if (status in setOf(PlaybackState.PLAYING, PlaybackState.PAUSED, PlaybackState.PAUSING)
                && command.value.isFinite() && command.value in 0.1..4.0) {
                timeline.setSpeed(command.value)
                true
            } else false
            is Command.SafetyStop -> {
                fail(PlaybackError.SAFETY_STOP, command.reason.ifBlank { "已安全停止" })
                true
            }
            Command.Close -> {
                closeRequested = true
                queuedSeek = null
                timeline.pause()
                status = if (flight == null) PlaybackState.IDLE else PlaybackState.STOPPING
                true
            }
            is Command.Seek -> seekInternal(command)
            is Command.Finished -> false
        }
        publish()
        envelope.reply?.complete(accepted)
    }

    private fun startInternal(command: Command.Start): Boolean {
        if (flight != null || status !in setOf(PlaybackState.IDLE, PlaybackState.COMPLETED, PlaybackState.ERROR)) return false
        if (!command.speed.isFinite() || command.speed !in 0.1..4.0) {
            fail(PlaybackError.INVALID_REQUEST, "播放速度必须在0.1～4倍之间")
            return false
        }
        if (!touch.isAvailable) {
            fail(PlaybackError.UNAVAILABLE, "请先手动开启无障碍服务")
            return false
        }
        status = PlaybackState.PREPARING
        publish()
        try {
            // Defensive snapshots: callers changing their lists cannot alter an active session.
            val frozen = command.score.copy(events = command.score.events.map { it.copy(notes = it.notes.toList()) })
            val frozenLayout = command.layout.copy(points = command.layout.points.toList())
            require(frozen.durationMs <= 86_400_000L) { "演奏时间超过24小时限制" }
            score = frozen
            layout = frozenLayout
        } catch (_: IllegalArgumentException) {
            fail(PlaybackError.INVALID_REQUEST, "曲谱或琴键布局不符合演奏限制")
            return false
        }
        session++
        queuedSeek = null
        dispatched = 0
        skipped = 0
        trimmedNotes = 0
        failure = null
        timeline.reset(command.speed)
        moveTo(checkNotNull(score), command.positionMs)
        status = PlaybackState.PLAYING
        return true
    }

    private fun seekInternal(command: Command.Seek): Boolean {
        if (!command.isCurrent()) return false
        val currentScore = score ?: return false
        if (status !in setOf(PlaybackState.PLAYING, PlaybackState.PAUSING, PlaybackState.PAUSED, PlaybackState.COMPLETED)) return false
        if (flight != null) {
            queuedSeek = command
            return true
        }
        moveTo(currentScore, command.positionMs)
        if (timeline.positionMs() >= currentScore.durationMs) {
            timeline.pause()
            status = PlaybackState.COMPLETED
        } else if (status == PlaybackState.COMPLETED) {
            timeline.pause()
            status = PlaybackState.PAUSED
        }
        failure = null
        return true
    }

    private fun moveTo(currentScore: MusicScore, positionMs: Long) {
        val target = positionMs.coerceIn(0, currentScore.durationMs)
        timeline.seekTo(target.toDouble())
        nextIndex = if (target == currentScore.durationMs) currentScore.events.size
            else currentScore.events.indexOfFirst { it.timeMs >= target }.let { if (it < 0) currentScore.events.size else it }
    }

    private fun tick() {
        val now = clock.nowNanos()
        flight?.let { current ->
            if (!current.timedOut && now >= current.deadline) {
                flight = current.copy(timedOut = true)
                trace(current, TraceKind.CALLBACK_TIMEOUT, now)
                fail(PlaybackError.CALLBACK_TIMEOUT, "手势回调超时，已停止并等待在途手势确认结束")
            }
        }
        if (status != PlaybackState.PLAYING) {
            publish()
            return
        }
        if (!touch.isAvailable) {
            fail(PlaybackError.UNAVAILABLE, "无障碍服务连接已丢失")
            publish()
            return
        }
        val currentScore = score ?: return
        while (flight == null && nextIndex < currentScore.events.size) {
            val index = nextIndex
            val event = currentScore.events[index]
            val target = timeline.targetNanos(event.timeMs)
            val actual = clock.nowNanos()
            if (actual < target) break
            if (actual - target > policy.maxLatenessMs * 1_000_000) {
                skipped++
                nextIndex++
                mutableTraces.tryEmit(PlaybackTrace(session, index, event.timeMs, TraceKind.SKIPPED, target, actual))
                continue
            }
            val plan = try {
                planner.plan(event, layout!!, timeline.speed, currentScore.events.getOrNull(index + 1)?.timeMs, touch.limits)
            } catch (_: IllegalArgumentException) {
                fail(PlaybackError.INVALID_REQUEST, "第 ${index + 1} 组音符的时长或定位无效")
                break
            }
            val omitted = event.notes.size - plan.strokes.size
            val submittedAt = clock.nowNanos()
            val pending = Flight(
                ++token, index, event.timeMs, target,
                submittedAt + (plan.durationMs + policy.callbackGraceMs) * 1_000_000, plan.durationMs,
                if (omitted > 0) plan.strokes.map { it.key } else null
            )
            flight = pending
            val accepted = touch.dispatch(plan) { result ->
                commands.trySend(Envelope(Command.Finished(pending.token, result, clock.nowNanos())))
            }
            if (!accepted) {
                flight = null
                trace(pending, TraceKind.REJECTED, clock.nowNanos())
                fail(PlaybackError.DISPATCH_REJECTED, "系统未接受手势或已有手势占用，已停止")
                break
            }
            dispatched++
            trimmedNotes += omitted
            nextIndex++
            trace(pending, TraceKind.DISPATCHED, submittedAt)
        }
        if (status == PlaybackState.PLAYING && nextIndex == currentScore.events.size &&
            flight == null && timeline.positionMs() >= currentScore.durationMs) {
            timeline.pause()
            status = PlaybackState.COMPLETED
        }
        publish()
    }

    private fun finish(resultToken: Long, result: TouchResult, receivedNanos: Long) {
        val current = flight?.takeIf { it.token == resultToken } ?: return
        trace(current, when (result) {
            TouchResult.COMPLETED -> TraceKind.COMPLETED
            TouchResult.CANCELLED -> TraceKind.CANCELLED
            TouchResult.SERVICE_LOST -> TraceKind.SERVICE_LOST
        }, receivedNanos)
        if (result.drained) flight = null
        if (!result.drained) {
            flight = current.copy(timedOut = true)
            fail(PlaybackError.UNAVAILABLE, "服务断开，手势结束状态不明，已阻止后续派发")
        } else if (status == PlaybackState.STOPPING) {
            status = PlaybackState.IDLE
        } else if (status == PlaybackState.PAUSING && result == TouchResult.COMPLETED) {
            status = PlaybackState.PAUSED
        } else if (result == TouchResult.CANCELLED && status != PlaybackState.ERROR) {
            fail(PlaybackError.GESTURE_CANCELLED, "手势被系统取消，已停止演奏")
        }
        val target = queuedSeek
        queuedSeek = null
        if (target != null && result == TouchResult.COMPLETED && touch.isAvailable) seekInternal(target)
        publish()
    }

    private fun fail(kind: PlaybackError, message: String) {
        queuedSeek = null
        timeline.pause()
        status = PlaybackState.ERROR
        failure = PlaybackFailure(kind, message)
    }
    private fun publish() {
        val total = score?.durationMs ?: 0
        mutableState.value = PlaybackSnapshot(
            status, session,
            if (status == PlaybackState.IDLE) 0 else timeline.positionMs().toLong().coerceIn(0, total),
            total, timeline.speed, dispatched, skipped, flight != null, failure, trimmedNotes
        )
    }
    private fun trace(current: Flight, kind: TraceKind, actual: Long) {
        mutableTraces.tryEmit(PlaybackTrace(
            session, current.index, current.songTime, kind, current.target, actual, current.duration, current.playedKeys
        ))
    }
}


