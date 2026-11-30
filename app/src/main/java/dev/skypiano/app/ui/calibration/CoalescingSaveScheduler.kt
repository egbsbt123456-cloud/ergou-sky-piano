package dev.skypiano.app.ui.calibration

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

/**
 * F02 修复(docs/P2_SHARED_ACCEPTANCE.md,对应 docs/P2_FIX_CODEX_REVIEW.md 的 R6 复核意见):
 * 把"取消尚未完成的上一次保存任务,再用最新数据发起新的一次"这个合并策略抽成一个可独立 JVM 单测的
 * 小工具,不依赖 Compose 运行时。用于校准编辑界面连续拖动/缩放/单键微调时,保证同一时刻最多只有
 * 一次真正在途的持久化写入,且写入的始终是触发那一刻最新的数据——不会在拖动风暴下并发启动大量写入,
 * 也不会让旧的慢写入在后面完成时把新数据覆盖掉。
 */
class CoalescingSaveScheduler(private val scope: CoroutineScope) {
    private var pending: Job? = null

    suspend fun cancelAndJoin() { pending?.cancelAndJoin(); pending = null }

    /** 取消任何尚未完成的上一次 [schedule] 调用发起的任务,再发起新的一次。 */
    fun schedule(action: suspend () -> Unit) {
        pending?.cancel()
        pending = scope.launch { action() }
    }
}
