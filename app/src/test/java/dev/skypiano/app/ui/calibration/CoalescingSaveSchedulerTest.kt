package dev.skypiano.app.ui.calibration

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * F02 修复验证:连续多次 [CoalescingSaveScheduler.schedule] 调用(模拟连续拖动触发的保存请求)时,
 * 中间尚未完成的调用应被取消,只有最后一次真正完成——保证"连续编辑后保存的是最新状态,不丢失增量"。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CoalescingSaveSchedulerTest {
    @Test fun onlyLastScheduledActionCompletesWhenCalledInRapidSuccession() = runTest {
        val completed = mutableListOf<Int>()
        val scheduler = CoalescingSaveScheduler(this)
        // 模拟连续3次拖动触发的保存请求,前两次应被取消,只有最后一次真正完成。
        scheduler.schedule { completed += 1 }
        scheduler.schedule { completed += 2 }
        scheduler.schedule { completed += 3 }
        advanceUntilIdle()
        assertEquals(listOf(3), completed)
    }

    @Test fun sequentialNonOverlappingCallsAllComplete() = runTest {
        val completed = mutableListOf<Int>()
        val scheduler = CoalescingSaveScheduler(this)
        scheduler.schedule { completed += 1 }
        advanceUntilIdle()
        scheduler.schedule { completed += 2 }
        advanceUntilIdle()
        assertEquals(listOf(1, 2), completed)
    }

    @Test fun singleScheduleCompletesNormally() = runTest {
        val completed = mutableListOf<Int>()
        val scheduler = CoalescingSaveScheduler(this)
        scheduler.schedule { completed += 42 }
        advanceUntilIdle()
        assertEquals(listOf(42), completed)
    }
}
