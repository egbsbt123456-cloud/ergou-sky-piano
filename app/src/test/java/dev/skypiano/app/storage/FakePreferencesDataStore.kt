package dev.skypiano.app.storage

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * F03 修复(docs/P2_SHARED_ACCEPTANCE.md):纯内存的 DataStore&lt;Preferences&gt; 测试替身,
 * 不依赖任何 Android 运行时 API(不经过真实磁盘文件、不需要 Context),用于在纯 JVM 单测里验证
 * CalibrationRepository 对事务性/取消传播的处理是否正确。
 *
 * 之所以不用 `androidx.datastore.preferences.core.PreferenceDataStoreFactory` 对接真实临时文件:
 * 已检索到多份社区报告显示该工厂方法常见用法依赖 `Context`/`InstrumentationRegistry`,在非
 * instrumented 的本地 JVM 单测环境下可能触发 Android stub 的"not mocked"限制,不是稳定可靠的路径。
 * 这个内存 Fake 100% 是纯 Kotlin 实现,能保证在 JVM 单测里稳定运行,同时仍能验证
 * [DataStore.updateData] 的事务串行化语义(用 [Mutex] 模拟"同一时刻只有一次写入生效")。
 */
class FakePreferencesDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
    private val state = MutableStateFlow(initial)
    private val mutex = Mutex()

    var readFailure: Throwable? = null
    var writeFailure: Throwable? = null
    override val data: Flow<Preferences> = flow {
        readFailure?.let { throw it }
        emitAll(state)
    }

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
        mutex.withLock {
            writeFailure?.let { throw it }
            val updated = transform(state.value)
            state.value = updated
            updated
        }
}
