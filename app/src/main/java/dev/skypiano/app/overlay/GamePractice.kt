package dev.skypiano.app.overlay

import android.os.SystemClock
import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.practice.PRACTICE_SPEEDS
import dev.skypiano.app.practice.PracticeFrame
import dev.skypiano.app.practice.PracticePhase
import dev.skypiano.app.practice.PracticeSession
import dev.skypiano.app.touch.KeyLayout
import dev.skypiano.app.touch.PianoAccessibilityService.WindowIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

internal class GamePractice(
    private val scope: CoroutineScope,
    private val controller: OverlayWindowController,
    private val targetIsCurrent: (WindowIdentity) -> Boolean,
    private val onChanged: () -> Unit,
    private val message: (String) -> Unit,
    private val onUnavailable: (String) -> Unit
) {
    private class Run(
        val target: WindowIdentity,
        val layout: KeyLayout,
        score: MusicScore
    ) {
        val session = PracticeSession(score, SystemClock::elapsedRealtimeNanos)
        var frame: PracticeFrame = session.frame()
        var loop = false
        var from = 0
        var until = RANGE_STEPS
        private fun time(progress: Int) = session.durationMs * progress / RANGE_STEPS
        val startMs get() = time(from)
        val endMs get() = time(until)
        val validLoop get() = session.canLoop(startMs, endMs)
        val setup get() = frame.phase == PracticePhase.READY || frame.phase == PracticePhase.FINISHED
        val running get() = frame.phase == PracticePhase.COUNTDOWN || frame.phase == PracticePhase.PLAYING
    }

    private var run: Run? = null
    private var ticker: Job? = null
    val isOpen get() = run != null
    val snapshot: OverlayPracticeSnapshot?
        get() = run?.let { active ->
            val frame = active.frame
            val status = when (frame.phase) {
                PracticePhase.READY -> if (active.loop && !active.validLoop) "选段内没有音符" else "金圈当前 · 蓝圈下一组"
                PracticePhase.COUNTDOWN -> "准备  ${frame.countdownSeconds}"
                PracticePhase.PLAYING -> "跟练  ${timeLabel(frame.positionMs)}"
                PracticePhase.PAUSED -> frame.countdownSeconds?.let { "已暂停 · 倒计时 $it" }
                    ?: "已暂停  ${timeLabel(frame.positionMs)}"
                PracticePhase.FINISHED -> "跟练结束"
            }
            val action = when (frame.phase) {
                PracticePhase.READY -> "开始"
                PracticePhase.COUNTDOWN, PracticePhase.PLAYING -> "暂停"
                PracticePhase.PAUSED -> "继续"
                PracticePhase.FINISHED -> "重练"
            }
            OverlayPracticeSnapshot(
                status, action, !active.setup || !active.loop || active.validLoop,
                "${active.session.speed}×", active.setup, active.loop, active.from, active.until, RANGE_STEPS,
                "${timeLabel(active.startMs)} – ${timeLabel(active.endMs)}"
            )
        }

    fun open(target: WindowIdentity, score: MusicScore, layout: KeyLayout) {
        if (isOpen || !targetIsCurrent(target)) return
        val active = Run(target, layout, score)
        run = active
        onChanged()
        restartTicker(active)
    }

    private fun restartTicker(active: Run) {
        ticker?.cancel()
        ticker = scope.launch {
            var lastFocusCheck = 0L
            while (isActive && run === active) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastFocusCheck >= 250) {
                    lastFocusCheck = now
                    if (!targetIsCurrent(active.target) || !controller.isControlsShown) {
                        onUnavailable("focus-or-panel-lost")
                        close()
                        return@launch
                    }
                }
                if (active.running) refresh(active)
                delay(if (active.running) 16 else 200)
            }
        }
    }

    fun windowChanged() {
        val active = run ?: return
        if (!targetIsCurrent(active.target)) {
            onUnavailable("window-changed")
            close()
        }
    }

    fun action() {
        val active = run ?: return
        if (!targetIsCurrent(active.target)) {
            onUnavailable("action-focus-changed")
            close()
            return message("光遇窗口已变化，请重新打开跟练")
        }
        when (active.frame.phase) {
            PracticePhase.COUNTDOWN, PracticePhase.PLAYING -> active.session.pause()
            PracticePhase.PAUSED -> {
                if (covered(active)) return
                active.session.resume()
            }
            PracticePhase.READY, PracticePhase.FINISHED -> {
                if (active.loop && !active.validLoop) return
                if (covered(active)) return
                if (!controller.showPracticeGuide(active.layout)) {
                    onUnavailable("guide-show-failed")
                    return message(controller.lastError ?: "无法显示跟练提示")
                }
                active.session.start(if (active.loop) active.startMs..active.endMs else null)
            }
        }
        refresh(active)
        // Wake immediately after a pause or resume instead of waiting for the idle focus poll.
        restartTicker(active)
    }

    fun speed() {
        val active = run ?: return
        val index = PRACTICE_SPEEDS.indexOf(active.session.speed)
        active.session.setSpeed(PRACTICE_SPEEDS[(index + 1) % PRACTICE_SPEEDS.size])
        refresh(active)
        onChanged()
    }

    fun toggleLoop() {
        val active = run ?: return
        if (!active.setup) return
        active.loop = !active.loop
        onChanged()
    }

    fun setRange(edge: OverlayRangeEdge, progress: Int) {
        val active = run ?: return
        if (!active.setup || !active.loop) return
        if (edge == OverlayRangeEdge.START) active.from = progress.coerceIn(0, active.until - 1)
        else active.until = progress.coerceIn(active.from + 1, RANGE_STEPS)
        onChanged()
    }

    fun close() {
        if (run == null) return
        run = null
        ticker?.cancel()
        ticker = null
        controller.hidePracticeGuide()
        onChanged()
    }

    private fun refresh(active: Run) {
        val old = active.frame
        active.frame = active.session.frame()
        if (active.frame.phase == PracticePhase.FINISHED) controller.hidePracticeGuide()
        else controller.updatePracticeGuide(active.frame)
        val frame = active.frame
        if (old.phase != frame.phase || old.countdownSeconds != frame.countdownSeconds ||
            old.positionMs / 100 != frame.positionMs / 100) onChanged()
    }

    private fun covered(active: Run): Boolean {
        if (active.layout.points.none { controller.controlsCover(it.x, it.y) }) return false
        onUnavailable("keys-covered")
        message("请拖动悬浮窗，让开琴键后再跟练")
        return true
    }

    companion object {
        const val RANGE_STEPS = 1000
        private fun timeLabel(ms: Long): String =
            String.format(Locale.ROOT, "%d:%02d.%d", ms / 60_000, ms / 1000 % 60, ms / 100 % 10)
    }
}
