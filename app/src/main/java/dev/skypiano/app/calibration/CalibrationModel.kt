package dev.skypiano.app.calibration

import kotlinx.serialization.Serializable

/**
 * P2 第一批:校准模型。
 *
 * 坐标约定(务必先读这里再看 CalibrationMapper):
 * - [activeArea] 是相对整台设备屏幕(由 [CalibrationProfile.screenWidthPx]/[screenHeightPx] 描述)的
 *   像素矩形,表示游戏在当前设备、当前方向下的有效可画键区域(不是全屏)。
 * - [basePoints] 保存15个键相对 [activeArea] 的归一化坐标(0..1,0为区域左/上边界,1为右/下边界),
 *   由 3x5 网格规划生成,随后可被整体拖动/缩放(改变 activeArea)影响。
 * - [keyOffsets] 是15个键各自独立的归一化微调偏移量,同样相对 activeArea 的宽高,叠加在 basePoints 之上。
 *   最终某键的归一化位置 = basePoints[i] + keyOffsets[i],裁剪进 [0,1] 区间后才换算成屏幕像素。
 * - 这样设计使得“整体拖动/缩放”只需修改 activeArea,不破坏每个键已经做好的手动微调;
 *   同时 schema 落盘的是归一化比例而不是像素值,方向或屏幕尺寸变化后仍可判断是否需要重新确认。
 *
 * 任何修改模型字段都必须同步 [CURRENT_SCHEMA_VERSION] 与 CalibrationCodec 的兼容策略。
 */

/** 归一化平面坐标,取值范围与具体语境相关(基准点要求 0..1,偏移允许越过 0..1 以便裁剪前检测越界)。 */
@Serializable
data class NormalizedPoint(val nx: Float, val ny: Float) {
    init {
        require(nx.isFinite() && ny.isFinite()) { "归一化坐标不能是 NaN 或无穷" }
    }
}

/** 游戏有效显示区域,使用相对屏幕的像素矩形描述,不是归一化值,因为屏幕尺寸本身已记录在 Profile 中。 */
@Serializable
data class ActiveArea(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init {
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()) {
            "有效区域坐标不能是 NaN 或无穷"
        }
        require(right > left && bottom > top) { "有效区域宽高必须为正数" }
    }
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

@Serializable
enum class ScreenOrientation { PORTRAIT, LANDSCAPE }

/** 既有15键 TouchDispatcher/KeyLayout 的键序:0..14,左上到右下,3行5列,行优先。 */
const val KEY_COUNT = 15
const val GRID_ROWS = 3
const val GRID_COLUMNS = 5
const val CURRENT_SCHEMA_VERSION = 1

/**
 * 一套可命名的校准配置。
 *
 * [id] 是稳定的唯一标识(建议使用 UUID 字符串),持久化与“当前选中配置”均以它为准,不使用 [name] 作为唯一键,
 * 允许用户把同名配置重命名、复制或删除而不破坏引用。
 */
@Serializable
data class CalibrationProfile(
    val id: String,
    val name: String,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val densityDpi: Int,
    val orientation: ScreenOrientation,
    val activeArea: ActiveArea,
    val basePoints: List<NormalizedPoint>,
    val keyOffsets: List<NormalizedPoint>
) {
    init {
        require(id.isNotBlank()) { "配置ID不能为空" }
        require(schemaVersion >= 1) { "schemaVersion 必须为正整数" }
        require(screenWidthPx > 0 && screenHeightPx > 0) { "屏幕尺寸必须为正数" }
        require(densityDpi > 0) { "屏幕密度必须为正数" }
        require(basePoints.size == KEY_COUNT) { "必须保存15个键的基准点" }
        require(keyOffsets.size == KEY_COUNT) { "必须保存15个键的独立偏移量" }
        require(activeArea.right <= screenWidthPx && activeArea.bottom <= screenHeightPx &&
            activeArea.left >= 0 && activeArea.top >= 0) { "有效区域不能超出屏幕边界" }
    }
}

/** 单键归一化位置裁剪后的结果,用于映射前的边界诊断。 */
data class ResolvedKeyPoint(val key: Int, val nx: Float, val ny: Float, val clamped: Boolean)

/** 校准映射/合法性相关的统一异常,区别于 touch 包里的 IllegalArgumentException,便于上层分类处理。 */
class CalibrationMappingException(message: String) : IllegalArgumentException(message)
