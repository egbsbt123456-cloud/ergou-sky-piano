package dev.skypiano.app.music

enum class ScoreParseError {
    EMPTY, TOO_LARGE, ENCODING, INVALID_JSON, UNSUPPORTED_STRUCTURE, ENCRYPTED,
    TOO_MANY_NOTES, INVALID_KEY, MIXED_KEY_PREFIXES, INVALID_TIME, INVALID_DURATION,
    INVALID_VELOCITY, INVALID_METADATA
}

/** No raw file content is included in messages; noteIndex is zero-based when present. */
class ScoreParseException(
    val error: ScoreParseError,
    message: String,
    val noteIndex: Int? = null
) : IllegalArgumentException(message)

data class ParseOptions(
    val defaultDurationMs: Long = 60,
    val maxFileBytes: Int = 8 * 1024 * 1024,
    val maxNotes: Int = 100_000,
    val maxTimelineMs: Long = 24 * 60 * 60 * 1000L,
    val maxJsonDepth: Int = 32
) {
    init {
        require(defaultDurationMs > 0 && defaultDurationMs <= maxTimelineMs)
        require(maxFileBytes > 0 && maxNotes > 0 && maxTimelineMs > 0 && maxJsonDepth > 0)
    }
}

data class ScoreParseResult(val score: MusicScore, val sourceNoteCount: Int, val mergedDuplicateCount: Int, val sourceKeyPrefix: String = "0")


