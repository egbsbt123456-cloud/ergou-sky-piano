package dev.skypiano.app.music.midi

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import dev.skypiano.app.music.MusicScore
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

internal object MidiPreviewPlayer {
    private const val PCM = AudioFormat.ENCODING_PCM_16BIT
    private const val MONO = AudioFormat.CHANNEL_OUT_MONO
    private const val POLL_MS = 8L
    private const val STALL_TIMEOUT_MS = 3_000L

    suspend fun play(context: Context, score: MusicScore) = withContext(Dispatchers.IO) {
        val job = coroutineContext.job
        val manager = context.getSystemService(AudioManager::class.java)
            ?: throw IOException("无法访问手机音频")
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                if (change < 0) job.cancel()
            }
            .build()
        if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            throw IOException("手机音频暂不可用")
        }

        try {
            ensureActive()
            val sampleRate = MidiPreviewPcm.SAMPLE_RATE
            val minimum = AudioTrack.getMinBufferSize(sampleRate, MONO, PCM)
            if (minimum <= 0) throw IOException("手机暂不支持试听输出格式")
            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(AudioFormat.Builder().setEncoding(PCM).setSampleRate(sampleRate).setChannelMask(MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(minimum, sampleRate / 10))
                .build()
            try {
                if (track.state != AudioTrack.STATE_INITIALIZED) throw IOException("无法初始化试听输出")
                val pcm = MidiPreviewPcm(score)
                val samples = ShortArray(1024)
                // Queue enough silence for very short scores to cross the device's start threshold.
                val framesToWrite = maxOf(pcm.frameCount, track.bufferCapacityInFrames.toLong())
                var written = 0L
                var lastProgress = SystemClock.elapsedRealtime()
                track.play()
                while (written < framesToWrite) {
                    ensureActive()
                    val rendered = pcm.read(samples)
                    val size = minOf(samples.size.toLong(), framesToWrite - written).toInt()
                    if (rendered < size) samples.fill(0, rendered, size)
                    var offset = 0
                    while (offset < size) {
                        ensureActive()
                        val count = track.write(samples, offset, size - offset, AudioTrack.WRITE_NON_BLOCKING)
                        if (count < 0) throw IOException("试听输出中断")
                        if (count == 0) {
                            if (SystemClock.elapsedRealtime() - lastProgress > STALL_TIMEOUT_MS) {
                                throw IOException("试听输出无响应")
                            }
                            delay(POLL_MS)
                        } else {
                            offset += count
                            written += count
                            lastProgress = SystemClock.elapsedRealtime()
                        }
                    }
                }
                // Normal completion waits for the queued tail. Cancellation immediately flushes it.
                var head = track.playbackHeadPosition.toLong() and 0xffffffffL
                while (head < written) {
                    if (SystemClock.elapsedRealtime() - lastProgress > STALL_TIMEOUT_MS) {
                        throw IOException("试听输出无响应")
                    }
                    delay(POLL_MS)
                    val next = track.playbackHeadPosition.toLong() and 0xffffffffL
                    if (next > head) lastProgress = SystemClock.elapsedRealtime()
                    head = next
                }
            } finally {
                try {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                        track.flush()
                    }
                } finally {
                    track.release()
                }
            }
        } finally {
            manager.abandonAudioFocusRequest(focus)
        }
    }
}
