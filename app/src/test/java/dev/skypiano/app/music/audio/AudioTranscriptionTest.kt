package dev.skypiano.app.music.audio

import dev.skypiano.app.music.midi.MidiDocument
import dev.skypiano.app.music.midi.MidiNote
import dev.skypiano.app.music.midi.MidiToSkyConverter
import dev.skypiano.app.music.midi.StandardMidiReader
import dev.skypiano.app.music.midi.TranscribedMidiWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.EOFException
import java.io.File

class AudioTranscriptionTest {
    @Test
    fun windowsKeepOverlappingSamplesAndFlushTheTail() {
        val firstSamples = mutableListOf<Int>()
        val starts = mutableListOf<Float>()
        val frameCounts = mutableListOf<Int>()
        val windows = PitchWindows { samples, first, count ->
            firstSamples.add(first)
            starts.add(samples[15 * 256])
            frameCounts.add(count)
        }
        repeat(38_000) { windows.accept(it.toFloat()) }
        windows.finish()

        assertEquals(listOf(0, 36_164), firstSamples)
        assertEquals(listOf(0f, 36_164f), starts)
        assertEquals(listOf(142, 8), frameCounts)
    }

    @Test
    fun resamplerKeepsContinuousTimingAndAveragesInput() {
        val samples = mutableListOf<Float>()
        val resampler = MonoResampler(44_100, samples::add)
        listOf(1f, 0f, -1f, 1f, 1f).forEach(resampler::accept)
        resampler.finish()
        assertEquals(listOf(.5f, 0f, 1f), samples)
    }

    @Test
    fun writtenMidiRoundTripsChordAndRepeatedNote() {
        val notes = listOf(
            MidiNote(60, 90, 0, 200, 0),
            MidiNote(64, 87, 0, 270, 0),
            MidiNote(60, 88, 200, 370, 0),
            MidiNote(67, 84, 1200, 1550, 0)
        )
        val parsed = StandardMidiReader.read(TranscribedMidiWriter.write(notes))
        assertEquals(notes.toSet(), parsed.notes.toSet())
        assertEquals(4, parsed.tracks.single().noteCount)
    }

    @Test
    fun desktopRecordingCanEnterTheExistingSkyConversion() {
        val dir = System.getProperty("basicPitchCheckDir")?.let(::File)
        assumeTrue("Provide -PbasicPitchCheckDir to verify the full recording", dir?.isDirectory == true)
        val desktop = File(dir, "Satie-Gymnopedie-1-BasicPitch.mid")
        val frames = File(dir, "android-model-frames.bin")
        val officialNotes = StandardMidiReader.read(desktop.readBytes())
        assertTrue(officialNotes.notes.size > 200)
        assertTrue(officialNotes.notes.maxOf { it.endMs } > 175_000L)
        val officialScore = MidiToSkyConverter.convert(MidiDocument(desktop.name, officialNotes))
        assertTrue(officialScore.score.noteCount > 150)
        println("Official MIDI: ${officialNotes.notes.size} notes, Sky score ${officialScore.score.noteCount} notes, ${officialScore.score.durationMs}ms")

        val decoder = PitchNoteDecoder()
        val active = Array(WINDOW_FRAMES) { FloatArray(PITCH_COUNT) }
        val onsets = Array(WINDOW_FRAMES) { FloatArray(PITCH_COUNT) }
        val result = DataInputStream(frames.inputStream().buffered()).use { input ->
            val duration = input.readInt()
            while (true) {
                val first = try { input.readInt() } catch (_: EOFException) { break }
                val count = input.readInt()
                for (shape in listOf(active, onsets)) {
                    for (row in shape) for (key in row.indices) row[key] = input.readFloat()
                }
                decoder.accept(first, count, active, onsets)
            }
            decoder.finish(duration)
        }
        assertTrue(result.size > 200)
        assertTrue(result.maxOf { it.endMs } > 175_000L)
        val parsed = StandardMidiReader.read(TranscribedMidiWriter.write(result))
        val converted = MidiToSkyConverter.convert(MidiDocument("Satie.mid", parsed))
        assertTrue(converted.score.noteCount > 150)
        println("Android decoder from actual model frames: ${result.size} notes, Sky score ${converted.score.noteCount} notes, ${converted.score.durationMs}ms")
    }
}
