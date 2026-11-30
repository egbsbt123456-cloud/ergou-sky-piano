package dev.skypiano.app.overlay

import android.content.Context
import android.net.Uri
import android.provider.Settings
import android.view.WindowManager
import android.view.View
import dev.skypiano.app.calibration.CalibrationMapper
import dev.skypiano.app.calibration.CalibrationProfile
import dev.skypiano.app.practice.PracticeFrame
import dev.skypiano.app.touch.KeyLayout

/**
 * 真正触碰 Android WindowManager/权限 API 的部分,未在本批自动执行(不允许跑ADB/点击/权限开关),
 * 所以这里的行为未经真机验证,只经过代码审查自检;Codex/用户在本机验证时应从
 * [hasOverlayPermission]→[buildPermissionSettingsIntent]→[OverlayService] 这条链路开始排查。
 *
 * 职责边界:本类只负责"要不要加窗口、加成什么样的 WindowManager.LayoutParams",具体按钮回调
 * 由外部通过 [PlaybackOverlayCallbacks] 注入,绝不在这里直接 new 一个 PlaybackEngine——
 * 悬浮窗必须复用宿主已经持有的引擎,不能启动第二套播放器(docs/CLAUDE_TASK_P2.md 第3节要求)。
 */
object OverlayPermission {
    fun hasOverlayPermission(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** 正常设置页引导入口;调用方用 context.startActivity 打开,不自动授权、不静默失败。 */
    fun buildPermissionSettingsIntent(context: Context): android.content.Intent =
        android.content.Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
}

/**
 * 实际创建/更新/移除悬浮窗口的控制器。按 [OverlayWindowSpec] 的决策结果翻译成
 * android.view.WindowManager.LayoutParams,不在这里重新判断该不该可触摸。
 *
 * 必须由持有 WindowManager 的宿主(通常是一个常驻 Service,不随 Activity 销毁)构造,
 * 以便悬浮窗能在用户切回游戏后继续显示——这是本批未经真机验证的关键假设之一。
 *
 * R8 修复(docs/P2_CODEX_REVIEW.md)全部体现在本文件:
 * - 权限拒绝/addView 失败不再被静默忽略,统一写入 [lastError] 并返回 Boolean 给调用方。
 * - 重复调用 showControls 会先 [hideControls] 再重建,不留旧窗口。
 */
class OverlayWindowController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val callbacks: PlaybackOverlayCallbacks
) {
    private var controlsView: OverlayControlsView? = null
    private var controlsParams: WindowManager.LayoutParams? = null
    private var calibrationEditView: CalibrationEditOverlayView? = null
    private var calibrationDisplayView: CalibrationDisplayOverlayView? = null
    private var practiceGuideView: PracticeGuideOverlayView? = null

    /** F06 修复(docs/P2_SHARED_ACCEPTANCE.md,对应R8):控制条位置用普通SharedPreferences持久化,
     * 不复用校准配置的DataStore——这是纯UI位置偏好,与校准业务数据无关,保持职责分离。 */
    private val positionPrefs by lazy { context.getSharedPreferences("skypiano_overlay_position", Context.MODE_PRIVATE) }

    /** R8:权限拒绝、addView 失败等情况下的最近一次失败原因,供调用方呈现给用户,不再是静默失败。 */
    var lastError: String? = null
        private set

    val isControlsShown: Boolean get() = controlsView != null
    val pickerOwnsInput: Boolean
        get() = controlsParams?.flags?.and(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0 &&
            controlsView?.hasWindowFocus() == true

    fun showControls(initial: OverlayControlsSnapshot): Boolean {
        if (!OverlayPermission.hasOverlayPermission(context)) {
            lastError = "未获得悬浮窗权限(SYSTEM_ALERT_WINDOW),无法显示控制面板"
            return false
        }
        hideControls()
        val view = OverlayControlsView(context, callbacks).also { view ->
            view.panelSize = OverlayPanelSize.fromPreference(positionPrefs.getString(KEY_CONTROLS_SIZE, null))
            view.onPanelSizeChanged = { size -> positionPrefs.edit().putString(KEY_CONTROLS_SIZE, size.name).apply() }
            view.onSongSearchRequested = { updatePickerInput(true) }
            view.render(initial)
        }
        val spec = OverlayWindowSpec.specFor(OverlaySurface.PLAYBACK_CONTROLS)
        val params = buildLayoutParams(spec, width = WindowManager.LayoutParams.WRAP_CONTENT)
        loadSavedControlsPosition()?.let { (savedX, savedY) ->
            params.x = savedX
            params.y = savedY
        }
        // F06:拖动时把屏幕像素增量裁剪到当前屏幕可见区域内,再真正调用updateViewLayout生效并持久化。
        view.onDragged = { dx, dy ->
            val (screenWidth, screenHeight) = currentScreenBounds()
            params.x = OverlayDragMath.clamp(params.x, dx.toInt(), view.width, screenWidth)
            params.y = OverlayDragMath.clamp(params.y, dy.toInt(), view.height, screenHeight)
            runCatching { windowManager.updateViewLayout(view, params) }
            saveControlsPosition(params.x, params.y)
        }
        return try {
            windowManager.addView(view, params)
            controlsView = view
            controlsParams = params
            view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> repositionControls() }
            view.post { repositionControls() }
            lastError = null
            true
        } catch (error: Exception) {
            lastError = "创建悬浮控制面板窗口失败:${error.message}"
            false
        }
    }

    fun updateControls(snapshot: OverlayControlsSnapshot) {
        val pickerVisible = snapshot.panel == OverlayPanel.SONG_PICKER
        if (!pickerVisible) updatePickerInput(false)
        controlsView?.render(snapshot)
    }

    private fun updatePickerInput(enabled: Boolean) {
        val view = controlsView ?: return
        val params = controlsParams ?: return
        val noFocus = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (enabled == (params.flags and noFocus == 0)) return
        val previousFlags = params.flags
        val previousInputMode = params.softInputMode
        if (enabled) {
            params.flags = (params.flags and noFocus.inv()) or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        } else {
            view.finishSearchInput()
            params.flags = (params.flags or noFocus) and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL.inv()
            params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED
        }
        try {
            windowManager.updateViewLayout(view, params)
        } catch (error: RuntimeException) {
            params.flags = previousFlags
            params.softInputMode = previousInputMode
            lastError = "悬浮选曲键盘切换失败：${error.message}"
            // If focus cannot be restored, remove the focusable window instead of leaving it active.
            if (!enabled) hideControls()
        }
    }

    fun hideControls() {
        controlsView?.let {
            it.finishSearchInput()
            runCatching { windowManager.removeViewImmediate(it) }
        }
        controlsView = null
        controlsParams = null
    }

    /** Clamp only after measurement; also called for configuration and content size changes. */
    fun controlsCover(x: Float, y: Float): Boolean {
        val view = controlsView ?: return false
        val position = IntArray(2)
        view.getLocationOnScreen(position)
        return x >= position[0] && x < position[0] + view.width &&
            y >= position[1] && y < position[1] + view.height
    }

    fun repositionControls() {
        val view = controlsView ?: return
        val params = controlsParams ?: return
        if (view.width <= 0 || view.height <= 0) return
        val (screenWidth, screenHeight) = currentScreenBounds()
        val x = OverlayDragMath.clamp(params.x, 0, view.width, screenWidth)
        val y = OverlayDragMath.clamp(params.y, 0, view.height, screenHeight)
        if (x != params.x || y != params.y) {
            params.x = x; params.y = y
            try {
                windowManager.updateViewLayout(view, params)
                saveControlsPosition(x, y)
            } catch (error: Exception) { lastError = "控制条位置更新失败:${error.message}" }
        }
    }

    /** 校准展示层:半透明参考框,永远不可触摸(见 OverlayWindowSpec 的不变量检查)。R8:同样补上失败反馈。 */
    fun showCalibrationDisplay(
        resolvedPoints: List<dev.skypiano.app.calibration.ResolvedKeyPoint>,
        areaWidthPx: Int,
        areaHeightPx: Int,
        areaLeftPx: Int,
        areaTopPx: Int
    ): Boolean {
        if (!OverlayPermission.hasOverlayPermission(context)) {
            lastError = "未获得悬浮窗权限(SYSTEM_ALERT_WINDOW),无法显示校准参考框"
            return false
        }
        val spec = OverlayWindowSpec.specFor(OverlaySurface.CALIBRATION_DISPLAY)
        OverlayWindowSpec.requireDisplayLayerNeverTouchable(spec, OverlaySurface.CALIBRATION_DISPLAY)
        val existing = calibrationDisplayView
        if (existing != null) {
            existing.update(resolvedPoints, areaWidthPx, areaHeightPx, areaLeftPx, areaTopPx)
            return true
        }
        val view = CalibrationDisplayOverlayView(context)
        return try {
            windowManager.addView(view, buildLayoutParams(spec, width = WindowManager.LayoutParams.MATCH_PARENT, fullScreen = true))
            calibrationDisplayView = view
            view.update(resolvedPoints, areaWidthPx, areaHeightPx, areaLeftPx, areaTopPx)
            lastError = null
            true
        } catch (error: Exception) {
            lastError = "创建校准展示层窗口失败:${error.message}"
            false
        }
    }

    fun hideCalibrationDisplay() {
        calibrationDisplayView?.let { runCatching { windowManager.removeView(it) } }
        calibrationDisplayView = null
    }

    internal fun showPracticeGuide(layout: KeyLayout): Boolean {
        if (!OverlayPermission.hasOverlayPermission(context)) {
            lastError = "没有悬浮窗权限，无法显示跟练提示"
            return false
        }
        hidePracticeGuide()
        hideCalibrationDisplay()
        val surface = OverlaySurface.PRACTICE_GUIDE
        val spec = OverlayWindowSpec.specFor(surface)
        OverlayWindowSpec.requireDisplayLayerNeverTouchable(spec, surface)
        val view = PracticeGuideOverlayView(context, layout)
        return try {
            windowManager.addView(view, buildLayoutParams(spec, WindowManager.LayoutParams.MATCH_PARENT, fullScreen = true))
            practiceGuideView = view
            lastError = null
            true
        } catch (error: RuntimeException) {
            lastError = "无法显示跟练提示：${error.message}"
            false
        }
    }

    internal fun updatePracticeGuide(frame: PracticeFrame) {
        practiceGuideView?.render(frame)
    }

    internal fun hidePracticeGuide() {
        val view = practiceGuideView ?: return
        view.visibility = View.GONE
        runCatching { windowManager.removeViewImmediate(view) }
        practiceGuideView = null
    }

    fun teardown() {
        hidePracticeGuide()
        hideCalibrationEdit()
        hideControls()
        hideCalibrationDisplay()
    }

    fun showCalibrationEdit(
        profile: CalibrationProfile,
        onSave: (CalibrationProfile) -> Unit,
        onCancel: () -> Unit,
        resetProfile: (CalibrationProfile) -> CalibrationProfile = CalibrationMapper::resetAll
    ): Boolean {
        if (!OverlayPermission.hasOverlayPermission(context) || calibrationEditView != null) {
            lastError = "悬浮权限不可用或已经在编辑"
            return false
        }
        val view = CalibrationEditOverlayView(context, profile, onSave, onCancel, resetProfile)
        return try {
            val params = buildLayoutParams(OverlayWindowSpec.specFor(OverlaySurface.CALIBRATION_EDIT),
                WindowManager.LayoutParams.MATCH_PARENT, fullScreen = true)
            windowManager.addView(view, params)
            calibrationEditView = view
            hideControls()
            hideCalibrationDisplay()
            lastError = null
            true
        } catch (error: Exception) {
            lastError = "校准编辑窗口创建失败:${error.message}"
            false
        }
    }

    fun setEditSaving(saving: Boolean) { calibrationEditView?.setSaving(saving) }
    fun showEditError(message: String) { calibrationEditView?.showStatus(message) }
    fun hideCalibrationEdit(): Boolean {
        val view = calibrationEditView ?: return true
        return try {
            windowManager.removeViewImmediate(view)
            calibrationEditView = null
            true
        } catch (error: IllegalArgumentException) {
            calibrationEditView = null // Already removed by the window manager.
            true
        } catch (error: Exception) {
            lastError = "校准编辑窗口关闭失败:${error.message}"
            false
        }
    }

    /**
     * R5 修复(docs/P2_CODEX_REVIEW.md):Android 12+ 下"触摸穿透型"悬浮层要真正不拦截点击,
     * 窗口的 LayoutParams.alpha 必须不超过系统的 getMaximumObscuringOpacityForTouch()(API31+,
     * 默认约 0.8)。旧版本完全没设置这个字段(默认 1.0,完全不透明),不能证明穿透真的生效。
     * 这里按 [OverlaySpec.maxWindowAlphaForTouchPassThrough] 查询系统实际上限后取较小值落地;
     * API31 以下没有这个 API,直接使用 spec 给出的建议值。本实现独立依据官方文档完成,未参考
     * 任何第三方项目源码。
     */
    private fun resolveWindowAlpha(spec: OverlaySpec): Float {
        val suggested = spec.maxWindowAlphaForTouchPassThrough ?: return 1f
        return if (android.os.Build.VERSION.SDK_INT >= 31) {
            // 该上限属于 InputManager(非 ViewConfiguration),方法为
            // getMaximumObscuringOpacityForTouch(),API31+ 才存在。
            val systemMax: Float = runCatching {
                val inputManager = context.getSystemService(android.hardware.input.InputManager::class.java)
                inputManager?.maximumObscuringOpacityForTouch ?: suggested
            }.getOrDefault(suggested)
            minOf(suggested, systemMax)
        } else {
            suggested
        }
    }

    private fun buildLayoutParams(
        spec: OverlaySpec,
        width: Int,
        fullScreen: Boolean = false
    ): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (!spec.touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (spec.allowTranslucent) flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (fullScreen) flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        val params = WindowManager.LayoutParams(
            width,
            if (fullScreen) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            android.graphics.PixelFormat.TRANSLUCENT
        )
        params.gravity = android.view.Gravity.TOP or android.view.Gravity.START
        params.alpha = resolveWindowAlpha(spec)
        return params
    }

    /** F06:读取上次保存的控制条位置;没有保存过时返回null,沿用buildLayoutParams的默认gravity定位。 */
    private fun loadSavedControlsPosition(): Pair<Int, Int>? {
        if (!positionPrefs.contains(KEY_CONTROLS_X) || !positionPrefs.contains(KEY_CONTROLS_Y)) return null
        return positionPrefs.getInt(KEY_CONTROLS_X, 0) to positionPrefs.getInt(KEY_CONTROLS_Y, 0)
    }

    private fun saveControlsPosition(x: Int, y: Int) {
        positionPrefs.edit().putInt(KEY_CONTROLS_X, x).putInt(KEY_CONTROLS_Y, y).apply()
    }

    @Suppress("DEPRECATION")
    private fun currentScreenBounds(): Pair<Int, Int> =
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            windowManager.currentWindowMetrics.let { metrics ->
                val bars = metrics.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.systemBars())
                (metrics.bounds.width() - bars.left - bars.right) to
                    (metrics.bounds.height() - bars.top - bars.bottom)
            }
        } else {
            val metrics = android.util.DisplayMetrics()
            windowManager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }

    private companion object {
        const val KEY_CONTROLS_X = "controls_x"
        const val KEY_CONTROLS_Y = "controls_y"
        const val KEY_CONTROLS_SIZE = "controls_size"
    }
}
