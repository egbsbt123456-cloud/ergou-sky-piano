package dev.skypiano.app.overlay

/**
 * F04/F05 修复(docs/P2_SHARED_ACCEPTANCE.md,对应R8绑定部分):把"是否该发起bindService""连接建立后
 * 是否该补show()"这类纯状态判断抽成可独立 JVM 单测的小状态机。真实的 bindService/Service 生命周期仍在
 * TouchTestActivity 里,这里只验证转移逻辑本身——未绑定/绑定中/已绑定三态,重复点击、迟到连接、
 * 提前退出、绑定请求失败时该如何复位。
 */
enum class OverlayBindState { UNBOUND, BINDING, BOUND }

class OverlayBindCoordinator {
    var state: OverlayBindState = OverlayBindState.UNBOUND
        private set

    var pendingShowAfterBind: Boolean = false
        private set

    /**
     * 用户点击"悬浮控制面板"按钮时调用。
     * 返回 true 表示调用方现在应该真正发起一次 bindService;返回 false 表示不需要(已经在绑定中,
     * 或已经绑定完成,调用方此时应改为直接调用 show())。
     */
    fun onTogglePressed(): Boolean = when (state) {
        OverlayBindState.UNBOUND -> {
            state = OverlayBindState.BINDING
            pendingShowAfterBind = true
            true
        }
        OverlayBindState.BINDING -> {
            // F04:绑定请求已经在路上,不重复发起bindService,只记录"待连接后显示"的意图。
            pendingShowAfterBind = true
            false
        }
        OverlayBindState.BOUND -> false
    }

    /** bindService() 本身调用失败(返回false)时调用,复位到未绑定状态。 */
    fun onBindRequestFailed() {
        state = OverlayBindState.UNBOUND
        pendingShowAfterBind = false
    }

    /**
     * 服务连接建立(onServiceConnected)时调用。[hostActive] 表示宿主页面此刻是否仍处于可显示状态
     * (例如 Activity 仍 resumed);如果用户在绑定尚未完成时就已经离开页面,这里应为 false。
     * 返回 true 表示调用方现在应该真正调用 show()。
     */
    fun onServiceConnected(hostActive: Boolean): Boolean {
        state = OverlayBindState.BOUND
        val shouldShow = pendingShowAfterBind && hostActive
        pendingShowAfterBind = false
        return shouldShow
    }

    fun onServiceDisconnected() {
        state = OverlayBindState.UNBOUND
        pendingShowAfterBind = false
    }

    /** 宿主主动调用unbindService(例如离开页面)时调用,无论当前处于绑定中还是已绑定都要清理。 */
    fun onUnbindRequested() {
        state = OverlayBindState.UNBOUND
        pendingShowAfterBind = false
    }
}
