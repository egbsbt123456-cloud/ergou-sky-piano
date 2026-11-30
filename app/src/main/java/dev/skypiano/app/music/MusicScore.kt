package dev.skypiano.app.music

/** Milliseconds are song-relative absolute times, never delays between notes. */
data class MusicNote(val key: Int, val timeMs: Long, val durationMs: Long, val velocity: Int = 100) {
    init {
        require(key in 0..14) { "琴键必须在0～14之间" }
        require(timeMs >= 0 && durationMs > 0 && timeMs <= Long.MAX_VALUE - durationMs) { "音符时间或时长无效" }
        require(velocity in 0..127) { "力度必须在0～127之间" }
    }
}

data class MusicEvent(val timeMs: Long, val notes: List<MusicNote>) {
    init {
        require(timeMs >= 0 && notes.isNotEmpty()) { "事件时间无效或没有音符" }
        require(notes.all { it.timeMs == timeMs }) { "事件和音符时间必须一致" }
        require(notes.map { it.key }.distinct().size == notes.size) { "事件内不能重复琴键" }
    }
}

data class MusicScore(val name: String, val events: List<MusicEvent>, val author: String? = null) {
    init {
        require(name.isNotBlank() && events.isNotEmpty()) { "曲名和音符不能为空" }
        require(events.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs }) { "事件必须按时间严格递增" }
    }
    val noteCount: Int get() = events.sumOf { it.notes.size }
    val durationMs: Long get() = events.maxOf { event -> event.notes.maxOf { it.timeMs + it.durationMs } }
}

