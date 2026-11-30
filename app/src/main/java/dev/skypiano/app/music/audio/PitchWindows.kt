// Adapted window constants and overlap trimming from Spotify Basic Pitch v0.4.0.
// Copyright 2022 and 2024 Spotify AB. Licensed under Apache-2.0.
// Modified for streaming Android inference and a piano note decoder without pitch bends.
package dev.skypiano.app.music.audio

import dev.skypiano.app.music.midi.MidiConversionException
import dev.skypiano.app.music.midi.MidiNote
import kotlin.math.roundToInt

internal const val AUDIO_MODEL_RATE = 22_050
internal const val AUDIO_MAX_SECONDS = 10 * 60
internal const val WINDOW_SAMPLES = 43_844
internal const val WINDOW_FRAMES = 172
internal const val PITCH_COUNT = 88
private const val FRAME_SAMPLES = 256
private const val EDGE_FRAMES = 15
private const val EDGE_SAMPLES = EDGE_FRAMES * FRAME_SAMPLES
private const val WINDOW_STEP = WINDOW_SAMPLES - 2 * EDGE_SAMPLES

/** The only part of the input retained between inferences is the overlap. */
internal class PitchWindows(private val infer: (FloatArray, Int, Int) -> Unit) {
    private val input = FloatArray(WINDOW_SAMPLES)
    var audioSamples = 0
        private set
    private var filled = EDGE_SAMPLES
    private var firstSample = 0

    fun accept(sample: Float) {
        if (audioSamples == AUDIO_MODEL_RATE * AUDIO_MAX_SECONDS) {
            throw MidiConversionException("音频超过 10 分钟，请先剪短")
        }
        audioSamples++
        input[filled++] = sample
        if (filled == WINDOW_SAMPLES) {
            infer(input, firstSample, WINDOW_FRAMES - 2 * EDGE_FRAMES)
            input.copyInto(input, 0, WINDOW_STEP)
            filled -= WINDOW_STEP
            firstSample += WINDOW_STEP
        }
    }

    fun finish() {
        while (firstSample < audioSamples) {
            input.fill(0f, filled)
            val frames = ((audioSamples - firstSample + FRAME_SAMPLES - 1) / FRAME_SAMPLES)
                .coerceAtMost(WINDOW_FRAMES - 2 * EDGE_FRAMES)
            infer(input, firstSample, frames)
            input.copyInto(input, 0, WINDOW_STEP)
            filled = (filled - WINDOW_STEP).coerceAtLeast(0)
            firstSample += WINDOW_STEP
        }
    }
}

internal class PitchNoteDecoder {
    private val notes = mutableListOf<MidiNote>()
    private val starts = IntArray(PITCH_COUNT) { -1 }
    private val latest = IntArray(PITCH_COUNT)
    private val strength = FloatArray(PITCH_COUNT)
    private val previousOnset = FloatArray(PITCH_COUNT)

    fun accept(firstSample: Int, frames: Int, active: Array<FloatArray>, onsets: Array<FloatArray>) {
        for (frame in 0 until frames) {
            val sample = firstSample + frame * FRAME_SAMPLES
            val row = frame + EDGE_FRAMES
            for (pitch in 0 until PITCH_COUNT) {
                val energy = active[row][pitch]
                val onset = onsets[row][pitch]
                val newAttack = onset >= .5f && previousOnset[pitch] < .5f
                previousOnset[pitch] = onset
                if (starts[pitch] >= 0) {
                    when {
                        newAttack && sample - starts[pitch] >= MIN_NOTE_SAMPLES -> close(pitch, sample)
                        sample - latest[pitch] >= RELEASE_SAMPLES -> close(pitch, latest[pitch] + FRAME_SAMPLES)
                    }
                }
                if (starts[pitch] < 0 && (newAttack || energy >= .36f)) {
                    starts[pitch] = sample
                    latest[pitch] = sample
                    strength[pitch] = energy
                }
                if (starts[pitch] >= 0 && energy >= .30f) {
                    latest[pitch] = sample
                    strength[pitch] = maxOf(strength[pitch], energy)
                }
            }
        }
    }

    fun finish(audioSamples: Int): List<MidiNote> {
        for (pitch in 0 until PITCH_COUNT) {
            if (starts[pitch] >= 0) close(pitch, minOf(audioSamples, latest[pitch] + FRAME_SAMPLES))
        }
        if (notes.isEmpty()) throw MidiConversionException("没有识别到清晰的音符，请试试纯钢琴录音")
        return notes
    }

    private fun close(pitch: Int, end: Int) {
        val start = starts[pitch]
        starts[pitch] = -1
        if (end - start < MIN_NOTE_SAMPLES) return
        if (notes.size >= 50_000) throw MidiConversionException("识别出的音符太多，请缩短音频")
        notes += MidiNote(
            pitch = 21 + pitch,
            velocity = (strength[pitch] * 127).roundToInt().coerceIn(1, 127),
            startMs = start * 1000L / AUDIO_MODEL_RATE,
            endMs = end * 1000L / AUDIO_MODEL_RATE,
            trackIndex = 0
        )
    }

    private companion object {
        const val MIN_NOTE_SAMPLES = 8 * FRAME_SAMPLES
        const val RELEASE_SAMPLES = 5 * FRAME_SAMPLES
    }
}

/** Resamples a continuous PCM stream without restarting at codec buffer boundaries. */
internal class MonoResampler(private val sourceRate: Int, private val emit: (Float) -> Unit) {
    private var remaining = sourceRate
    private var weighted = 0f

    fun accept(sample: Float) {
        var available = AUDIO_MODEL_RATE
        while (available > 0) {
            val amount = minOf(remaining, available)
            weighted += sample * amount
            remaining -= amount
            available -= amount
            if (remaining == 0) {
                emit(weighted / sourceRate)
                remaining = sourceRate
                weighted = 0f
            }
        }
    }

    fun finish() {
        if (remaining < sourceRate) emit(weighted / (sourceRate - remaining))
    }
}
