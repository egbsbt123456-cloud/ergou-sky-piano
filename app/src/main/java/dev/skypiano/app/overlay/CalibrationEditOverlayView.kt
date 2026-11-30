package dev.skypiano.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.skypiano.app.calibration.*
import kotlin.math.hypot

/** This full-window edit surface consumes touches. The separate display surface never does. */
internal class CalibrationEditOverlayView(
    context: Context,
    initial: CalibrationProfile,
    private val onSave: (CalibrationProfile) -> Unit,
    private val onCancel: () -> Unit,
    private val resetProfile: (CalibrationProfile) -> CalibrationProfile
) : FrameLayout(context) {
    private var draft = initial
    private var selectedKey: Int? = null
    private var busy = false
    private var toolsCollapsed = false
    private val toolRows = mutableListOf<LinearLayout>()
    private val status = TextView(context)
    private val actionButtons = mutableListOf<Button>()
    private val density = resources.displayMetrics.density
    private val surface = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var movingKey: Int? = null
        private var dragging = false
        private var lastX = 0f
        private var lastY = 0f

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val origin = IntArray(2); getLocationOnScreen(origin)
            val area = draft.activeArea
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 2 * density
            paint.color = Color.YELLOW
            canvas.drawRect(area.left-origin[0], area.top-origin[1], area.right-origin[0], area.bottom-origin[1], paint)
            paint.style = Paint.Style.FILL
            CalibrationMapper.resolvePoints(draft).forEach { point ->
                val x = area.left + point.nx * area.width - origin[0]
                val y = area.top + point.ny * area.height - origin[1]
                paint.color = if (selectedKey == point.key) Color.CYAN else Color.YELLOW
                canvas.drawCircle(x, y, 18 * density, paint)
                paint.color = Color.BLACK; paint.textAlign = Paint.Align.CENTER; paint.textSize = 14 * density
                canvas.drawText(point.key.toString(), x, y - (paint.ascent()+paint.descent())/2, paint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (busy) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX=event.rawX; lastY=event.rawY
                    val area=draft.activeArea
                    movingKey=CalibrationMapper.resolvePoints(draft).minByOrNull {
                        hypot(area.left+it.nx*area.width-lastX, area.top+it.ny*area.height-lastY)
                    }?.takeIf {
                        hypot(area.left+it.nx*area.width-lastX, area.top+it.ny*area.height-lastY) <= 28*density
                    }?.key
                    selectedKey=movingKey
                    dragging=movingKey!=null || RectF(area.left,area.top,area.right,area.bottom).contains(lastX,lastY)
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> if(dragging && event.pointerCount==1) {
                    val dx=event.rawX-lastX; val dy=event.rawY-lastY
                    val key=movingKey
                    change { current ->
                        if(key==null) CalibrationMapper.translate(current,dx,dy)
                        else {
                            val area=current.activeArea
                            val point=CalibrationMapper.resolvePoints(current)[key]
                            val nx=(point.nx+dx/area.width).coerceIn(0f,1f)
                            val ny=(point.ny+dy/area.height).coerceIn(0f,1f)
                            val offsets=current.keyOffsets.toMutableList()
                            offsets[key]=NormalizedPoint(nx-current.basePoints[key].nx,ny-current.basePoints[key].ny)
                            current.copy(keyOffsets=offsets)
                        }
                    }
                    lastX=event.rawX;lastY=event.rawY
                }
                MotionEvent.ACTION_UP -> { dragging=false;performClick() }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> dragging=false
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick();return true }
    }

    init {
        contentDescription="悬浮校准编辑层"
        setBackgroundColor(Color.argb(75,0,0,0))
        addView(surface,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT))
        val panel=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            setPadding((6*density).toInt(),0,(6*density).toInt(),(4*density).toInt())
            // UI风格拍板(2026-11-29):工具条跟随浅色基调,文字改深灰;
            // 校准点标记(黄/青/黑描边)是功能性高对比色,不属于本次风格调整范围,保持不变。
            setBackgroundColor(Color.argb(235,250,250,251))
        }
        status.setTextColor(Color.rgb(32,32,34)); status.textSize=13f
        panel.addView(status)
        status.setOnClickListener {
            if(!busy) {
                toolsCollapsed=!toolsCollapsed
                toolRows.forEach { it.visibility=if(toolsCollapsed) View.GONE else View.VISIBLE }
                showStatus("拖动圆点微调，拖动框内空白移动整框。点此收起工具。")
            }
        }
        fun row(vararg actions: Pair<String,()->Unit>) {
            val line=LinearLayout(context)
            actions.forEach { (label,action) ->
                val button=Button(context).apply { text=label;textSize=12f;setPadding(0,0,0,0);setOnClickListener { if(!busy) action() } }
                actionButtons+=button
                line.addView(button,LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f))
            }
            panel.addView(line)
            toolRows+=line
        }
        row("横向−" to { change { CalibrationMapper.scale(it,0.95f,1f) } },
            "横向+" to { change { CalibrationMapper.scale(it,1.05f,1f) } },
            "纵向−" to { change { CalibrationMapper.scale(it,1f,0.95f) } },
            "纵向+" to { change { CalibrationMapper.scale(it,1f,1.05f) } })
        row("整体−" to { change { CalibrationMapper.scaleUniform(it,0.95f) } },
            "整体+" to { change { CalibrationMapper.scaleUniform(it,1.05f) } },
            "重置单键" to { selectedKey?.let { key -> change { CalibrationMapper.resetKey(it,key) } } },
            "重置全部" to { change(resetProfile) })
        row("保存退出" to { onSave(draft) },"取消退出" to onCancel)
        addView(panel,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
        setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            panel.setPadding((6*density).toInt(),insets.systemWindowInsetTop,(6*density).toInt(),(4*density).toInt())
            insets
        }
        showStatus("拖动圆点微调；拖动框内空白移动整框。编辑时禁止播放。")
    }

    private fun change(transform: (CalibrationProfile)->CalibrationProfile) {
        draft=transform(draft).copy(updatedAtMs=System.currentTimeMillis())
        surface.invalidate()
        showStatus("${draft.name} · 选中键 ${selectedKey?.toString() ?: "无"} · 尚未保存")
    }
    fun showStatus(message: String) { status.text=if(toolsCollapsed) "正在校准 · 点此展开工具" else message }
    fun setSaving(saving: Boolean) {
        busy=saving
        actionButtons.forEach { it.isEnabled=!saving }
        if(saving) showStatus("保存中…")
    }
}
