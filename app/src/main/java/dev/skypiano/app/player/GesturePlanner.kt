package dev.skypiano.app.player

import dev.skypiano.app.music.MusicEvent
import dev.skypiano.app.music.MusicNote
import dev.skypiano.app.touch.*
import kotlin.math.roundToLong

class GesturePlanner(private val maxTouchDurationMs: Long = 200) {
    init { require(maxTouchDurationMs in 1..1000) }
    fun plan(event: MusicEvent, layout: KeyLayout, speed: Double, nextTimeMs: Long?, limits: TouchLimits): GesturePlan {
        require(speed.isFinite() && speed > 0)
        val untilNext = nextTimeMs?.let {
            require(it > event.timeMs)
            val gapMs = (it - event.timeMs) / speed
            // Allow Android to finish delivery and report completion before the next onset.
            val callbackReserveMs = minOf(25.0, gapMs / 2)
            minOf(gapMs * 0.60, gapMs - callbackReserveMs).toLong().coerceAtLeast(1)
        } ?: Long.MAX_VALUE
        val ceiling = minOf(maxTouchDurationMs, limits.maxDurationMs, untilNext)
        val playable = if (event.notes.size <= limits.maxStrokes) event.notes else {
            event.notes.sortedWith(compareByDescending<MusicNote> { it.velocity }.thenBy { it.key })
                .take(limits.maxStrokes).sortedBy { it.key }
        }
        return GesturePlan(playable.map { note ->
            val duration = (note.durationMs / speed).roundToLong().coerceAtLeast(1).coerceAtMost(ceiling)
            TouchStroke(note.key, layout.points[note.key], duration)
        }, layout.widthPx, layout.heightPx)
    }
}


