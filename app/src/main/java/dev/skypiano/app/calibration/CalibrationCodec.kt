package dev.skypiano.app.calibration

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 校准配置列表的 JSON 编解码,纯 Kotlin、不依赖 Android/DataStore,方便在 JVM 单测中覆盖
 * "损坏数据""未来 schema""写入失败"相关场景(写入失败处理见 storage.CalibrationRepository,
 * 这里只负责把字符串变成/变回领域对象,不接触文件系统)。
 *
 * R1 修复(docs/P2_CODEX_REVIEW.md):旧版本 decode 会把无法识别的条目(未来 schema / 结构损坏)
 * 直接丢弃,上层只拿到过滤后的列表再整体 encode 写回,等价于把原始存储里的未识别条目永久删除。
 * 现在 decode 额外返回 [preservedRawElements]——按原始顺序保留"被跳过但原样不动"的 JsonElement,
 * encode 侧新增 [encodeWithPreserved],把已解析的 profiles 和这些保留元素一起写回,不再悄悄清空。
 */
object CalibrationCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(profiles: List<CalibrationProfile>): String =
        json.encodeToString(kotlinx.serialization.builtins.ListSerializer(CalibrationProfile.serializer()), profiles)

    /**
     * 把本次成功解析的 [profiles] 与解码时保留下来的 [preservedRawElements](未来 schema / 结构损坏的
     * 原始条目)合并编码。所有写路径(upsert/rename/delete)都必须用这个函数而不是 [encode],
     * 否则会重新丢失那些未识别元素——这正是 R1 的根因。
     */
    fun encodeWithPreserved(profiles: List<CalibrationProfile>, preservedRawElements: List<JsonElement>): String {
        val encodedProfiles = profiles.map { json.encodeToJsonElement(CalibrationProfile.serializer(), it) }
        val merged = JsonArray(encodedProfiles + preservedRawElements)
        return merged.toString()
    }

    /**
     * 解码结果:
     * - [profiles] 是本次成功解析且 schema 受支持的配置,顺序与输入一致。
     * - [skippedFutureSchema] 统计因 schemaVersion 高于 [CURRENT_SCHEMA_VERSION] 被跳过的条目数。
     * - [skippedCorrupted] 统计结构损坏、字段缺失或类型不匹配而无法解析的条目数。
     * - [fatalError] 非空表示整段 JSON 顶层结构都不是预期的数组(例如被截断或完全不是 JSON),
     *   此时 [profiles] 必为空列表,调用方不能据此清空已持久化的数据,应该保留旧状态并呈现这个错误。
     * - [preservedRawElements] 是 [skippedFutureSchema]/[skippedCorrupted] 两类条目的原始 JsonElement,
     *   按原始顺序保留,供写路径与已解析的 profiles 一起重新编码,避免数据丢失(R1)。
     */
    data class DecodeResult(
        val profiles: List<CalibrationProfile>,
        val skippedFutureSchema: Int,
        val skippedCorrupted: Int,
        val fatalError: String?,
        val preservedRawElements: List<JsonElement> = emptyList()
    )

    fun decode(raw: String): DecodeResult {
        if (raw.isBlank()) return DecodeResult(emptyList(), 0, 0, null)
        val root = try {
            json.parseToJsonElement(raw)
        } catch (error: SerializationException) {
            return DecodeResult(emptyList(), 0, 0, "JSON 解析失败,文件可能已损坏:${error.message}")
        }
        val array: JsonArray = try {
            root.jsonArray
        } catch (error: Exception) {
            // kotlinx.serialization 不同版本里 JsonElement.jsonArray 类型不匹配时抛出的
            // 具体异常类型(IllegalStateException/IllegalArgumentException)不保证一致,统一兜底。
            return DecodeResult(emptyList(), 0, 0, "顶层结构不是配置数组,文件可能已损坏:${error.message}")
        }
        val profiles = mutableListOf<CalibrationProfile>()
        val preserved = mutableListOf<JsonElement>()
        var skippedFutureSchema = 0
        var skippedCorrupted = 0
        for (element in array) {
            val schemaVersion = try {
                element.jsonObject["schemaVersion"]?.jsonPrimitive?.content?.toIntOrNull()
            } catch (error: Exception) {
                null
            }
            if (schemaVersion != null && schemaVersion > CURRENT_SCHEMA_VERSION) {
                skippedFutureSchema++
                preserved += element
                continue
            }
            try {
                profiles += json.decodeFromJsonElement(CalibrationProfile.serializer(), element)
            } catch (error: SerializationException) {
                skippedCorrupted++
                preserved += element
            } catch (error: IllegalArgumentException) {
                // CalibrationProfile 的 init{} 校验失败(例如尺寸为负)也归类为损坏条目,不让单个坏数据拖垮整体,
                // 但原始内容仍要保留,不能在重写时悄悄消失。
                skippedCorrupted++
                preserved += element
            }
        }
        return DecodeResult(profiles, skippedFutureSchema, skippedCorrupted, null, preserved)
    }
}
