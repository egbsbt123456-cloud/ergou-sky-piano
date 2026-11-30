package dev.skypiano.app.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ListView
import android.widget.Button
import android.widget.EditText
import android.widget.SeekBar
import android.widget.ToggleButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import dev.skypiano.app.player.PlaybackState
import java.util.Locale

/**
 * 悬浮窗精修(用户要求2026-11-29):环形进度条绕Logo展示演奏进度,纯展示不拦截触摸,
 * 让叠在上层的Logo承担点击/双击/拖拽手势。
 */
private class LogoProgressRing(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val strokeWidthPx = 3f * density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = strokeWidthPx
        color = Color.argb(45, 0, 0, 0); strokeCap = Paint.Cap.ROUND
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = strokeWidthPx
        color = Color.rgb(70, 70, 75); strokeCap = Paint.Cap.ROUND
    }
    private val bounds = RectF()
    var ratio: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (clamped != field) { field = clamped; invalidate() }
        }

    init { setWillNotDraw(false) }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val inset = strokeWidthPx / 2f + 1f
        bounds.set(inset, inset, w - inset, h - inset)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawArc(bounds, -90f, 360f, false, track)
        if (ratio > 0f) canvas.drawArc(bounds, -90f, 360f * ratio, false, progressPaint)
    }
}

/** Renders the host snapshot and forwards actions and drag deltas. */
internal class OverlayControlsView(
    context: Context,
    private val callbacks: PlaybackOverlayCallbacks
) : LinearLayout(context) {
    private val fullPanel = LinearLayout(context)
    // 悬浮窗精修:logoHeader 在展开和收起两种状态下都常驻显示——Logo、环形进度条、
    // 歌名和时间进度不再随"收起"而消失,只有下方的按钮组(expandedContent)会隐藏。
    private val logoHeader = LinearLayout(context)
    private val logoContainer = FrameLayout(context)
    private val logoRing = LogoProgressRing(context)
    private val logoImage = ImageView(context)
    private val logoGlyph = TextView(context)
    private val dragHandle = LinearLayout(context)
    private val expandedContent = LinearLayout(context)
    private val songText = TextView(context)
    private val progressText = TextView(context)
    private val seekBar = SeekBar(context)
    private var seekDragging = false
    private var seekCancelledBySystem = false
    private var lastPositionMs = 0L
    private var lastSeekScoreId: String? = null
    private val playbackActionButton = Button(context)
    private val speedButton = Button(context)
    private val calibrationButton = Button(context)
    private val minimizeButton = Button(context)
    private val closeButton = Button(context)
    private val pickSongButton = Button(context)
    private val practiceButton = Button(context)
    private val sizeButton = Button(context)
    private val playbackButtons = LinearLayout(context)
    private val practicePanel = OverlayPracticePanel(context, callbacks)
    private val songPickerPanel = LinearLayout(context)
    private val songList = ListView(context)
    private val songSwitchStatus = TextView(context)
    private val songSearch = EditText(context)
    private val favoritesOnly = ToggleButton(context)
    private val emptySongs = TextView(context)
    private var songChoices = emptyList<OverlaySongChoice>()
    private var shownSongs = emptyList<OverlaySongChoice>()
    private var pickerVisible = false

    /** F06:拖动产生的屏幕像素增量(dx, dy);由宿主(OverlayWindowController)设置实际处理逻辑。 */
    // 注意:裸的 `{}` 作为多参数函数类型的初始值会被 Kotlin 推断成零参数的 Function0<Unit>,
    // 必须显式写出被忽略的参数占位符 `_, _ ->` 才能匹配 (Float, Float) -> Unit。
    var onDragged: (dxPx: Float, dyPx: Float) -> Unit = { _, _ -> }
    var onSongSearchRequested: () -> Unit = {}
    var onPanelSizeChanged: (OverlayPanelSize) -> Unit = {}
    var panelSize = OverlayPanelSize.SMALL
        set(value) {
            if (field == value) return
            field = value
            appliedLayout?.let { applyPanelLayout(it.game, it.panel) }
        }
    private data class LayoutState(val game: Boolean, val panel: OverlayPanel, val size: OverlayPanelSize)
    private var appliedLayout: LayoutState? = null
    private var searchInputPending = false

    // dragHandle(歌名/进度文字区域)的拖拽增量计算状态,必须是实例字段——放在触摸回调的
    // 局部变量里会在每次 ACTION_DOWN/MOVE 回调间被重置,导致增量永远算不出来。
    private var dragHandleStartRawX = 0f
    private var dragHandleStartRawY = 0f

    // 精修(2026-11-29):悬浮窗从"纯色块+系统默认按钮"升级为真正的卡片式悬浮控件——
    // 圆角卡片背景、柔和投影、统一的圆角按钮样式、更合理的留白,而不只是换个颜色。
    private val accent = Color.rgb(70, 70, 75)       // 中性黑灰强调色
    private val cardFill = Color.rgb(252, 252, 253)  // 卡片主体填充(接近纯白)
    private val cardStroke = Color.argb(28, 0, 0, 0) // 卡片细描边,用极淡的黑代替生硬的边框
    private val textPrimary = Color.rgb(32, 32, 34)
    private val textSecondary = Color.rgb(120, 120, 126)

    /** 统一的圆角卡片背景,带柔和投影(真机Elevation),避免悬浮窗看起来像贴在屏幕上的色块。 */
    private fun cardBackground(radiusDp: Int = 18): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(cardFill)
        setStroke(dp(1), cardStroke)
    }

    /** 统一的圆角按钮样式:浅灰底 + 深灰文字 + 轻微描边 + 点击水波纹,替代系统默认的方形按钮。 */
    private fun styleButton(button: Button, prominent: Boolean = false) {
        button.setTextColor(if (prominent) Color.WHITE else textPrimary)
        button.isAllCaps = false
        button.stateListAnimator = null
        button.elevation = 0f
        val surface = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            if (prominent) setColor(accent) else {
                setColor(Color.rgb(241, 241, 243))
                setStroke(dp(1), Color.argb(18, 0, 0, 0))
            }
        }
        val ripple = RippleDrawable(
            ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), surface, null
        )
        button.background = ripple
        button.setPadding(dp(10), dp(6), dp(10), dp(6))
    }

    /**
     * 悬浮窗精修(用户要求2026-11-29):Logo同时承担三种手势——
     * 单击 = [PlaybackOverlayCallbacks.onLogoTap](开始/暂停),
     * 双击 = [PlaybackOverlayCallbacks.onMinimizeOrRestore](展开/收起),
     * 拖动 = [onDragged](移动悬浮窗)。
     * 用一个短延时窗口区分单击/双击:按下后 280ms 内没有第二次点击才确认为单击并触发,
     * 期间收到第二次点击则取消单击、按双击处理。拖动一旦越过阈值则取消任何待定的单击。
     */
    private fun bindLogoGestures() {
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var lastX = 0f
        var lastY = 0f
        var dragging = false
        var cancelled = false
        var lastTapUpAt = 0L
        var pendingSingleTap: Runnable? = null
        val doubleTapWindowMs = 280L
        logoContainer.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.rawX; lastY = event.rawY
                    dragging = false; cancelled = false
                }
                MotionEvent.ACTION_MOVE -> if (!cancelled) {
                    val dx = event.rawX - lastX
                    val dy = event.rawY - lastY
                    if (dragging || kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop) {
                        dragging = true
                        lastX = event.rawX; lastY = event.rawY
                        onDragged(dx, dy)
                        pendingSingleTap?.let { view.removeCallbacks(it) }
                        pendingSingleTap = null
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging && !cancelled) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastTapUpAt <= doubleTapWindowMs) {
                            pendingSingleTap?.let { view.removeCallbacks(it) }
                            pendingSingleTap = null
                            lastTapUpAt = 0L
                            callbacks.onMinimizeOrRestore()
                        } else {
                            lastTapUpAt = now
                            val runnable = Runnable {
                                callbacks.onLogoTap()
                                lastTapUpAt = 0L
                            }
                            pendingSingleTap = runnable
                            view.postDelayed(runnable, doubleTapWindowMs)
                        }
                    }
                    dragging = false
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    cancelled = true
                    pendingSingleTap?.let { view.removeCallbacks(it) }
                    pendingSingleTap = null
                }
            }
            true
        }
    }

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_BEFORE_DESCENDANTS
        setPadding(dp(6), dp(6), dp(6), dp(6))

        fullPanel.orientation = VERTICAL
        // 精修:卡片式圆角背景 + 真实投影(clipToOutline让圆角裁切生效,elevation产生柔和阴影)。
        fullPanel.background = cardBackground()
        fullPanel.clipToOutline = true
        fullPanel.elevation = dp(6).toFloat()
        fullPanel.setPadding(dp(10), dp(8), dp(10), dp(8))

        // ---- Logo 头部:环形进度条 + Logo(常驻,不随展开/收起消失) + 播放/暂停图标叠加 ----
        logoHeader.orientation = HORIZONTAL
        logoHeader.gravity = Gravity.CENTER_VERTICAL

        val logoSizeDp = 52
        val logoImageSizeDp = 44
        val glyphSizeDp = 22
        logoContainer.addView(logoRing, FrameLayout.LayoutParams(dp(logoSizeDp), dp(logoSizeDp)))
        logoImage.apply {
            setImageResource(dev.skypiano.app.R.drawable.ic_sky_piano_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(250, 250, 251))
            }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        contentDescription = "二狗光遇弹琴助手 演奏控制:单击开始或暂停,双击展开或收起"
        }
        val logoImageParams = FrameLayout.LayoutParams(dp(logoImageSizeDp), dp(logoImageSizeDp))
        logoImageParams.gravity = Gravity.CENTER
        logoContainer.addView(logoImage, logoImageParams)
        logoGlyph.apply {
            textSize = 13f
            setTextColor(accent)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(220, 255, 255, 255))
            }
        }
        val glyphParams = FrameLayout.LayoutParams(dp(glyphSizeDp), dp(glyphSizeDp))
        glyphParams.gravity = Gravity.CENTER
        logoContainer.addView(logoGlyph, glyphParams)
        bindLogoGestures()
        logoHeader.addView(logoContainer, LinearLayout.LayoutParams(dp(logoSizeDp), dp(logoSizeDp)).apply { marginEnd = dp(8) })

        songText.setTextColor(textPrimary)
        songText.textSize = 14f
        songText.maxLines = 2
        progressText.setTextColor(textSecondary)
        progressText.textSize = 12f

        dragHandle.orientation = VERTICAL
        dragHandle.addView(songText)
        dragHandle.addView(progressText)
        // F06:只让dragHandle(文字区域)响应拖动,不影响下面按钮行的点击;ACTION_MOVE时把本次与
        // 上次事件的rawX/rawY差值通过onDragged上报,由Controller据此更新真实的WindowManager布局。
        dragHandle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragHandleStartRawX = event.rawX
                    dragHandleStartRawY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - dragHandleStartRawX
                    val dy = event.rawY - dragHandleStartRawY
                    dragHandleStartRawX = event.rawX
                    dragHandleStartRawY = event.rawY
                    onDragged(dx, dy)
                    true
                }
                else -> false
            }
        }
        logoHeader.addView(dragHandle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        fullPanel.addView(logoHeader)

        // ---- 展开内容:线性进度条(精确点击/拖动跳转)+ 操作按钮组 + 跟练面板 ----
        expandedContent.orientation = VERTICAL
        expandedContent.setPadding(0, dp(8), 0, 0)

        // CLAUDE_TASK_MAIN_NAV_AND_SEEK:演奏进度条——点击一次性提交跳转,拖动中只更新本地预览
        // (不回调给宿主),松手才提交一次 onSeek;ACTION_CANCEL(手势被取消)不提交,恢复为拖动前的真实进度。
        seekBar.max = 1
        seekBar.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> seekCancelledBySystem = false
                MotionEvent.ACTION_CANCEL -> seekCancelledBySystem = true
                else -> {}
            }
            false // 不拦截,仍交给 SeekBar 自身的触摸处理
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(bar: SeekBar) { seekDragging = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                seekDragging = false
                if (seekCancelledBySystem) {
                    bar.progress = lastPositionMs.toInt().coerceIn(0, bar.max)
                } else {
                    callbacks.onSeek(bar.progress.toLong())
                }
            }
        })
        expandedContent.addView(seekBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })

        playbackActionButton.text = "开始"
        playbackActionButton.setOnClickListener {
            if (appliedLayout?.game == true) callbacks.onLogoTap() else callbacks.onStop()
        }
        playbackActionButton.setOnLongClickListener {
            if (appliedLayout?.game != true) return@setOnLongClickListener false
            callbacks.onStop()
            true
        }
        playbackActionButton.isLongClickable = false
        speedButton.text = "倍速"
        speedButton.setOnClickListener { callbacks.onCycleSpeed() }
        calibrationButton.text = "校准"
        calibrationButton.setOnClickListener { callbacks.onCalibration() }
        minimizeButton.text = "收起"
        minimizeButton.setOnClickListener { callbacks.onMinimizeOrRestore() }
        closeButton.text = "关闭"
        closeButton.setOnClickListener { callbacks.onClose() }
        pickSongButton.text = "选曲"
        pickSongButton.setOnClickListener { callbacks.onOpenSongPicker() }
        practiceButton.text = "跟练"
        practiceButton.setOnClickListener { callbacks.onOpenPractice() }
        sizeButton.setOnClickListener {
            panelSize = panelSize.next()
            onPanelSizeChanged(panelSize)
        }
        listOf(playbackActionButton, speedButton, calibrationButton, minimizeButton, closeButton, pickSongButton, practiceButton, sizeButton)
            .forEach { styleButton(it) }
        playbackButtons.orientation = VERTICAL

        expandedContent.addView(playbackButtons)
        expandedContent.addView(practicePanel)
        fullPanel.addView(expandedContent)

        songPickerPanel.orientation = VERTICAL
        // 精修:选曲面板同样套用圆角卡片+投影,内部留白加大,不再是贴边的方形色块。
        songPickerPanel.background = cardBackground()
        songPickerPanel.clipToOutline = true
        songPickerPanel.elevation = dp(6).toFloat()
        songPickerPanel.setPadding(dp(12), dp(10), dp(12), dp(10))
        val pickerWidth = dp(248)
        songSearch.apply {
            hint = "搜索曲名"
            setTextColor(textPrimary)
            setHintTextColor(textSecondary)
            setSingleLine()
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.rgb(241, 241, 243))
            }
            setPadding(dp(10), dp(6), dp(10), dp(6))
            doAfterTextChanged { refreshSongs() }
            setOnClickListener {
                searchInputPending = true
                onSongSearchRequested()
                if (hasWindowFocus()) showSongSearchKeyboard()
            }
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH) false else {
                    finishSearchInput()
                    true
                }
            }
        }
        songPickerPanel.addView(songSearch, LayoutParams(pickerWidth, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
        val pickerActions = LinearLayout(context)
        favoritesOnly.apply {
            textOn = "★ 只看收藏"
            textOff = "☆ 只看收藏"
            text = textOff
            isAllCaps = false
            textSize = 12f
            setTextColor(textPrimary)
            setOnCheckedChangeListener { _, _ -> refreshSongs() }
        }
        pickerActions.addView(favoritesOnly, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val backButton = Button(context).apply {
            text = "返回演奏窗"
            setOnClickListener { callbacks.onDismissSongPicker() }
        }
        styleButton(backButton)
        pickerActions.addView(backButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        songPickerPanel.addView(pickerActions, LayoutParams(pickerWidth, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })

        emptySongs.apply {
            setTextColor(textSecondary)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        songSwitchStatus.text = "正在切换"
        songSwitchStatus.setTextColor(textSecondary)
        songPickerPanel.addView(songSwitchStatus, LayoutParams(pickerWidth, LayoutParams.WRAP_CONTENT))
        songPickerPanel.addView(emptySongs, LayoutParams(pickerWidth, LayoutParams.WRAP_CONTENT))
        songPickerPanel.addView(songList, LayoutParams(pickerWidth, dp(128)))
        songList.setOnItemClickListener { _, _, position, _ ->
            if (songList.isEnabled) {
                shownSongs.getOrNull(position)?.let { callbacks.onSelectSong(it.id) }
            }
        }

        addView(fullPanel)
        addView(songPickerPanel)
        gravity = Gravity.START
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun applyPanelLayout(game: Boolean, panel: OverlayPanel) {
        val layout = LayoutState(game, panel, panelSize)
        val previous = appliedLayout
        if (layout == previous) return
        appliedLayout = layout

        val compact = game && panel == OverlayPanel.PLAYBACK
        val compactPractice = game && panel == OverlayPanel.PRACTICE
        val compactCard = compact || compactPractice
        val minimized = panel == OverlayPanel.MINIMIZED
        val horizontal = if (minimized) 0 else if (compactCard) dp(6) else dp(10)
        val vertical = if (minimized) 0 else if (compactCard) dp(5) else dp(8)
        fullPanel.layoutParams = fullPanel.layoutParams.apply {
            width = when {
                compact -> dp(panelSize.widthDp)
                compactPractice -> dp(OverlayPracticePanel.WIDTH_DP + 12)
                else -> LayoutParams.WRAP_CONTENT
            }
        }
        fullPanel.background = if (minimized) null else cardBackground()
        fullPanel.elevation = if (minimized) 0f else dp(6).toFloat()
        fullPanel.setPadding(horizontal, vertical, horizontal, vertical)
        expandedContent.setPadding(0, dp(if (compactCard) 3 else 8), 0, 0)

        val logoSize = when {
            compact -> panelSize.logoDp
            compactPractice -> 32
            else -> 52
        }
        resizeSquare(logoContainer, logoSize)
        resizeSquare(logoRing, logoSize)
        resizeSquare(logoImage, logoSize - 8)
        resizeSquare(logoGlyph, if (compactCard) minOf(22, logoSize / 2) else 22)
        songText.textSize = if (compact) panelSize.textSp + 1 else if (compactPractice) 12f else 14f
        songText.ellipsize = TextUtils.TruncateAt.END
        progressText.textSize = if (compact) panelSize.textSp else 12f
        progressText.maxLines = if (compactCard) 2 else Int.MAX_VALUE
        progressText.ellipsize = if (compactCard) TextUtils.TruncateAt.END else null
        seekBar.layoutParams = seekBar.layoutParams.apply {
            height = if (compact) dp(panelSize.seekDp) else LayoutParams.WRAP_CONTENT
        }
        sizeButton.text = panelSize.label
        sizeButton.contentDescription = "悬浮窗大小，当前${panelSize.label}，点击切换到${panelSize.next().label}"

        if (previous?.game != game || previous.size != panelSize) layoutPlaybackButtons(game)
    }

    private fun resizeSquare(view: View, sizeDp: Int) {
        view.layoutParams = view.layoutParams.apply { width = dp(sizeDp); height = dp(sizeDp) }
    }

    private fun layoutPlaybackButtons(game: Boolean) {
        for (index in 0 until playbackButtons.childCount) {
            (playbackButtons.getChildAt(index) as LinearLayout).removeAllViews()
        }
        playbackButtons.removeAllViews()
        val buttons = if (game) listOf(pickSongButton, playbackActionButton, speedButton, sizeButton,
            calibrationButton, practiceButton, minimizeButton, closeButton)
        else listOf(playbackActionButton, speedButton, calibrationButton, minimizeButton, closeButton)
        val rows = buttons.chunked(if (game) 4 else 3)
        rows.forEachIndexed { index, row ->
            val line = LinearLayout(context).apply {
                orientation = HORIZONTAL
                if (index < rows.lastIndex) setPadding(0, 0, 0, dp(4))
            }
            row.forEachIndexed { column, button ->
                if (game) {
                    button.minimumWidth = 0
                    button.minWidth = 0
                    button.minimumHeight = 0
                    button.minHeight = 0
                    button.textSize = panelSize.textSp
                    button.setPadding(0, 0, 0, 0)
                    button.setSingleLine()
                }
                val height = if (game) dp(panelSize.buttonDp) else LayoutParams.WRAP_CONTENT
                line.addView(button, LayoutParams(0, height, 1f).apply {
                    if (column < row.lastIndex) marginEnd = dp(if (game) 4 else 6)
                })
            }
            playbackButtons.addView(line)
        }
    }

    fun render(snapshot: OverlayControlsSnapshot) {
        val game = snapshot.mode == OverlayControlsMode.GAME
        applyPanelLayout(game, snapshot.panel)
        songText.text = snapshot.songName
        // CLAUDE_TASK_MAIN_NAV_AND_SEEK:只在用户没有正在拖动时才用快照刷新进度条,否则实时播放
        // 的位置更新会把手指正在拖动的本地预览"抢回去"。禁用态(canSeek=false)时不可交互。
        if (seekDragging && (!snapshot.canSeek || lastSeekScoreId != snapshot.scoreId)) {
            seekCancelledBySystem = true
        }
        lastSeekScoreId = snapshot.scoreId
        lastPositionMs = snapshot.positionMs
        seekBar.isEnabled = snapshot.canSeek
        if (!seekDragging || seekCancelledBySystem) {
            val max = snapshot.totalMs.toInt().coerceAtLeast(1)
            if (seekBar.max != max) seekBar.max = max
            seekBar.progress = snapshot.positionMs.toInt().coerceIn(0, max)
        }
        // 悬浮窗精修:环形进度条围绕Logo实时展示进度;Logo中心叠加播放/暂停图标,
        // 随播放状态切换(播放中显示暂停符号⏸,其余状态显示播放符号▶)。
        logoRing.ratio = if (snapshot.totalMs > 0) snapshot.positionMs.toFloat() / snapshot.totalMs.toFloat() else 0f
        logoGlyph.text = if (snapshot.playbackState == PlaybackState.PLAYING) "\u23F8" else "\u25B6"

        val practice = snapshot.practice
        seekBar.visibility = if (snapshot.panel == OverlayPanel.PLAYBACK) View.VISIBLE else View.GONE
        progressText.text = snapshot.songSwitchLabel ?: snapshot.controlMessage ?: practice?.status ?: String.format(
            Locale.getDefault(), "%d/%dms · %.1fx", snapshot.positionMs, snapshot.totalMs, snapshot.speed
        )
        if (practice == null && snapshot.controlMessage == null) snapshot.statusMessage?.let { progressText.append("\n$it") }
        playbackButtons.visibility = if (practice == null) View.VISIBLE else View.GONE
        practicePanel.visibility = if (practice != null) View.VISIBLE else View.GONE
        if (practice != null) practicePanel.render(practice)
        val action = snapshot.playbackState.overlayPlaybackAction()
        val canStop = game && !snapshot.switchingSong && (action == OverlayPlaybackAction.PAUSE || action == OverlayPlaybackAction.RESUME)
        val actionLabel = snapshot.playbackButtonLabel
        if (playbackActionButton.text != actionLabel) playbackActionButton.text = actionLabel
        playbackActionButton.isEnabled = !snapshot.switchingSong && (!game || canStop ||
            (action == OverlayPlaybackAction.START && snapshot.canStart))
        playbackActionButton.isLongClickable = canStop
        playbackActionButton.contentDescription = if (canStop) "$actionLabel，长按停止演奏" else actionLabel
        practiceButton.visibility = if (game) View.VISIBLE else View.GONE
        practiceButton.isEnabled = snapshot.canOpenPractice
        speedButton.text = String.format(Locale.getDefault(), "%.1fx", snapshot.speed)
        calibrationButton.text = when {
            game -> "校准"
            snapshot.calibrationDisplayVisible -> "隐藏校准框"
            else -> "显示校准框"
        }
        pickSongButton.visibility = if (game) View.VISIBLE else View.GONE
        pickSongButton.isEnabled = snapshot.canPickSong
        minimizeButton.text = if (game) "收起" else "最小化"
        val picker = snapshot.songPicker
        val nextVisible = snapshot.panel == OverlayPanel.SONG_PICKER
        if (pickerVisible && !nextVisible) {
            pickerVisible = false
            finishSearchInput()
            songSearch.text.clear()
            favoritesOnly.isChecked = false
            songChoices = emptyList()
        }
        if (nextVisible) {
            pickerVisible = true
            songChoices = picker?.choices.orEmpty()
            refreshSongs()
        }
        songSwitchStatus.visibility = if (picker?.isChoosing == true) View.VISIBLE else View.GONE
        val canChoose = picker?.isChoosing != true
        songList.isEnabled = canChoose
        songSearch.isEnabled = canChoose
        favoritesOnly.isEnabled = canChoose
        val minimized = snapshot.panel == OverlayPanel.MINIMIZED
        // CLAUDE_TASK_LIBRARY_PLAYER_OVERLAY(2026-11-29):按任务文档收起规则——收起时只剩
        // 圆形 Logo,曲名/时间文字(dragHandle)和环形进度条(logoRing)也要隐藏;只有展开后才
        // 一起出现。卡片底色/投影同样只在展开时显示,收起时退成一个干净的圆形贴纸。
        dragHandle.visibility = if (minimized) View.GONE else View.VISIBLE
        logoRing.visibility = if (minimized) View.GONE else View.VISIBLE
        logoGlyph.visibility = if (minimized) View.GONE else View.VISIBLE
        fullPanel.visibility = if (pickerVisible) View.GONE else View.VISIBLE
        expandedContent.visibility = if (minimized || pickerVisible) View.GONE else View.VISIBLE
        songPickerPanel.visibility = if (pickerVisible) View.VISIBLE else View.GONE
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && searchInputPending) showSongSearchKeyboard()
    }

    private fun showSongSearchKeyboard() {
        if (!pickerVisible || !songSearch.isEnabled) return
        searchInputPending = false
        songSearch.requestFocus()
        songSearch.post {
            if (pickerVisible && songSearch.hasFocus()) {
                context.getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(songSearch, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    fun finishSearchInput() {
        searchInputPending = false
        if (!songSearch.hasFocus()) return
        context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(songSearch.windowToken, 0)
        requestFocus()
    }

    private fun refreshSongs() {
        if (!pickerVisible) return
        val query = songSearch.text.toString()
        val filtered = songChoices.filterSongs(query, favoritesOnly.isChecked)
        emptySongs.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        emptySongs.text = if (query.isBlank() && favoritesOnly.isChecked) "还没有收藏的琴谱" else "没有符合条件的琴谱"
        songList.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
        if (filtered == shownSongs && songList.adapter != null) return
        shownSongs = filtered
        songList.adapter = object : ArrayAdapter<OverlaySongChoice>(context, android.R.layout.simple_list_item_1, filtered) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val choice = filtered[position]
                return (super.getView(position, convertView, parent) as TextView).apply {
                    text = buildString {
                        if (choice.selected) append("✓ ")
                        if (choice.isFavorite) append("★ ")
                        append(choice.title)
                    }
                    // 精修:列表项不再是方形纯色块选中态,改成圆角高亮条,与整体卡片语言一致。
                    setTextColor(textPrimary)
                    textSize = 13f
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    background = if (choice.selected) GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(Color.rgb(236, 236, 238))
                    } else null
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
            }
        }
    }
}
