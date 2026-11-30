package dev.skypiano.app.touch

data class TouchPoint(val x: Float, val y: Float) {
    init { require(x.isFinite() && y.isFinite() && x >= 0 && y >= 0) { "触控坐标无效" } }
}

data class KeyLayout(val widthPx: Int, val heightPx: Int, val points: List<TouchPoint>) {
    init {
        require(widthPx > 0 && heightPx > 0 && points.size == 15) { "需要有效屏幕尺寸和15个定位点" }
        require(points.all { it.x < widthPx && it.y < heightPx }) { "琴键坐标超出屏幕" }
        require(points.distinct().size == 15) { "琴键定位点不能重合" }
    }
}

data class TouchLimits(val maxStrokes: Int, val maxDurationMs: Long) {
    init { require(maxStrokes > 0 && maxDurationMs > 0) }
}

data class TouchStroke(val key: Int, val point: TouchPoint, val durationMs: Long) {
    init { require(key in 0..14 && durationMs > 0) }
}

data class GesturePlan(val strokes: List<TouchStroke>, val viewportWidthPx: Int, val viewportHeightPx: Int) {
    init {
        require(strokes.isNotEmpty() && strokes.map { it.key }.distinct().size == strokes.size)
        require(viewportWidthPx > 0 && viewportHeightPx > 0)
        require(strokes.all { it.point.x < viewportWidthPx && it.point.y < viewportHeightPx })
    }
    val durationMs: Long get() = strokes.maxOf { it.durationMs }
}

enum class TouchResult(val drained: Boolean) {
    COMPLETED(true), CANCELLED(true), SERVICE_LOST(false)
}

interface TouchDispatcher {
    val isAvailable: Boolean
    val limits: TouchLimits
    /** false means nothing was accepted. true requires a later result; callbacks may be synchronous. */
    fun dispatch(plan: GesturePlan, onResult: (TouchResult) -> Unit): Boolean
}

/** Shared gate: use one instance for all playback engines on a given backend. */
class SerializedTouchDispatcher(private val backend: TouchDispatcher) : TouchDispatcher {
    private val lock = Any()
    private var serial = 0L
    private var active: Long? = null
    val isBusy: Boolean get() = synchronized(lock) { active != null }
    override val isAvailable: Boolean get() = backend.isAvailable
    override val limits: TouchLimits get() = backend.limits

    override fun dispatch(plan: GesturePlan, onResult: (TouchResult) -> Unit): Boolean {
        val token = synchronized(lock) {
            if (active != null || !backend.isAvailable) return false
            if (plan.strokes.size > limits.maxStrokes || plan.durationMs > limits.maxDurationMs) return false
            (++serial).also { active = it }
        }
        return try {
            val accepted = backend.dispatch(plan) { result ->
                val valid = synchronized(lock) {
                    if (active != token) false
                    else {
                        if (result.drained) active = null
                        true
                    }
                }
                if (valid) onResult(result)
            }
            if (!accepted) synchronized(lock) { if (active == token) active = null }
            accepted
        } catch (error: Exception) {
            // A backend exception may happen after injection; retain the gate conservatively.
            if (synchronized(lock) { active == token }) onResult(TouchResult.SERVICE_LOST)
            true
        }
    }
}


