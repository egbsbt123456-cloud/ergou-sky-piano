package dev.skypiano.app.music.recording

import dev.skypiano.app.music.MusicEvent
import dev.skypiano.app.music.MusicNote
import dev.skypiano.app.music.MusicScore

/** Captures a single take from the keyboard's monotonic touch timestamps. */
internal class ScoreRecorder {
    private data class Tap(val key: Int, val startMs: Long, val durationMs: Long)
    private val active = mutableMapOf<Int, Long>()
    private val taps = mutableListOf<Tap>()

    fun press(key: Int, timeMs: Long) {
        require(key in 0..14 && timeMs >= 0)
        active.putIfAbsent(key, timeMs)
    }

    fun release(key: Int, timeMs: Long) {
        val start = active.remove(key) ?: return
        taps += Tap(key, start, (timeMs - start).coerceAtLeast(1L))
    }

    fun finish(timeMs: Long): MusicScore? {
        active.keys.toList().forEach { release(it, timeMs) }
        if (taps.isEmpty()) return null

        val ordered = taps.sortedBy { it.startMs }
        val origin = ordered.first().startMs
        val events = mutableListOf<MusicEvent>()
        val notes = mutableListOf<MusicNote>()
        var chordStart = 0L
        var eventTime = 0L
        for (tap in ordered) {
            val offset = tap.startMs - origin
            // Keep a rapid repeated key audible. Bound the chord window from its first key.
            if (offset - chordStart > CHORD_WINDOW_MS || notes.any { it.key == tap.key }) {
                events += MusicEvent(eventTime, notes.toList())
                notes.clear()
                chordStart = offset
                eventTime = maxOf(offset, eventTime + 1)
            }
            notes += MusicNote(tap.key, eventTime, tap.durationMs)
        }
        events += MusicEvent(eventTime, notes.toList())
        return MusicScore("我的演奏", events)
    }

    private companion object {
        const val CHORD_WINDOW_MS = 25L
    }
}
