package dev.skypiano.app.overlay

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

internal class OverlayPracticePanel(context: Context, callbacks: PlaybackOverlayCallbacks) : LinearLayout(context) {
    companion object { const val WIDTH_DP = 152 }

    private val action = button(callbacks::onPracticeAction)
    private val speed = button(callbacks::onPracticeSpeed)
    private val exit = button(callbacks::onExitPractice).apply { text = "退出" }
    private val loop = button(callbacks::onPracticeToggleLoop)
    // UI风格拍板(2026-11-29):悬浮层背景改为浅色后,文字同步改为深灰,避免在浅色面板上看不清。
    private val range = TextView(context).apply { setTextColor(Color.rgb(96, 96, 100)); textSize = 12f }
    private val options = LinearLayout(context)
    private val rangeRow = LinearLayout(context)
    private val from = seek(OverlayRangeEdge.START, callbacks)
    private val until = seek(OverlayRangeEdge.END, callbacks)

    init {
        orientation = VERTICAL
        val width = dp(WIDTH_DP)
        addView(LinearLayout(context).apply {
            listOf(action, speed, exit).forEach { addView(it, LayoutParams(0, dp(36), 1f)) }
        }, LayoutParams(width, LayoutParams.WRAP_CONTENT))
        options.orientation = VERTICAL
        options.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(loop, LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)))
            addView(range)
        })
        rangeRow.orientation = VERTICAL
        rangeRow.addView(from, LayoutParams(LayoutParams.MATCH_PARENT, dp(28)))
        rangeRow.addView(until, LayoutParams(LayoutParams.MATCH_PARENT, dp(28)))
        options.addView(rangeRow)
        addView(options, LayoutParams(width, LayoutParams.WRAP_CONTENT))
    }

    fun render(snapshot: OverlayPracticeSnapshot) {
        action.isEnabled = snapshot.canAct
        action.text = snapshot.action
        speed.text = snapshot.rate
        options.visibility = if (snapshot.canEditLoop) VISIBLE else GONE
        loop.text = if (snapshot.loop) "循环开" else "循环关"
        range.visibility = if (snapshot.loop) VISIBLE else GONE
        rangeRow.visibility = if (snapshot.loop) VISIBLE else GONE
        range.text = snapshot.rangeLabel
        from.max = snapshot.rangeMax
        until.max = snapshot.rangeMax
        from.progress = snapshot.from
        until.progress = snapshot.until
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun button(click: () -> Unit) = Button(context).apply {
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(0, 0, 0, 0)
        textSize = 12f
        setOnClickListener { click() }
    }

    private fun seek(edge: OverlayRangeEdge, callbacks: PlaybackOverlayCallbacks) = SeekBar(context).apply {
        contentDescription = if (edge == OverlayRangeEdge.START) "选段起点" else "选段终点"
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) callbacks.onPracticeRange(edge, progress)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }
}
