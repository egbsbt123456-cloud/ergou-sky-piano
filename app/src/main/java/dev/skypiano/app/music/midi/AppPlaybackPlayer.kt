package dev.skypiano.app.music.midi

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import dev.skypiano.app.music.MusicScore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** App audio controls and track ownership are confined to the main thread. */
internal object AppPlaybackPlayer {
    data class State(
        val scoreId: String? = null,
        val positionMs: Long = 0,
        val totalMs: Long = 0,
        val isPlaying: Boolean = false,
        val error: String? = null
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private val trackOwner = Mutex()
    private var job: Job? = null
    private var seekTargetMs: Long? = null

    fun togglePlayPause(context: Context, score: MusicScore, scoreId: String?) {
        val current = mutableState.value
        if (current.scoreId == scoreId && job?.isActive == true) {
            mutableState.value = current.copy(isPlaying = !current.isPlaying)
            return
        }
        val startAt = current.positionMs.takeIf { current.scoreId == scoreId && it < score.durationMs } ?: 0
        stop()
        mutableState.value = State(scoreId, startAt, score.durationMs, true)
        seekTargetMs = startAt
        job = scope.launch {
            try {
                trackOwner.withLock { runLoop(context.applicationContext, score) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = mutableState.value.copy(isPlaying = false, error = "播放失败，请重试")
            }
        }
    }

    fun seek(scoreId: String?, positionMs: Long, totalMs: Long) {
        val target = positionMs.coerceIn(0, totalMs)
        val current = mutableState.value
        if (current.scoreId != scoreId) stop()
        if (job?.isActive == true) seekTargetMs = target
        mutableState.value = State(scoreId, target, totalMs, mutableState.value.isPlaying)
    }

    fun pauseForBackground() {
        mutableState.value = mutableState.value.copy(isPlaying = false)
    }

    fun stop() {
        job?.cancel()
        job = null
        seekTargetMs = null
        mutableState.value = State()
    }

    private suspend fun runLoop(context: Context, score: MusicScore) {
        val manager = checkNotNull(context.getSystemService(AudioManager::class.java))
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val owner = currentCoroutineContext()[Job]
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ change ->
                if (change < 0 && owner?.isActive == true) pauseForBackground()
            }, Handler(Looper.getMainLooper()))
            .build()
        check(manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        try {
            val rate = MidiPreviewPcm.SAMPLE_RATE
            val minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(minimum > 0)
            val track = AudioTrack.Builder().setAudioAttributes(attributes)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(minimum, rate / 10)).build()
            try {
                check(track.state == AudioTrack.STATE_INITIALIZED)
                stream(track, score, rate)
            } finally {
                track.release()
            }
        } finally {
            manager.abandonAudioFocusRequest(focus)
        }
    }

    private suspend fun stream(track: AudioTrack, score: MusicScore, rate: Int) {
        val pcm = MidiPreviewPcm(score)
        val samples = ShortArray(1024)
        var remaining = 0
        var offset = 0
        var startFrame = 0L
        var queuedFrames = 0L
        while (currentCoroutineContext().isActive) {
            val target = seekTargetMs
            if (target != null) {
                seekTargetMs = null
                track.pause()
                track.flush()
                remaining = 0
                queuedFrames = 0
                startFrame = withContext(Dispatchers.Default) { pcm.seekTo(target) }
                if (seekTargetMs != null) continue
                if (target == score.durationMs) break
            }
            if (!mutableState.value.isPlaying) {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
                delay(20)
                continue
            }
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
            if (remaining == 0) {
                remaining = withContext(Dispatchers.Default) { pcm.read(samples) }
                offset = 0
                if (seekTargetMs != null || !mutableState.value.isPlaying) continue
            }
            val heard = track.playbackHeadPosition.toUInt().toLong()
            val position = ((startFrame + heard) * 1000 / rate).coerceAtMost(score.durationMs)
            mutableState.value = mutableState.value.copy(positionMs = position)
            if (remaining == 0) {
                if (heard >= queuedFrames) break
                delay(10)
                continue
            }
            val written = track.write(samples, offset, remaining, AudioTrack.WRITE_NON_BLOCKING)
            check(written >= 0)
            if (written == 0) delay(8) else {
                remaining -= written
                offset += written
                queuedFrames += written
            }
        }
        mutableState.value = mutableState.value.copy(positionMs = score.durationMs, isPlaying = false)
    }
}
