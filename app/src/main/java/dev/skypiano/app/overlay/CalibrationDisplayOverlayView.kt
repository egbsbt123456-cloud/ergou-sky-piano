package dev.skypiano.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import dev.skypiano.app.calibration.ResolvedKeyPoint

/**
 * 校准展示层:播放时叠加在游戏画面上的半透明参考框,只画不接收输入。窗口层的 FLAG_NOT_TOUCHABLE
 * 已经让系统不会把事件派发到这里;这里的 onTouchEvent 返回 false 只是双重保险,不依赖它来保证穿透。
 */
internal class CalibrationDisplayOverlayView(context: Context) : View(context) {
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 255, 196, 0)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(180, 255, 196, 0) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }
    private var points: List<ResolvedKeyPoint> = emptyList()
    private var areaWidthPx = 0
    private var areaHeightPx = 0
    private var areaLeftPx = 0
    private var areaTopPx = 0

    fun update(resolvedPoints: List<ResolvedKeyPoint>, areaWidthPx: Int, areaHeightPx: Int, areaLeftPx: Int, areaTopPx: Int) {
        this.points = resolvedPoints
        this.areaWidthPx = areaWidthPx
        this.areaHeightPx = areaHeightPx
        this.areaLeftPx = areaLeftPx
        this.areaTopPx = areaTopPx
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (areaWidthPx <= 0 || areaHeightPx <= 0) return
        canvas.drawRect(
            areaLeftPx.toFloat(), areaTopPx.toFloat(),
            (areaLeftPx + areaWidthPx).toFloat(), (areaTopPx + areaHeightPx).toFloat(), framePaint
        )
        textPaint.textSize = 12f * resources.displayMetrics.density
        points.forEach { point ->
            val px = areaLeftPx + point.nx * areaWidthPx
            val py = areaTopPx + point.ny * areaHeightPx
            canvas.drawCircle(px, py, 10f * resources.displayMetrics.density, dotPaint)
            canvas.drawText(point.key.toString(), px, py - (textPaint.ascent() + textPaint.descent()) / 2, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false
}
