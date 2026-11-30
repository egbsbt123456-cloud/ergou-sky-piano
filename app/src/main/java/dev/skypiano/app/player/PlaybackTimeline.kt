package dev.skypiano.app.player

import kotlin.math.ceil

fun interface MonotonicClock { fun nowNanos(): Long }

/** Continuous song position is retained when pausing or changing speed. */
class PlaybackTimeline(private val clock: MonotonicClock) {
    private var anchorNanos = clock.nowNanos()
    private var anchorSongMs = 0.0
    var speed: Double = 1.0
        private set
    var isRunning: Boolean = false
        private set

    fun positionMs(): Double = anchorSongMs + if (isRunning) {
        ((clock.nowNanos() - anchorNanos).coerceAtLeast(0L) / 1_000_000.0) * speed
    } else 0.0

    fun reset(speed: Double = 1.0, startMs: Double = 0.0) {
        require(speed.isFinite() && speed > 0)
        require(startMs.isFinite() && startMs >= 0)
        anchorSongMs = startMs
        anchorNanos = clock.nowNanos()
        this.speed = speed
        isRunning = true
    }

    fun pause() {
        anchorSongMs = positionMs()
        anchorNanos = clock.nowNanos()
        isRunning = false
    }

    /** CLAUDE_TASK_MAIN_NAV_AND_SEEK:跳转到新的曲目位置,保留当前的运行/暂停状态和倍速。
     * 调用方负责把 [positionMs] 裁剪到 [0, 曲目总时长] 区间内。 */
    fun seekTo(positionMs: Double) {
        require(positionMs.isFinite() && positionMs >= 0)
        anchorSongMs = positionMs
        anchorNanos = clock.nowNanos()
    }

    fun resume() {
        if (!isRunning) {
            anchorNanos = clock.nowNanos()
            isRunning = true
        }
    }

    fun setSpeed(value: Double) {
        require(value.isFinite() && value > 0)
        anchorSongMs = positionMs()
        anchorNanos = clock.nowNanos()
        speed = value
    }

    fun targetNanos(songTimeMs: Long): Long {
        check(isRunning) { "暂停的时间轴没有执行目标时间" }
        return anchorNanos + ceil((songTimeMs - anchorSongMs) / speed * 1_000_000.0).toLong()
    }
}

