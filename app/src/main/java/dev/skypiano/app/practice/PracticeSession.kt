package dev.skypiano.app.practice

import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.player.MonotonicClock
import dev.skypiano.app.player.PlaybackTimeline
import kotlin.math.ceil

internal val PRACTICE_SPEEDS = listOf(1.0, 0.75, 0.5, 0.25)

internal enum class PracticePhase { READY, COUNTDOWN, PLAYING, PAUSED, FINISHED }

internal data class PracticeFrame(
    val phase: PracticePhase,
    val positionMs: Long,
    val countdownSeconds: Int?,
    val currentKeys: List<Int>,
    val nextKeys: List<Int>
)

internal class PracticeSession(private val score: MusicScore, clock: MonotonicClock) {
    private val timeline = PlaybackTimeline(clock)
    val durationMs = score.durationMs
    private var stage = PracticePhase.READY
    private var fromMs = 0L
    private var untilMs = durationMs
    private var repeat = false
    private var first = 0
    private var endExclusive = score.events.size
    var speed: Double = 1.0
        private set

    /** The start is included and the end is excluded, so boundary chords are never doubled. */
    fun canLoop(start: Long, end: Long): Boolean =
        start >= 0 && end <= durationMs && start < end &&
            lowerBound(start) < lowerBound(end)

    fun start(loop: LongRange? = null, startAtMs: Long = 0): Boolean {
        if (stage == PracticePhase.COUNTDOWN || stage == PracticePhase.PLAYING) return false
        if (loop != null && !canLoop(loop.first, loop.last)) return false
        val start = loop?.first ?: startAtMs
        if (start < 0 || start >= durationMs) return false
        val firstEvent = lowerBound(start)
        if (firstEvent == score.events.size) return false
        fromMs = start
        untilMs = loop?.last ?: durationMs
        repeat = loop != null
        first = firstEvent
        endExclusive = lowerBound(untilMs)
        stage = PracticePhase.COUNTDOWN
        timeline.reset()
        return true
    }

    fun setSpeed(value: Double) {
        require(value.isFinite() && value in 0.25..1.0)
        speed = value
        if (stage == PracticePhase.PLAYING) timeline.setSpeed(value)
    }

    fun pause() {
        frame()
        if (timeline.isRunning) timeline.pause()
    }

    fun resume() {
        if (stage == PracticePhase.COUNTDOWN || stage == PracticePhase.PLAYING) timeline.resume()
    }

    fun stop() {
        timeline.pause()
        stage = PracticePhase.READY
        fromMs = 0
        untilMs = durationMs
        repeat = false
        first = 0
        endExclusive = score.events.size
    }

    fun frame(): PracticeFrame {
        var position = timeline.positionMs()
        if (stage == PracticePhase.COUNTDOWN && position >= COUNTDOWN_MS) {
            val elapsedAfterCountdown = (position - COUNTDOWN_MS) * speed
            stage = PracticePhase.PLAYING
            timeline.reset(speed, fromMs + elapsedAfterCountdown)
            position = timeline.positionMs()
        }

        if (stage == PracticePhase.PLAYING && position >= untilMs) {
            if (repeat) {
                position = fromMs + (position - fromMs) % (untilMs - fromMs)
                timeline.reset(speed, position)
            } else {
                timeline.pause()
                stage = PracticePhase.FINISHED
            }
        }
        val visiblePhase = if ((stage == PracticePhase.COUNTDOWN || stage == PracticePhase.PLAYING) &&
            !timeline.isRunning) PracticePhase.PAUSED else stage
        if (stage == PracticePhase.COUNTDOWN) {
            return PracticeFrame(visiblePhase, fromMs, ceil((COUNTDOWN_MS - position) / 1000).toInt(),
                emptyList(), keysAt(first))
        }
        if (stage != PracticePhase.PLAYING) {
            return PracticeFrame(visiblePhase, if (stage == PracticePhase.FINISHED) untilMs else fromMs,
                null, emptyList(), if (stage == PracticePhase.READY) keysAt(first) else emptyList())
        }

        val wholeMs = position.toLong()
        val following = lowerBound(wholeMs + 1).coerceIn(first, endExclusive)
        val currentIndex = following - 1
        val current = if (currentIndex < first) emptyList() else {
            val event = score.events[currentIndex]
            val lastRelease = event.notes.maxOf { it.timeMs + it.durationMs }
            if (wholeMs < maxOf(lastRelease, event.timeMs + MIN_PREVIEW_MS)) keysAt(currentIndex) else emptyList()
        }
        val next = when {
            following < endExclusive -> keysAt(following)
            repeat -> keysAt(first)
            else -> emptyList()
        }
        return PracticeFrame(visiblePhase, wholeMs, null, current, next)
    }

    private fun keysAt(index: Int): List<Int> = score.events[index].notes.map { it.key }

    private fun lowerBound(time: Long): Int {
        val index = score.events.binarySearchBy(time) { it.timeMs }
        return if (index >= 0) index else -index - 1
    }

    private companion object {
        const val COUNTDOWN_MS = 3_000.0
        const val MIN_PREVIEW_MS = 100L
    }
}
