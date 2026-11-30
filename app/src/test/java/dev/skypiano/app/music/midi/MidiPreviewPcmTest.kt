package dev.skypiano.app.music.midi

import dev.skypiano.app.music.MusicEvent
import dev.skypiano.app.music.MusicNote
import dev.skypiano.app.music.MusicScore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MidiPreviewPcmTest {
    @Test fun streamsIdenticalSamplesAcrossBlockSizesAndKeepsLeadingRest() {
        val score = score(listOf(0, 2, 4))
        val contiguous = MidiPreviewPcm(score)
        val expected = ShortArray(contiguous.frameCount.toInt())
        assertEquals(expected.size, contiguous.read(expected))
        assertEquals(0, contiguous.read(expected))
        assertTrue(expected.take(4_410).all { it.toInt() == 0 })
        assertTrue(expected.drop(4_410).any { it.toInt() != 0 })

        val stream = MidiPreviewPcm(score)
        val output = ShortArray(expected.size)
        val block = ShortArray(257)
        var position = 0
        while (position < output.size) {
            val count = stream.read(block)
            assertTrue(count > 0)
            block.copyInto(output, position, endIndex = count)
            position += count
        }
        assertArrayEquals(expected, output)
    }

    @Test fun rendersTargetPitchAndIncludesAdditionalChordVoices() {
        val c = render(score(listOf(0)))
        val d = render(score(listOf(1)))
        val chord = render(score(listOf(0, 2, 4)))
        assertTrue(crossings(d) > crossings(c))
        assertFalse(chord.contentEquals(c))
    }

    @Test fun seekRestoresActiveVoicesAndStartsAtRequestedFrame() {
        val score = score(listOf(0, 2, 4))
        val full = render(score)
        val pcm = MidiPreviewPcm(score)
        val frame = pcm.seekTo(175).toInt()
        assertEquals(7_717, frame)
        val segment = ShortArray(2_000)
        assertEquals(segment.size, pcm.read(segment))
        segment.forEachIndexed { index, sample ->
            assertTrue(kotlin.math.abs(full[frame + index].toInt() - sample.toInt()) <= 20)
        }
        pcm.seekTo(0)
        assertEquals(segment.size, pcm.read(segment))
        assertArrayEquals(full.copyOfRange(0, segment.size), segment)
    }

    private fun score(keys: List<Int>) = MusicScore(
        "Preview",
        listOf(MusicEvent(100, keys.map { MusicNote(it, 100, 300, 100) }))
    )

    private fun render(score: MusicScore): ShortArray {
        val pcm = MidiPreviewPcm(score)
        return ShortArray(pcm.frameCount.toInt()).also { pcm.read(it) }
    }

    private fun crossings(samples: ShortArray): Int =
        (5_000..14_000).count { samples[it - 1] <= 0 && samples[it] > 0 }
}
