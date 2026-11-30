package dev.skypiano.app.music

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Independent importer; Android/UI/URI and playback concerns are intentionally absent. */
class SkyStudioParser(private val options: ParseOptions = ParseOptions()) {
    fun parse(bytes: ByteArray, fileName: String = "未命名曲谱"): ScoreParseResult {
        if (bytes.size > options.maxFileBytes) fail(ScoreParseError.TOO_LARGE, "曲谱文件超过大小限制")
        if (bytes.isEmpty()) fail(ScoreParseError.EMPTY, "曲谱文件为空")
        return parse(decode(bytes), fileName)
    }

    fun parse(text: String, fileName: String = "未命名曲谱"): ScoreParseResult {
        if (text.length > options.maxFileBytes || text.toByteArray(Charsets.UTF_8).size > options.maxFileBytes) {
            fail(ScoreParseError.TOO_LARGE, "曲谱文本超过大小限制")
        }
        val source = text.removePrefix("\uFEFF").trim()
        if (source.isEmpty()) fail(ScoreParseError.EMPTY, "曲谱内容为空")
        checkDepth(source)
        val root = try { Json.parseToJsonElement(source) } catch (_: SerializationException) {
            fail(ScoreParseError.INVALID_JSON, "曲谱不是完整有效的JSON")
        } catch (_: IllegalArgumentException) {
            fail(ScoreParseError.INVALID_JSON, "曲谱不是完整有效的JSON")
        }
        val (notes, metadata) = unwrap(root)
        if (notes.isEmpty()) fail(ScoreParseError.EMPTY, "曲谱没有音符")
        if (notes.size > options.maxNotes) fail(ScoreParseError.TOO_MANY_NOTES, "音符数量超过限制")
        val name = optionalText(metadata, "name")?.takeIf { it.isNotBlank() }
            ?: fileName.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.')
                .ifBlank { "未命名曲谱" }
        val author = optionalText(metadata, "author")?.takeIf { it.isNotBlank() }
        val parsedWithPrefixes = notes.mapIndexed { index, element -> parseNote(element, index) }
        val prefixes = parsedWithPrefixes.map { it.second }.toSet()
        if (prefixes.size != 1) fail(ScoreParseError.MIXED_KEY_PREFIXES, "文件混用了不同琴键前缀，暂不自动合并，请先拆分")
        val parsed = parsedWithPrefixes.map { it.first }
        val events = parsed.groupBy { it.timeMs }.toSortedMap().map { (time, atTime) ->
            val unique = atTime.groupBy { it.key }.toSortedMap().map { (_, sameKey) ->
                MusicNote(sameKey.first().key, time, sameKey.maxOf { it.durationMs }, sameKey.maxOf { it.velocity })
            }
            MusicEvent(time, unique)
        }
        val score = MusicScore(name, events, author)
        return ScoreParseResult(score, parsed.size, parsed.size - score.noteCount, prefixes.single())
    }

    private fun decode(bytes: ByteArray): String {
        fun byteAt(i: Int) = bytes.getOrNull(i)?.toInt()?.and(255)
        val (charset, offset) = when {
            byteAt(0) == 0xEF && byteAt(1) == 0xBB && byteAt(2) == 0xBF -> Charsets.UTF_8 to 3
            byteAt(0) == 0xFF && byteAt(1) == 0xFE -> Charsets.UTF_16LE to 2
            byteAt(0) == 0xFE && byteAt(1) == 0xFF -> Charsets.UTF_16BE to 2
            byteAt(1) == 0 && byteAt(0) in JSON_START_BYTES -> Charsets.UTF_16LE to 0
            byteAt(0) == 0 && byteAt(1) in JSON_START_BYTES -> Charsets.UTF_16BE to 0
            else -> Charsets.UTF_8 to 0
        }
        return strictDecode(bytes, charset, offset)
    }

    private fun strictDecode(bytes: ByteArray, charset: Charset, offset: Int): String = try {
        charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
    } catch (_: CharacterCodingException) {
        fail(ScoreParseError.ENCODING, "曲谱编码损坏或不受支持，请使用UTF-8或UTF-16")
    }

    private fun unwrap(root: JsonElement): Pair<JsonArray, JsonObject?> = when (root) {
        is JsonObject -> wrapped(root)
        is JsonArray -> when {
            root.isEmpty() -> root to null
            root.any { it is JsonObject && "songNotes" in it } -> {
                if (root.size != 1) fail(ScoreParseError.UNSUPPORTED_STRUCTURE, "文件含多首歌曲或混合结构，请每次导入一首")
                wrapped(root[0] as JsonObject)
            }
            else -> root to null
        }
        else -> fail(ScoreParseError.UNSUPPORTED_STRUCTURE, "曲谱必须是音符数组或带songNotes的歌曲对象")
    }

    private fun wrapped(song: JsonObject): Pair<JsonArray, JsonObject> {
        song["isEncrypted"]?.let {
            if (it !is JsonPrimitive || it.isString || it.content !in setOf("true", "false")) {
                fail(ScoreParseError.INVALID_METADATA, "isEncrypted必须是布尔值")
            }
            if (it.content == "true") fail(ScoreParseError.ENCRYPTED, "加密曲谱暂不支持")
        }
        val notes = song["songNotes"] as? JsonArray
            ?: fail(ScoreParseError.UNSUPPORTED_STRUCTURE, "歌曲缺少有效的songNotes数组")
        return notes to song
    }

    private fun optionalText(song: JsonObject?, field: String): String? {
        val value = song?.get(field) ?: return null
        if (value === JsonNull) return null
        if (value !is JsonPrimitive || !value.isString) fail(ScoreParseError.INVALID_METADATA, "$field 必须是文本")
        return value.content.trim()
    }

    private fun parseNote(element: JsonElement, index: Int): Pair<MusicNote, String> {
        val note = element as? JsonObject
            ?: fail(ScoreParseError.UNSUPPORTED_STRUCTURE, "第${index + 1}个音符必须是对象", index)
        val raw = note["key"]
        if (raw !is JsonPrimitive || !raw.isString) fail(ScoreParseError.INVALID_KEY, "音符缺少文本琴键编号", index)
        val match = KEY.matchEntire(raw.content)
            ?: fail(ScoreParseError.INVALID_KEY, "琴键编号格式无效", index)
        val prefix = match.groupValues[1].ifEmpty { "0" }
        val key = match.groupValues[2].toIntOrNull()
            ?: fail(ScoreParseError.INVALID_KEY, "琴键编号无效", index)
        if (key !in 0..14) fail(ScoreParseError.INVALID_KEY, "琴键编号必须在0～14之间", index)
        val time = integer(note["time"], ScoreParseError.INVALID_TIME, "time", index)
        if (time !in 0..options.maxTimelineMs) fail(ScoreParseError.INVALID_TIME, "音符时间超出允许范围", index)
        val durationFields = listOf("durationMs", "duration").filter { it in note }
        val durations = durationFields.map { integer(note[it], ScoreParseError.INVALID_DURATION, it, index) }
        if (durations.distinct().size > 1) fail(ScoreParseError.INVALID_DURATION, "音符时长字段互相冲突", index)
        val duration = durations.firstOrNull() ?: options.defaultDurationMs
        if (duration <= 0 || duration > options.maxTimelineMs - time) {
            fail(ScoreParseError.INVALID_DURATION, "音符时长必须为正且结束时间不能超过限制", index)
        }
        val velocity = note["velocity"]?.let { integer(it, ScoreParseError.INVALID_VELOCITY, "velocity", index) } ?: 100L
        if (velocity !in 0..127) fail(ScoreParseError.INVALID_VELOCITY, "音符力度必须在0～127之间", index)
        return MusicNote(key, time, duration, velocity.toInt()) to prefix
    }

    private fun integer(value: JsonElement?, error: ScoreParseError, field: String, index: Int): Long {
        if (value !is JsonPrimitive || value.isString || !INTEGER.matches(value.content)) {
            fail(error, "$field 必须是整数", index)
        }
        return value.content.toLongOrNull() ?: fail(error, "$field 超出整数范围", index)
    }

    /** Bound nesting before constructing a JSON tree, respecting quoted/escaped characters. */
    private fun checkDepth(source: String) {
        var depth = 0
        var quoted = false
        var escaped = false
        for (char in source) {
            if (quoted) {
                if (escaped) escaped = false
                else if (char == '\\') escaped = true
                else if (char == '"') quoted = false
            } else {
                when (char) {
                    '"' -> quoted = true
                    '[', '{' -> {
                        depth++
                        if (depth > options.maxJsonDepth) fail(ScoreParseError.INVALID_JSON, "JSON嵌套过深")
                    }
                    ']', '}' -> depth--
                }
            }
        }
    }

    private fun fail(error: ScoreParseError, message: String, index: Int? = null): Nothing =
        throw ScoreParseException(error, message, index)

    private companion object {
        val KEY = Regex("(?:(0|[1-9][0-9]*)?Key)(0|[1-9][0-9]*)")
        val INTEGER = Regex("-?(0|[1-9][0-9]*)")
        val JSON_START_BYTES = setOf(9, 10, 13, 32, 91, 123)
    }
}


