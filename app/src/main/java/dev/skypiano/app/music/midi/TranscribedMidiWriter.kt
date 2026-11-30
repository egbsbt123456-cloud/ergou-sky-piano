package dev.skypiano.app.music.midi

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** Standard MIDI format 0, one piano track and a 1 ms tick at the declared tempo. */
internal object TranscribedMidiWriter {
    private data class Event(val timeMs: Long, val pitch: Int, val velocity: Int)

    fun write(notes: List<MidiNote>): ByteArray {
        val events = notes.flatMap { note ->
            listOf(Event(note.startMs, note.pitch, note.velocity), Event(note.endMs, note.pitch, 0))
        }.sortedWith(compareBy({ it.timeMs }, { it.velocity != 0 }, { it.pitch }))
        val track = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, -1, 0x51, 3, 0x07, -95, 0x20)) // 500,000 µs per beat
            var time = 0L
            for (event in events) {
                writeDelta((event.timeMs - time).toInt())
                write(if (event.velocity == 0) 0x80 else 0x90)
                write(event.pitch)
                write(event.velocity)
                time = event.timeMs
            }
            write(byteArrayOf(0, -1, 0x2f, 0))
        }
        return ByteArrayOutputStream().apply {
            DataOutputStream(this).use { out ->
                out.writeBytes("MThd")
                out.writeInt(6)
                out.writeShort(0)
                out.writeShort(1)
                out.writeShort(500)
                out.writeBytes("MTrk")
                out.writeInt(track.size())
                track.writeTo(out)
            }
        }.toByteArray()
    }

    private fun ByteArrayOutputStream.writeDelta(delta: Int) {
        var shift = 0
        while (delta ushr (shift + 7) != 0) shift += 7
        while (shift > 0) {
            write((delta ushr shift and 0x7f) or 0x80)
            shift -= 7
        }
        write(delta and 0x7f)
    }
}
