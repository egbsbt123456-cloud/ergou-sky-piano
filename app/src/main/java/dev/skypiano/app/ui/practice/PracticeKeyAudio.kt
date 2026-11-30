package dev.skypiano.app.ui.practice

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import dev.skypiano.app.R
import dev.skypiano.app.music.midi.MidiToSkyConverter
import kotlin.math.pow

/** Independent polyphonic taps using a locally synthesized C5 sample. */
internal class PracticeKeyAudio(context: Context) {
    private val pool = SoundPool.Builder()
        .setMaxStreams(15)
        .setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build())
        .build()
    private val streams = IntArray(15)
    private val sample: Int
    private var ready = false

    init {
        pool.setOnLoadCompleteListener { _, _, status -> ready = status == 0 }
        sample = pool.load(context, R.raw.practice_key, 1)
    }

    fun play(key: Int) {
        if (!ready) return
        if (streams[key] != 0) pool.stop(streams[key])
        val pitch = MidiToSkyConverter.pitchForKey(key)
        val rate = 2.0.pow((pitch - 72) / 12.0).toFloat()
        streams[key] = pool.play(sample, 0.45f, 0.45f, 1, 0, rate)
    }

    fun stop() {
        for (i in streams.indices) {
            if (streams[i] != 0) pool.stop(streams[i])
            streams[i] = 0
        }
    }

    fun release() {
        ready = false
        pool.release()
    }
}
