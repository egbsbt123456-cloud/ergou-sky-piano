package dev.skypiano.app.music.midi

import dev.skypiano.app.music.MusicEvent
import dev.skypiano.app.music.MusicNote
import dev.skypiano.app.music.MusicScore
import kotlin.math.abs

internal data class MidiConversion(
    val score: MusicScore,
    val trackCount: Int,
    val sourceNoteCount: Int,
    val drumsSkipped: Int,
    val transpose: Int,
    val remappedNotes: Int,
    val mergedNotes: Int,
    val chordNotesRemoved: Int
)

/** Null means all melodic tracks or automatic transposition, respectively. */
internal data class MidiConversionOptions(
    val trackIndices: Set<Int>? = null,
    val transpose: Int? = null
) {
    init {
        require(transpose == null || transpose in TRANSPOSE_RANGE)
    }

    companion object {
        val TRANSPOSE_RANGE = -24..24
    }
}

internal object MidiToSkyConverter {
    private val pitches = intArrayOf(60, 62, 64, 65, 67, 69, 71, 72, 74, 76, 77, 79, 81, 83, 84)
    private const val MAX_CHORD_SIZE = 3

    private data class Mapping(val key: Int, val foldedOctaves: Int, val snappedSemitones: Int)

    fun pitchForKey(key: Int): Int = pitches[key]

    fun convert(document: MidiDocument, options: MidiConversionOptions = MidiConversionOptions()): MidiConversion {
        val midi = document.sequence
        val selected = options.trackIndices
        val notes = if (selected == null) midi.notes else midi.notes.filter { it.trackIndex in selected }
        if (notes.isEmpty()) throw MidiConversionException("请至少选择一条有旋律音符的音轨")
        val transpose = options.transpose ?: bestTranspose(notes)
        val mappings = Array(128) { map(it + transpose) }

        var remapped = 0
        var merged = 0
        var removed = 0
        val events = notes.groupBy { it.startMs }.toSortedMap().map { (time, source) ->
            val byKey = mutableMapOf<Int, MusicNote>()
            for (note in source) {
                val mapping = mappings[note.pitch]
                if (mapping.foldedOctaves != 0 || mapping.snappedSemitones != 0) remapped++
                val previous = byKey[mapping.key]
                if (previous != null) merged++
                byKey[mapping.key] = MusicNote(
                    mapping.key, time, maxOf(previous?.durationMs ?: 0, note.endMs - time),
                    maxOf(previous?.velocity ?: 0, note.velocity)
                )
            }
            val notes = byKey.values.sortedBy { it.key }
            val keep = if (notes.size <= MAX_CHORD_SIZE) notes else {
                val highest = notes.last()
                removed += notes.size - MAX_CHORD_SIZE
                (notes.dropLast(1).sortedWith(
                    compareByDescending<MusicNote> { it.velocity }.thenByDescending { it.key }
                ).take(MAX_CHORD_SIZE - 1) + highest).sortedBy { it.key }
            }
            MusicEvent(time, keep)
        }
        val title = document.fileName.substringAfterLast('/').substringAfterLast('\\')
            .substringBeforeLast('.').trim().ifBlank { "MIDI 琴谱" }
        return MidiConversion(MusicScore(title, events), midi.tracks.size, notes.size,
            midi.tracks.sumOf { it.drumCount }, transpose, remapped, merged, removed)
    }

    private fun bestTranspose(notes: List<MidiNote>): Int {
        val weights = LongArray(128)
        for (note in notes) weights[note.pitch] += 1 + (note.endMs - note.startMs).coerceAtMost(1000) / 125
        return MidiConversionOptions.TRANSPOSE_RANGE.minWith(compareBy<Int> { shift ->
            weights.indices.sumOf { pitch ->
                if (weights[pitch] == 0L) 0L else {
                    val result = map(pitch + shift)
                    weights[pitch] * (result.foldedOctaves * 3L + result.snappedSemitones * 6L)
                }
            }
        }.thenBy { abs(it) }.thenBy { it })
    }

    private fun map(pitch: Int): Mapping {
        var folded = pitch
        var octaves = 0
        while (folded < pitches.first()) { folded += 12; octaves++ }
        while (folded > pitches.last()) { folded -= 12; octaves++ }
        val key = pitches.indices.minBy { abs(pitches[it] - folded) }
        return Mapping(key, octaves, abs(pitches[key] - folded))
    }
}
