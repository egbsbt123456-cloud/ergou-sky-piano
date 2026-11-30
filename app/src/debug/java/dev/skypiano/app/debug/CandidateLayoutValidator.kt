package dev.skypiano.app.debug

/**
 * F01 修复(docs/P2_SHARED_ACCEPTANCE.md / 对应 R3):校准候选点集合在被当作真实派发坐标接受前,
 * 必须先校验是否全部落在给定的"测试区域边界"内,且每个坐标本身是有限数值(拒绝 NaN/无穷)。
 * 纯 Kotlin、不依赖 Android,方便在 JVM 单测里独立覆盖这条校验规则,不用依赖 Android View 的测量结果。
 *
 * 边界与候选点必须使用同一个坐标系(本项目里统一用屏幕绝对像素,与 TouchPadView 候选点的坐标系一致)。
 */
object CandidateLayoutValidator {

    /** 以屏幕绝对像素表示的矩形边界,left/top/right/bottom 四条边。 */
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float)

    /**
     * 校验 [points](每个元素是 x,y 坐标对)是否全部落在 [bounds] 内、坐标本身有限、且边界本身合法。
     * 返回 null 表示全部合法;否则返回人类可读的拒绝原因,只描述第一个违规点或违规边界。
     */
    fun validate(points: List<Pair<Float, Float>>, bounds: Bounds): String? {
        if (!bounds.left.isFinite() || !bounds.top.isFinite() || !bounds.right.isFinite() || !bounds.bottom.isFinite()) {
            return "测试区域边界本身无效(非有限数值)"
        }
        if (bounds.right <= bounds.left || bounds.bottom <= bounds.top) {
            return "测试区域宽高必须为正数"
        }
        if (points.isEmpty()) return "候选点列表为空"
        points.forEachIndexed { index, (x, y) ->
            if (!x.isFinite() || !y.isFinite()) {
                return "第${index}号候选点坐标无效(NaN或无穷)"
            }
            if (x < bounds.left || x > bounds.right || y < bounds.top || y > bounds.bottom) {
                return "第${index}号候选点(%.1f, %.1f)越出测试区域边界[%.1f,%.1f,%.1f,%.1f]"
                    .format(x, y, bounds.left, bounds.top, bounds.right, bounds.bottom)
            }
        }
        return null
    }
}
