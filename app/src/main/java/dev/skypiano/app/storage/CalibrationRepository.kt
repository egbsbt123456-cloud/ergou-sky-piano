package dev.skypiano.app.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.skypiano.app.calibration.CalibrationCodec
import dev.skypiano.app.calibration.CalibrationProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * 校准配置的本地持久化,只使用 DataStore(Preferences 版本),文件只落在本应用私有目录
 * (由 Context.preferencesDataStoreFile 决定,不经过 SAF、不写外部存储、不接触网络)。
 *
 * 依赖版本选择依据:androidx.datastore:datastore-preferences:1.1.1 是截至本批开发时的稳定正式版
 * (非 alpha/beta),minSdk 21+,与当前工程 minSdk 26 / compileSdk 36 / Kotlin 2.2.10 不冲突,
 * 且只需要 kotlinx-coroutines-android(项目已有 1.10.2)配合使用,不引入 Room 或网络库。
 *
 * R1/R7 修复(docs/P2_CODEX_REVIEW.md):
 * - 旧版本 upsert/rename/delete 都是"先 decode 过滤后的 profiles → 重新整体 encode 写回",
 *   会把文件里本来就存在的未识别(未来schema)/损坏条目直接丢弃;delete 甚至不检查 fatalError,
 *   顶层损坏时还能把内容整体改写成 []。现在所有写路径统一走 [writeTransform]:在同一个
 *   DataStore.edit{} 事务里读最新快照、检查 fatalError 阻断重写、用 encodeWithPreserved 把
 *   未识别元素原样带回。
 * - 新增 [readState] 把 decode 的损坏/未来schema/致命错误信息显式暴露给上层,不再把这些情况
 *   隐藏为"看起来空空如也的列表"。
 *
 * F03 修复(docs/P2_SHARED_ACCEPTANCE.md,对应 P2_FIX_CODEX_REVIEW.md 的R7复核意见):
 * - [select] 原来的"校验id存在性"用 `profiles.first()` 在事务外单独读了一次,和随后真正写入
 *   SELECTED_KEY 的 `dataStore.edit{}` 是两次独立的DataStore访问,中间如果profiles发生变化,
 *   可能校验通过但写入时已经不一致。现在改为把"读最新快照校验id存在"和"写入选中id"合并到同一个
 *   edit{}事务内完成。
 * - [delete] 原来先用 [writeTransform] 删除配置,成功后再用**第二次独立的** dataStore.edit
 *   加 runCatching 包裹去清理选择,如果这次操作被取消或失败会被 runCatching 吞掉,可能导致"配置已
 *   删除但selectedId仍指向被删除的id"的悬空选择。现在把"删除配置"和"如果删除的正是当前选中项就
 *   清除选择"合并到**同一个**edit{}事务内完成,不再分两次独立写入;CancellationException 显式
 *   重新抛出,不会被意外吞掉。
 * - [readState]/[profiles] 这两个 Flow 原来直接依赖 `dataStore.data`,如果底层IO失败会抛出异常
 *   导致整条Flow异常终止(collect方整体退出,可能表现为UI白屏/崩溃)。现在用 `.catch{}` 把这类
 *   读取异常转换成 ReadState 里的 fatalError 字段,CancellationException 仍会被显式重新抛出、
 *   正常参与结构化取消,不会被这层catch吞掉。
 */
class CalibrationRepository(private val dataStore: DataStore<Preferences>) {
    companion object {
        private val PROFILES_KEY = stringPreferencesKey("calibration_profiles_json")
        private val SELECTED_KEY = stringPreferencesKey("calibration_selected_id")

        /** 以应用私有 DataStore 文件构造仓库;Context 必须是 applicationContext,避免持有 Activity。 */
        fun create(context: Context): CalibrationRepository =
            CalibrationRepository(context.applicationContext.calibrationDataStore)
    }

    sealed interface Result {
        data object Success : Result
        data class Failure(val message: String) : Result
    }

    /** R7:把 decode 的完整状态(含跳过计数与致命错误)暴露出来,UI 不必只能看到"空列表"。 */
    data class ReadState(
        val profiles: List<CalibrationProfile>,
        val skippedFutureSchema: Int,
        val skippedCorrupted: Int,
        val fatalError: String?
    )

    /**
     * R7/F03:完整读取状态流,包含错误与跳过信息。上层应优先订阅这个而不是裸的 [profiles]。
     * 对底层 `dataStore.data` 的IO异常用 `.catch` 转换为 fatalError,CancellationException 除外
     * (重新抛出,正常参与协程结构化取消,不被这层吞掉)。
     */
    val readState: Flow<ReadState> = dataStore.data
        .map { preferences ->
            val decoded = CalibrationCodec.decode(preferences[PROFILES_KEY].orEmpty())
            ReadState(decoded.profiles, decoded.skippedFutureSchema, decoded.skippedCorrupted, decoded.fatalError)
        }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(ReadState(emptyList(), 0, 0, "本地存储读取失败:${error.message ?: error.javaClass.simpleName}"))
        }

    /** 兼容旧调用点的简化视图:直接复用 [readState],解析失败/损坏/未来schema的条目仍会被过滤。 */
    val profiles: Flow<List<CalibrationProfile>> = readState.map { it.profiles }

    val selectedProfileId: Flow<String?> = dataStore.data
        .map { preferences -> preferences[SELECTED_KEY] }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(null)
        }

    suspend fun loadAllOnce(): List<CalibrationProfile> = profiles.first()

    /**
     * 所有写路径共用的核心:在同一个 edit{} 事务内读最新快照、检查 fatalError、应用 [transform]
     * 得到新的 profiles 列表,再用 encodeWithPreserved 把未识别元素一起写回。
     * [transform] 返回 null 表示本次不需要变更 profiles 列表(例如 delete 时目标本来就不存在)。
     */
    private suspend fun writeTransform(transform: (current: List<CalibrationProfile>) -> List<CalibrationProfile>?): Result =
        try {
            dataStore.edit { preferences ->
                val decoded = CalibrationCodec.decode(preferences[PROFILES_KEY].orEmpty())
                if (decoded.fatalError != null) {
                    throw IOException("当前持久化内容已损坏,拒绝在损坏状态上继续写入:${decoded.fatalError}")
                }
                val next = transform(decoded.profiles) ?: decoded.profiles
                preferences[PROFILES_KEY] = CalibrationCodec.encodeWithPreserved(next, decoded.preservedRawElements)
            }
            Result.Success
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.Failure(error.message ?: "写入校准配置失败,原因未知")
        }

    /** 新增或更新(按 id 匹配)一套配置,写入前会先读最新快照,保证不是基于过期内存状态覆盖。 */
    suspend fun upsert(profile: CalibrationProfile): Result =
        writeTransform { current -> current.filterNot { it.id == profile.id } + profile }

    suspend fun rename(id: String, newName: String): Result {
        if (newName.isBlank()) return Result.Failure("配置名称不能为空")
        return writeTransform { current ->
            if (current.none { it.id == id }) throw IOException("找不到 id=$id 的配置,可能已被删除")
            current.map { if (it.id == id) it.copy(name = newName) else it }
        }
    }

    /**
     * F03 修复:删除配置与"如果删除的正是当前选中项就清除选择"合并到**同一个**edit{}事务内完成,
     * 不再像旧版本那样分两次独立写入(第二次还用runCatching包裹可能吞掉取消/失败,留下悬空选择)。
     */
    suspend fun delete(id: String): Result = try {
        dataStore.edit { preferences ->
            val decoded = CalibrationCodec.decode(preferences[PROFILES_KEY].orEmpty())
            if (decoded.fatalError != null) {
                throw IOException("当前持久化内容已损坏,拒绝在损坏状态上继续写入:${decoded.fatalError}")
            }
            val next = decoded.profiles.filterNot { it.id == id }
            preferences[PROFILES_KEY] = CalibrationCodec.encodeWithPreserved(next, decoded.preservedRawElements)
            if (preferences[SELECTED_KEY] == id) preferences.remove(SELECTED_KEY)
        }
        Result.Success
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.Failure(error.message ?: "删除校准配置失败,原因未知")
    }

    /**
     * 选中某套配置。F03 修复:现在把"校验 [id] 是否存在于当前已解析的配置中"和"写入选中id"合并到
     * 同一个 edit{} 事务内完成(事务内读到的快照即为最新快照),不存在则返回 Failure 而不是把选择
     * 静默指向一个悬空 id——调用方(UI)不应该在这种情况下假装选择已生效。
     */
    suspend fun select(id: String): Result = try {
        var missing = false
        dataStore.edit { preferences ->
            val decoded = CalibrationCodec.decode(preferences[PROFILES_KEY].orEmpty())
            if (decoded.profiles.none { it.id == id }) {
                missing = true
                return@edit
            }
            preferences[SELECTED_KEY] = id
        }
        if (missing) Result.Failure("配置 id=$id 不存在或已被删除,无法选中") else Result.Success
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.Failure(error.message ?: "选择配置失败,原因未知")
    }

    suspend fun clearSelection(): Result = try {
        dataStore.edit { preferences -> preferences.remove(SELECTED_KEY) }
        Result.Success
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.Failure(error.message ?: "清除选择失败,原因未知")
    }
}

private val Context.calibrationDataStore: DataStore<Preferences> by preferencesDataStore(name = "skypiano_calibration")
