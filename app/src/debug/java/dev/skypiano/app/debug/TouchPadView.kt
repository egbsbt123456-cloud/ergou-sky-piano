package dev.skypiano.app.debug

import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import dev.skypiano.app.touch.*

/**
 * R3 修复(docs/P2_CODEX_REVIEW.md):旧版本的 externalLayout 既提供派发点,又用来重新生成
 * 接收目标矩形([rectangles]),于是错误的校准配置会把"靶子"本身一起挪走——没法用这个测试页
 * 独立验证校准是否准确,因为目标永远跟着候选坐标走,测不出真实偏差。
 *
 * 现在拆成两套东西:
 * - [rectangles]/命中判定永远基于本视图自身宽高生成的固定 3x5 网格(P1 默认基线),不随
 *   externalLayout 变化——这是"真值目标",保持不动。
 * - [externalLayout] 只影响通过 [onGeometry] 上报给播放引擎的"派发候选点"(播放时 AccessibilityService
 *   真正点击的坐标),并在画面上额外画出参考标记点,但不会改变本视图的命中区域。
 * 这样一来,如果校准配置算出来的候选点落在错误的位置,播放时就会打到真实固定目标以外,
 * 测试页会如实记录"未收到/漏键",而不是让目标跟着候选点一起"自动通过"。
 */
class TouchPadView(context: Context) : View(context) {
    var onGeometry: (KeyLayout?) -> Unit = {}
    var onSample: (PadTouch) -> Unit = {}
    var onCalibrationRejected: (String?) -> Unit = {}

    /**
     * P2 第一批新增,P2审查后修复(R3)重新定义语义:为空(默认)时行为与最初版本完全一致,
     * 按自身宽高生成 3x5 网格并把它同时当作接收目标与派发点。非空时**只**影响派发给播放引擎的坐标
     * (onGeometry 上报的 layout)和画面上的参考标记,**不会**移动 [rectangles] 命中区域。
     */
    var externalLayout: KeyLayout? = null
        set(value) { field = value; updateGeometry() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rectangles = mutableListOf<RectF>()
    private val calibrationMarkers = mutableListOf<PointF>()
    private val fingers = mutableMapOf<Int, Int>()
    private var lastDispatchLayout: KeyLayout? = null

    init {
        contentDescription = "15键触控测试区域"
        isClickable = true
        setBackgroundColor(Color.rgb(239, 242, 248))
        viewTreeObserver.addOnGlobalLayoutListener { updateGeometry() }
    }

    @Suppress("DEPRECATION")
    private fun updateGeometry() {
        if (width <= 0 || height <= 0) { rejectGeometry("测试区域尺寸无效"); return }
        val margin = 8 * resources.displayMetrics.density
        val location = IntArray(2)
        getLocationOnScreen(location)
        val manager = context.getSystemService(WindowManager::class.java)
        val (screenW, screenH) = if (Build.VERSION.SDK_INT >= 30) {
            manager.currentWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            val metrics = DisplayMetrics()
            manager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }

        // 固定的接收目标/命中区域:始终按自身当前宽高生成 3x5 网格,不受 externalLayout 影响(R3)。
        rectangles.clear()
        val cellW = (width - 2 * margin) / 5
        val cellH = (height - 2 * margin) / 3
        if (cellW <= 0 || cellH <= 0) { rejectGeometry("测试区域过小"); return }
        for (key in 0..14) {
            val x = margin + (key % 5) * cellW
            val y = margin + (key / 5) * cellH
            rectangles += RectF(x + 3, y + 3, x + cellW - 3, y + cellH - 3)
        }
        val localLayout = try {
            val points = rectangles.map { TouchPoint(it.centerX() + location[0], it.centerY() + location[1]) }
            KeyLayout(screenW, screenH, points)
        } catch (_: IllegalArgumentException) { null }

        // 校准候选点只用于:(a) 决定实际派发给播放引擎的坐标;(b) 画出参考标记,不改变 rectangles。
        val override = externalLayout
        calibrationMarkers.clear()
        val dispatchLayout: KeyLayout?
        if (override != null) {
            override.points.forEach { point ->
                calibrationMarkers += PointF(point.x - location[0], point.y - location[1])
            }
            // F01 修复(docs/P2_SHARED_ACCEPTANCE.md,对应R3):候选点必须全部落在真实接收区域
            // (rectangles的并集边界)内且坐标本身有限,否则拒绝把这批候选点用作派发坐标——这样
            // "屏幕内但测试区域外"(例如落在控制面板/按钮位置)不会被当成合法派发目标,也不会悄悄
            // 沿用候选点让测试"自动通过";拒绝时清空派发布局,同时上报拒绝原因供上层
            // (TouchTestActivity)阻止开始。
            val boundsScreenLeft = location[0] + margin
            val boundsScreenTop = location[1] + margin
            val boundsScreenRight = location[0] + width - margin
            val boundsScreenBottom = location[1] + height - margin
            val rejection = CandidateLayoutValidator.validate(
                override.points.map { it.x to it.y },
                CandidateLayoutValidator.Bounds(boundsScreenLeft, boundsScreenTop, boundsScreenRight, boundsScreenBottom)
            )
            dispatchLayout = if (rejection != null) null else override
            onCalibrationRejected(rejection)
        } else {
            dispatchLayout = localLayout
        }

        if (lastDispatchLayout != dispatchLayout) {
            lastDispatchLayout = dispatchLayout
            onGeometry(dispatchLayout)
        }
        invalidate()
    }

    private fun rejectGeometry(reason: String) {
        rectangles.clear()
        calibrationMarkers.clear()
        lastDispatchLayout = null
        onCalibrationRejected(reason)
        onGeometry(null)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        rectangles.forEachIndexed { key, rectangle ->
            paint.color = if (key in fingers.values) Color.rgb(77, 153, 112) else Color.WHITE
            canvas.drawRoundRect(rectangle, 16f, 16f, paint)
            paint.color = Color.rgb(40, 48, 65)
            paint.textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 18f, resources.displayMetrics)
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(key.toString(), rectangle.centerX(), rectangle.centerY() - (paint.ascent() + paint.descent()) / 2, paint)
        }
        // 校准候选点的参考标记(小圆点),只是可视化提示,不参与命中判定。
        if (calibrationMarkers.isNotEmpty()) {
            paint.color = Color.rgb(255, 87, 34)
            calibrationMarkers.forEach { marker -> canvas.drawCircle(marker.x, marker.y, 6f, paint) }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> PadAction.DOWN
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> PadAction.UP
            MotionEvent.ACTION_CANCEL -> PadAction.CANCEL
            else -> return true
        }
        val index = event.actionIndex
        // 命中判定始终针对固定的 rectangles(接收目标),不受校准候选点影响——
        // 如果播放引擎按候选点派发到了本视图以外的位置,这里根本收不到事件,会体现为缺失/漏键。
        val key = rectangles.indexOfFirst { it.contains(event.getX(index), event.getY(index)) }
        val location = IntArray(2)
        getLocationOnScreen(location)
        val id = event.getPointerId(index)
        val eventNanos = if (Build.VERSION.SDK_INT >= 34) event.eventTimeNanos else event.eventTime * 1_000_000
        onSample(PadTouch(key, event.getX(index) + location[0], event.getY(index) + location[1], id,
            event.pointerCount, action, event.actionMasked, eventNanos, SystemClock.elapsedRealtimeNanos()))
        when (action) {
            PadAction.DOWN -> fingers[id] = key
            PadAction.UP -> { fingers.remove(id); performClick() }
            PadAction.CANCEL -> fingers.clear()
        }
        invalidate()
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onDetachedFromWindow() {
        onGeometry(null)
        super.onDetachedFromWindow()
    }
}
