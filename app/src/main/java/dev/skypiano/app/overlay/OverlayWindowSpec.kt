package dev.skypiano.app.overlay

/**
 * 悬浮窗参数的"决策"部分,刻意与 android.view.WindowManager 解耦,方便 JVM 单测覆盖窗口类型/flags
 * 的选择逻辑本身。真正创建 WindowManager.LayoutParams 的代码在 OverlayWindowController 里,只做
 * "把这里算出来的 OverlaySpec 翻译成 Android 常量"这一件事,不包含判断逻辑。
 *
 * 三种悬浮层职责不同(docs/CLAUDE_TASK_P2.md 第3节"触控层与纯显示层分工清楚"):
 * - [OverlaySurface.PLAYBACK_CONTROLS]:常规控制面板(开始/暂停/停止/进度/校准入口等),必须可点击。
 * - [OverlaySurface.CALIBRATION_DISPLAY]:播放时叠加显示的半透明校准框参考线,不接收触摸,
 *   所有触摸必须穿透到下层游戏,否则会把游戏点击拦截到自己身上(docs/DESIGN.md 9.2 明确禁止)。
 * - [OverlaySurface.CALIBRATION_EDIT]:正在编辑校准(拖动/缩放/微调)时的悬浮层,必须可点击。
 *
 * 官方依据:
 * - TYPE_APPLICATION_OVERLAY 是 API26(minSdk 已是26)起唯一推荐的悬浮窗类型,见
 *   https://developer.android.com/reference/android/view/WindowManager.LayoutParams#TYPE_APPLICATION_OVERLAY
 * - FLAG_NOT_TOUCHABLE 使窗口不接收任何触摸事件,事件会继续传给下层窗口,见
 *   https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_NOT_TOUCHABLE
 * - FLAG_NOT_FOCUSABLE 避免悬浮窗抢键盘/输入焦点,配合触摸型窗口可以"可点击但不抢输入焦点",见
 *   https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_NOT_FOCUSABLE
 * - Android 12(API31)起,系统对"触摸穿透型"悬浮窗加强了防点击劫持限制:只有同时设置
 *   FLAG_NOT_TOUCHABLE 且窗口本身不参与命中测试的悬浮层才会被当作纯展示层放行;
 *   任何需要接收点击的悬浮层必须保持可感知的不透明度,不能靠极低透明度掩盖可点击区域,见
 *   https://developer.android.com/about/versions/12/behavior-changes-all#untrusted-touch-events
 */
enum class OverlaySurface { PLAYBACK_CONTROLS, CALIBRATION_DISPLAY, CALIBRATION_EDIT, PRACTICE_GUIDE }

data class OverlaySpec(
    val touchable: Boolean,
    val focusable: Boolean,
    /** Android 12+ 下,触摸穿透层必须完全不接收点击,不能用"半透明但仍可点"的折中方案。 */
    val mustFullyPassTouchesOnApi31Plus: Boolean,
    /** 是否允许半透明绘制(展示层允许,交互层出于防点击劫持通常保持足够不透明度)。 */
    val allowTranslucent: Boolean,
    /**
     * R5 修复(docs/P2_CODEX_REVIEW.md):Android 12+ 对 FLAG_NOT_TOUCHABLE 的"完全穿透"判定
     * 还要求窗口本身的 WindowManager.LayoutParams.alpha 不超过系统的
     * ViewConfiguration#getMaximumObscuringOpacityForTouch()(默认约 0.8);仅靠画笔半透明或
     * PixelFormat.TRANSLUCENT 不等于满足这个条件——旧版本完全没设置 LayoutParams.alpha(默认1.0,
     * 完全不透明),不能证明穿透真的生效。这个字段给出该展示层应当使用的窗口 alpha 上限,
     * 由 OverlayWindowController 在真正创建 LayoutParams 时查询系统实际上限后取较小值落地。
     * 参见 https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_NOT_TOUCHABLE
     */
    val maxWindowAlphaForTouchPassThrough: Float? = null
)

object OverlayWindowSpec {
    /** API26 起 TYPE_APPLICATION_OVERLAY 是唯一类型;minSdk 已是26,此处不做历史版本分支。 */
    const val REQUIRES_SDK_INT = 26

    fun specFor(surface: OverlaySurface): OverlaySpec = when (surface) {
        OverlaySurface.PLAYBACK_CONTROLS -> OverlaySpec(
            touchable = true, focusable = false, mustFullyPassTouchesOnApi31Plus = false, allowTranslucent = false
        )
        OverlaySurface.CALIBRATION_DISPLAY -> OverlaySpec(
            touchable = false, focusable = false, mustFullyPassTouchesOnApi31Plus = true, allowTranslucent = true,
            maxWindowAlphaForTouchPassThrough = 0.8f
        )
        OverlaySurface.PRACTICE_GUIDE -> OverlaySpec(
            touchable = false, focusable = false, mustFullyPassTouchesOnApi31Plus = true, allowTranslucent = true,
            maxWindowAlphaForTouchPassThrough = 0.68f
        )
        OverlaySurface.CALIBRATION_EDIT -> OverlaySpec(
            touchable = true, focusable = false, mustFullyPassTouchesOnApi31Plus = false, allowTranslucent = false
        )
    }

    /**
     * 校准播放时的展示层永远不能截获触摸(否则会挡住游戏本身的点击),这里做一次显式的不变量检查,
     * 供控制器在真正创建窗口前做一次"本来就不该走到这里"的防御性断言。
     */
    fun requireDisplayLayerNeverTouchable(spec: OverlaySpec, surface: OverlaySurface) {
        if (surface == OverlaySurface.CALIBRATION_DISPLAY || surface == OverlaySurface.PRACTICE_GUIDE) {
            require(!spec.touchable) { "琴键提示层不允许接收触摸" }
        }
    }
}
