package dev.skypiano.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import dev.skypiano.app.practice.PracticeFrame
import dev.skypiano.app.touch.KeyLayout

/** Paint above calibrated game keys in screen coordinates. WindowManager handles touch pass-through. */
internal class PracticeGuideOverlayView(context: Context, private val layout: KeyLayout) : View(context) {
    private val origin = IntArray(2)
    private val density = resources.displayMetrics.density
    private val nextRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 127, 219, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val currentRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 224, 96)
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
    }
    private var current = emptyList<Int>()
    private var next = emptyList<Int>()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun render(frame: PracticeFrame) {
        if (current == frame.currentKeys && next == frame.nextKeys) return
        current = frame.currentKeys
        next = frame.nextKeys
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        getLocationOnScreen(origin)
        for (key in next) {
            if (key in current) continue
            val p = layout.points[key]
            canvas.drawCircle(p.x - origin[0], p.y - origin[1], 13f * density, nextRing)
        }
        for (key in current) {
            val p = layout.points[key]
            canvas.drawCircle(p.x - origin[0], p.y - origin[1], 16f * density, currentRing)
        }
    }
}
