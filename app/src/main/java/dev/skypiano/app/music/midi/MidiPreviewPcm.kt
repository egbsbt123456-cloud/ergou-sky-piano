package dev.skypiano.app.music.midi

import dev.skypiano.app.music.MusicScore
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/** Bounded PCM renderer using a synthesized tone for each of the same fifteen game keys. */
internal class MidiPreviewPcm(private val score: MusicScore) {
    private class Voice(val end: Long, val gain: Double) {
        var age = 0L
        var phase = 0.0
    }

    private val voices = arrayOfNulls<Voice>(15)
    private var frame = 0L
    private var eventIndex = 0
    val frameCount = frames(score.durationMs) + RELEASE

    fun seekTo(positionMs: Long): Long {
        frame = frames(positionMs.coerceIn(0, score.durationMs))
        eventIndex = 0
        voices.fill(null)
        while (eventIndex < score.events.size && frames(score.events[eventIndex].timeMs) < frame) {
            val event = score.events[eventIndex++]
            for (note in event.notes) {
                val end = frames(note.timeMs + note.durationMs)
                val age = frame - frames(event.timeMs)
                voices[note.key] = if (frame - end >= RELEASE) null else
                    Voice(end, note.velocity / 127.0).apply {
                        this.age = age
                        phase = age * phaseSteps[note.key] % WAVE_SIZE
                    }
            }
        }
        return frame
    }

    fun read(output: ShortArray): Int {
        val size = minOf(output.size.toLong(), frameCount - frame).toInt()
        for (index in 0 until size) {
            while (eventIndex < score.events.size && frames(score.events[eventIndex].timeMs) <= frame) {
                val event = score.events[eventIndex++]
                for (note in event.notes) {
                    voices[note.key] = Voice(frames(note.timeMs + note.durationMs), note.velocity / 127.0)
                }
            }
            var mix = 0.0
            for (key in voices.indices) {
                val voice = voices[key] ?: continue
                val tail = frame - voice.end
                if (tail >= RELEASE) {
                    voices[key] = null
                    continue
                }
                val attack = minOf(1.0, voice.age.toDouble() / ATTACK)
                val release = if (tail < 0) 1.0 else 1.0 - tail.toDouble() / RELEASE
                val decay = 1.0 / (1.0 + voice.age.toDouble() / SAMPLE_RATE * 2)
                mix += wave[voice.phase.toInt()] * voice.gain * attack * release * decay * 0.30
                voice.age++
                voice.phase += phaseSteps[key]
                if (voice.phase >= WAVE_SIZE) voice.phase -= WAVE_SIZE
            }
            output[index] = (mix / (1 + abs(mix)) * Short.MAX_VALUE).toInt().toShort()
            frame++
        }
        return size
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        private const val WAVE_SIZE = 2048
        private const val ATTACK = SAMPLE_RATE / 200
        private const val RELEASE = SAMPLE_RATE / 25
        private val wave = DoubleArray(WAVE_SIZE) { index ->
            val phase = 2 * PI * index / WAVE_SIZE
            (sin(phase) + 0.23 * sin(phase * 2) + 0.08 * sin(phase * 3)) / 1.31
        }
        private val phaseSteps = DoubleArray(15) { key ->
            val pitch = MidiToSkyConverter.pitchForKey(key)
            (440.0 * 2.0.pow((pitch - 69) / 12.0)) * WAVE_SIZE / SAMPLE_RATE
        }

        private fun frames(milliseconds: Long): Long = milliseconds * SAMPLE_RATE / 1000
    }
}
