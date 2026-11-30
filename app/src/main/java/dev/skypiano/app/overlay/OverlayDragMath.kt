package dev.skypiano.app.overlay

/**
 * F06 修复(docs/P2_SHARED_ACCEPTANCE.md):把悬浮控制条拖动时"新位置必须限制在当前屏幕可见区域"的
 * 裁剪算法抽成纯函数,方便 JVM 单测覆盖边界情况,不依赖真实 Android View 的测量结果。
 */
object OverlayDragMath {
    /**
     * 在 [current] 基础上叠加 [delta] 后,把结果裁剪到 `[0, screenSize - viewSize]` 区间内
     * (当 viewSize >= screenSize 时下限退化为 0,不产生负的可用区间)。
     */
    fun clamp(current: Int, delta: Int, viewSize: Int, screenSize: Int): Int {
        val maxCoordinate = (screenSize - viewSize).coerceAtLeast(0)
        return (current + delta).coerceIn(0, maxCoordinate)
    }
}
