package dev.skypiano.app.calibration

import dev.skypiano.app.touch.KeyLayout
import dev.skypiano.app.touch.TouchPoint
import kotlin.math.max
import kotlin.math.min

/**
 * 纯 Kotlin 的校准坐标计算,不依赖任何 Android API,方便在 JVM 单测中验证。
 *
 * 职责边界:本对象只做“归一化 <-> 像素”的双向换算和几何变换,不接触 DataStore、WindowManager 或
 * AccessibilityService;落盘与系统悬浮窗分别在 storage/ 与 overlay/ 包中实现。
 */
object CalibrationMapper {

    /** 按 docs/DESIGN.md 8.2 节的 3x5 网格规划生成15个初始基准点,行优先编号 0..14。 */
    fun generateGrid(): List<NormalizedPoint> = (0 until KEY_COUNT).map { key ->
        val row = key / GRID_COLUMNS
        val column = key % GRID_COLUMNS
        NormalizedPoint(
            nx = (column + 0.5f) / GRID_COLUMNS,
            ny = (row + 0.5f) / GRID_ROWS
        )
    }

    /** 创建一套全新的默认配置:整体有效区域先占满屏幕,基准点为标准网格,偏移全部为零。 */
    fun createDefaultProfile(
        id: String,
        name: String,
        screenWidthPx: Int,
        screenHeightPx: Int,
        densityDpi: Int,
        orientation: ScreenOrientation,
        nowMs: Long,
        activeArea: ActiveArea = ActiveArea(0f, 0f, screenWidthPx.toFloat(), screenHeightPx.toFloat())
    ): CalibrationProfile = CalibrationProfile(
        id = id,
        name = name,
        createdAtMs = nowMs,
        updatedAtMs = nowMs,
        screenWidthPx = screenWidthPx,
        screenHeightPx = screenHeightPx,
        densityDpi = densityDpi,
        orientation = orientation,
        activeArea = activeArea,
        basePoints = generateGrid(),
        keyOffsets = List(KEY_COUNT) { NormalizedPoint(0f, 0f) }
    )

    /**
     * 整体平移有效区域(拖动校准框),单位为屏幕像素偏移量;超出屏幕边界的部分会被钳制回边界内,
     * 钳制时保持区域宽高不变(贴边而不是压扁)。
     */
    fun translate(profile: CalibrationProfile, dxPx: Float, dyPx: Float): CalibrationProfile {
        require(dxPx.isFinite() && dyPx.isFinite()) { "平移量不能是 NaN 或无穷" }
        val area = profile.activeArea
        val width = area.width
        val height = area.height
        val maxLeft = profile.screenWidthPx - width
        val maxTop = profile.screenHeightPx - height
        val newLeft = (area.left + dxPx).coerceIn(0f, max(0f, maxLeft))
        val newTop = (area.top + dyPx).coerceIn(0f, max(0f, maxTop))
        return profile.copy(
            activeArea = ActiveArea(newLeft, newTop, newLeft + width, newTop + height),
            updatedAtMs = profile.updatedAtMs
        )
    }

    /**
     * 以区域中心为锚点横纵独立缩放(scaleX、scaleY 各自作用于宽/高);scale=1 表示不变。
     * 结果会被钳制在屏幕边界内,且宽高不允许小于一个像素(防止产生零面积区域)。
     */
    fun scale(profile: CalibrationProfile, scaleX: Float, scaleY: Float): CalibrationProfile {
        require(scaleX.isFinite() && scaleY.isFinite() && scaleX > 0f && scaleY > 0f) { "缩放系数必须为正的有限数" }
        val area = profile.activeArea
        val centerX = (area.left + area.right) / 2f
        val centerY = (area.top + area.bottom) / 2f
        val newWidth = (area.width * scaleX).coerceIn(1f, profile.screenWidthPx.toFloat())
        val newHeight = (area.height * scaleY).coerceIn(1f, profile.screenHeightPx.toFloat())
        var left = centerX - newWidth / 2f
        var top = centerY - newHeight / 2f
        left = left.coerceIn(0f, max(0f, profile.screenWidthPx - newWidth))
        top = top.coerceIn(0f, max(0f, profile.screenHeightPx - newHeight))
        return profile.copy(activeArea = ActiveArea(left, top, left + newWidth, top + newHeight))
    }

    /** 等比例缩放,内部复用 [scale]。 */
    fun scaleUniform(profile: CalibrationProfile, scale: Float): CalibrationProfile =
        scale(profile, scale, scale)

    /** 单键微调:在现有偏移量上叠加 (dnx, dny),不裁剪越界(越界检测留给 [validateForMapping])。 */
    fun nudgeKey(profile: CalibrationProfile, key: Int, dnx: Float, dny: Float): CalibrationProfile {
        require(key in 0 until KEY_COUNT) { "键编号必须在 0..14" }
        require(dnx.isFinite() && dny.isFinite()) { "微调量不能是 NaN 或无穷" }
        val offsets = profile.keyOffsets.toMutableList()
        val current = offsets[key]
        offsets[key] = NormalizedPoint(current.nx + dnx, current.ny + dny)
        return profile.copy(keyOffsets = offsets)
    }

    /** 重置单个键的微调偏移为零,不影响基准点或其它键。 */
    fun resetKey(profile: CalibrationProfile, key: Int): CalibrationProfile {
        require(key in 0 until KEY_COUNT) { "键编号必须在 0..14" }
        val offsets = profile.keyOffsets.toMutableList()
        offsets[key] = NormalizedPoint(0f, 0f)
        return profile.copy(keyOffsets = offsets)
    }

    /** 重置整套配置:有效区域占满屏幕、基准点回到标准网格、全部偏移清零;方向/屏幕信息保持当前传入值。 */
    fun resetAll(profile: CalibrationProfile): CalibrationProfile = profile.copy(
        activeArea = ActiveArea(0f, 0f, profile.screenWidthPx.toFloat(), profile.screenHeightPx.toFloat()),
        basePoints = generateGrid(),
        keyOffsets = List(KEY_COUNT) { NormalizedPoint(0f, 0f) }
    )

    /** Pixel mapping uses the viewport size and orientation. Density is stored for reference. */
    fun matchesScreen(
        profile: CalibrationProfile,
        screenWidthPx: Int,
        screenHeightPx: Int,
        orientation: ScreenOrientation
    ): Boolean =
        profile.screenWidthPx == screenWidthPx &&
            profile.screenHeightPx == screenHeightPx &&
            profile.orientation == orientation

    /** 把 basePoints+keyOffsets 裁剪进 [0,1] 后换算到屏幕像素,附带是否发生裁剪的诊断信息。 */
    fun resolvePoints(profile: CalibrationProfile): List<ResolvedKeyPoint> {
        val area = profile.activeArea
        return (0 until KEY_COUNT).map { key ->
            val base = profile.basePoints[key]
            val offset = profile.keyOffsets[key]
            val rawNx = base.nx + offset.nx
            val rawNy = base.ny + offset.ny
            val clampedNx = rawNx.coerceIn(0f, 1f)
            val clampedNy = rawNy.coerceIn(0f, 1f)
            ResolvedKeyPoint(key, clampedNx, clampedNy, clampedNx != rawNx || clampedNy != rawNy)
        }
    }

    /**
     * 将一套配置映射为既有 touch.KeyLayout(绝对像素,widthPx/heightPx 为当前设备全屏尺寸)。
     *
     * 要求调用方传入的 [screenWidthPx]/[screenHeightPx] 与配置记录的屏幕状态一致(调用前应先用
     * [matchesScreen] 判断),否则这里会直接拒绝,不做“凑合换算”。
     *
     * 失败时抛出 [CalibrationMappingException],不直接依赖 KeyLayout 的 IllegalArgumentException 文本,
     * 方便上层区分“配置本身不合法”与“映射结果不合法”两类问题,同时附上原始原因。
     */
    fun toKeyLayout(profile: CalibrationProfile, screenWidthPx: Int, screenHeightPx: Int, orientation: ScreenOrientation): KeyLayout {
        if (!matchesScreen(profile, screenWidthPx, screenHeightPx, orientation)) {
            throw CalibrationMappingException(
                "配置的屏幕尺寸或方向已变化（${profile.screenWidthPx}×${profile.screenHeightPx}，" +
                    "${profile.orientation} → ${screenWidthPx}×${screenHeightPx}，$orientation），请重新校准"
            )
        }
        val area = profile.activeArea
        val resolved = resolvePoints(profile)
        val points = try {
            resolved.map { point ->
                val px = (area.left + point.nx * area.width)
                val py = (area.top + point.ny * area.height)
                // KeyLayout 要求严格小于宽高(半开区间),贴边时退让半个像素避免恰好越界。
                val clampedPx = min(px, screenWidthPx - 1f).coerceAtLeast(0f)
                val clampedPy = min(py, screenHeightPx - 1f).coerceAtLeast(0f)
                TouchPoint(clampedPx, clampedPy)
            }
        } catch (error: IllegalArgumentException) {
            throw CalibrationMappingException("校准坐标换算出的触点无效:${error.message}")
        }
        return try {
            KeyLayout(screenWidthPx, screenHeightPx, points)
        } catch (error: IllegalArgumentException) {
            throw CalibrationMappingException("校准配置映射出的15键布局不满足既有校验:${error.message}")
        }
    }

    /**
     * 在不构造 KeyLayout 的前提下预检配置是否可映射(例如用于校准编辑界面实时提示),
     * 返回 null 表示可以安全映射,否则返回人类可读的失败原因。
     */
    fun validateForMapping(profile: CalibrationProfile): String? {
        val resolved = resolvePoints(profile)
        val area = profile.activeArea
        if (area.width <= 0f || area.height <= 0f) return "有效区域宽高必须为正数"
        val pixelPoints = resolved.map { point ->
            (area.left + point.nx * area.width) to (area.top + point.ny * area.height)
        }
        val distinctCount = pixelPoints.map { (x, y) -> Pair(x.toInt(), y.toInt()) }.distinct().size
        if (distinctCount != KEY_COUNT) return "存在重合的键位,请检查缩放或微调是否过小"
        return null
    }
}
