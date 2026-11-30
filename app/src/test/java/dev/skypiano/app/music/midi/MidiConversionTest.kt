package dev.skypiano.app.music.midi

import dev.skypiano.app.music.SkyStudioParser
import dev.skypiano.app.storage.ScoreLibrary
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MidiConversionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun readsFormatZeroRunningStatusAndVelocityZeroNoteOff() {
        val track = hex("00 90 3C 50 83 60 3C 00 00 40 48 83 60 40 00 00 FF 2F 00")
        val result = convert(smf(track), "recording.midi")
        assertEquals("recording", result.score.name)
        assertEquals(1, result.trackCount)
        assertEquals(0, result.transpose)
        assertEquals(listOf(0, 2), result.score.events.map { it.notes.single().key })
        assertEquals(listOf(0L, 500L), result.score.events.map { it.timeMs })
        assertEquals(1000L, result.score.durationMs)
    }

    @Test fun readsTempoChangesAcrossTracksAndSkipsPercussion() {
        val tempos = hex("00 FF 51 03 07 A1 20 83 60 FF 51 03 0F 42 40 00 FF 2F 00")
        val melody = hex("00 90 3C 50 87 40 80 3C 00 00 FF 2F 00")
        val drums = hex("00 99 24 7F 83 60 89 24 00 00 FF 2F 00")
        val result = convert(smf(tempos, melody, drums), "tempo.mid")
        assertEquals(3, result.trackCount)
        assertEquals(1, result.drumsSkipped)
        assertEquals(1, result.sourceNoteCount)
        assertEquals(1500L, result.score.events.single().notes.single().durationMs)
    }

    @Test fun simplifiesChordAndRoundTripsThroughPersistentLibraryAndExport() {
        val chord = hex(
            "00 90 3C 60 00 40 65 00 43 50 00 47 48 00 48 20 00 40 70 " +
                "83 60 80 3C 00 00 40 00 00 43 00 00 47 00 00 48 00 00 40 00 00 FF 2F 00"
        )
        val score = convert(smf(chord), "和弦.mid")
        assertEquals(0, score.transpose)
        assertEquals(1, score.mergedNotes)
        assertEquals(2, score.chordNotesRemoved)
        assertEquals(listOf(0, 2, 7), score.score.events.single().notes.map { it.key })
        val files = folder.newFolder()
        val saved = ScoreLibrary(files).importConverted(score.score)
        val reopened = ScoreLibrary(files)
        assertEquals(saved.id, reopened.snapshot().selectedId)
        assertEquals(score.score, SkyStudioParser().parse(reopened.export(saved.id)).score)
    }

    @Test fun mapsWideChromaticInputIntoFifteenKeys() {
        val track = hex("00 90 01 50 78 01 00 00 3C 50 78 3C 00 00 7E 50 78 7E 00 00 FF 2F 00")
        val result = convert(smf(track), "range.mid")
        assertEquals(3, result.score.noteCount)
        assertTrue(result.remappedNotes >= 2)
        assertTrue(result.score.events.all { it.notes.single().key in 0..14 })
    }

    @Test fun reportsUnsupportedAndMalformedInputs() {
        val track = hex("00 90 3C 50 78 3C 00 00 FF 2F 00")
        val bytes = smf(track)
        assertTrue(assertThrows(MidiConversionException::class.java) {
            StandardMidiReader.read(smf(track, division = 0xe728))
        }.message.orEmpty().contains("SMPTE"))
        assertTrue(assertThrows(MidiConversionException::class.java) {
            StandardMidiReader.read(smf(track, format = 2))
        }.message.orEmpty().contains("格式"))
        assertThrows(MidiConversionException::class.java) { StandardMidiReader.read(bytes.copyOf(bytes.size - 1)) }
        assertThrows(MidiConversionException::class.java) {
            StandardMidiReader.read(smf(hex("00 99 24 50 78 89 24 00 00 FF 2F 00")))
        }
    }

    @Test fun selectsNamedTracksWhileKeepingTimingFromUnselectedTrack() {
        val tempos = hex("00 FF 51 03 0F 42 40 00 FF 2F 00")
        val melody = hex("00 FF 03 04 4C 65 61 64 00 90 3C 50 83 60 3C 00 00 FF 2F 00")
        val bass = hex("00 FF 03 04 42 61 73 73 00 91 43 45 83 60 43 00 00 FF 2F 00")
        val drums = hex("00 99 24 7F 83 60 89 24 00 00 FF 2F 00")
        val input = MidiDocument("tracks.mid", StandardMidiReader.read(smf(tempos, melody, bass, drums)))
        assertEquals(listOf(null, "Lead", "Bass", null), input.sequence.tracks.map { it.name })
        assertEquals(listOf(0, 1, 1, 0), input.sequence.tracks.map { it.noteCount })
        assertEquals(2, MidiToSkyConverter.convert(input).score.noteCount)

        val options = MidiConversionOptions(trackIndices = setOf(1), transpose = 2)
        val result = MidiToSkyConverter.convert(input, options)
        assertEquals(2, result.transpose)
        assertEquals(1, result.sourceNoteCount)
        assertEquals(1, result.drumsSkipped)
        val note = result.score.events.single().notes.single()
        assertEquals(1, note.key)
        assertEquals(1000L, note.durationMs)
        val library = ScoreLibrary(folder.newFolder())
        val saved = library.importConverted(result.score)
        assertEquals(result.score, SkyStudioParser().parse(library.export(saved.id)).score)

        assertThrows(MidiConversionException::class.java) {
            MidiToSkyConverter.convert(input, MidiConversionOptions(trackIndices = setOf(0, 3)))
        }
        assertThrows(MidiConversionException::class.java) {
            MidiToSkyConverter.convert(input, MidiConversionOptions(trackIndices = emptySet()))
        }
    }

    @Test fun manualZeroOverridesAutomaticTransposeAndRespectsBounds() {
        val track = hex("00 90 3D 50 83 60 3D 00 00 FF 2F 00")
        val input = MidiDocument("chromatic.mid", StandardMidiReader.read(smf(track)))
        assertEquals(-1, MidiToSkyConverter.convert(input).transpose)
        val manual = MidiToSkyConverter.convert(input, MidiConversionOptions(transpose = 0))
        assertEquals(0, manual.transpose)
        assertEquals(1, manual.remappedNotes)
        assertThrows(IllegalArgumentException::class.java) { MidiConversionOptions(transpose = 25) }
    }

    private fun convert(bytes: ByteArray, name: String) =
        MidiToSkyConverter.convert(MidiDocument(name, StandardMidiReader.read(bytes)))

    private fun hex(value: String) = value.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    private fun smf(vararg tracks: ByteArray, division: Int = 480, format: Int = if (tracks.size == 1) 0 else 1): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { midi ->
            midi.writeBytes("MThd")
            midi.writeInt(6)
            midi.writeShort(format)
            midi.writeShort(tracks.size)
            midi.writeShort(division)
            for (track in tracks) {
                midi.writeBytes("MTrk")
                midi.writeInt(track.size)
                midi.write(track)
            }
        }
        return bytes.toByteArray()
    }
}
