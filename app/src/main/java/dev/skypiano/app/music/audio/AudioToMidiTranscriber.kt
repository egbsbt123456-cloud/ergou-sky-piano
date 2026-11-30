package dev.skypiano.app.music.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import dev.skypiano.app.music.midi.MidiConversionException
import dev.skypiano.app.music.midi.MidiDocument
import dev.skypiano.app.music.midi.StandardMidiReader
import dev.skypiano.app.music.midi.TranscribedMidiWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class AudioMidiResult(val document: MidiDocument, val midi: ByteArray)

internal object AudioToMidiTranscriber {
    private const val MODEL = "basic-pitch/nmp.tflite"

    suspend fun convert(context: Context, uri: Uri, onProgress: (Int) -> Unit): AudioMidiResult =
        withContext(Dispatchers.IO) {
            val jobContext = currentCoroutineContext()
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?.substringBeforeLast('.')
                ?.takeIf { it.isNotBlank() } ?: "音频转谱"
            val model = context.assets.open(MODEL).use { it.readBytes() }
            val buffer = ByteBuffer.allocateDirect(model.size).order(ByteOrder.nativeOrder())
            buffer.put(model).rewind()
            val decoder = PitchNoteDecoder()
            val capacity = minOf(4, Runtime.getRuntime().availableProcessors())
            val notes = Interpreter(buffer, Interpreter.Options().setNumThreads(capacity)).use { interpreter ->
                val input = floatBuffer(WINDOW_SAMPLES)
                val noteOutput = floatBuffer(WINDOW_FRAMES * PITCH_COUNT)
                val onsetOutput = floatBuffer(WINDOW_FRAMES * PITCH_COUNT)
                val contourOutput = floatBuffer(WINDOW_FRAMES * PITCH_COUNT * 3)
                val audioFloats = input.asFloatBuffer()
                val noteFloats = noteOutput.asFloatBuffer()
                val onsetFloats = onsetOutput.asFloatBuffer()
                val active = Array(WINDOW_FRAMES) { FloatArray(PITCH_COUNT) }
                val onsets = Array(WINDOW_FRAMES) { FloatArray(PITCH_COUNT) }
                val signature = interpreter.signatureKeys.single()
                val inputs = mapOf("input_2" to input)
                val outputs = mapOf("note" to noteOutput, "onset" to onsetOutput, "contour" to contourOutput)
                val windows = PitchWindows { audio, first, count ->
                    jobContext.ensureActive()
                    audioFloats.rewind()
                    audioFloats.put(audio)
                    inputs.values.forEach { it.rewind() }
                    outputs.values.forEach { it.rewind() }
                    interpreter.runSignature(inputs, outputs, signature)
                    noteFloats.rewind()
                    onsetFloats.rewind()
                    for (row in 0 until WINDOW_FRAMES) {
                        noteFloats.get(active[row])
                        onsetFloats.get(onsets[row])
                    }
                    decoder.accept(first, count, active, onsets)
                }
                AudioPcmDecoder.decode(context, uri, jobContext::ensureActive, onProgress, windows::accept)
                windows.finish()
                decoder.finish(windows.audioSamples)
            }
            jobContext.ensureActive()
            val midi = TranscribedMidiWriter.write(notes)
            AudioMidiResult(MidiDocument("$name.mid", StandardMidiReader.read(midi)), midi)
        }

    private fun floatBuffer(size: Int): ByteBuffer =
        ByteBuffer.allocateDirect(size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
}

private object AudioPcmDecoder {
    private const val TIMEOUT_US = 10_000L

    fun decode(
        context: Context,
        uri: Uri,
        checkCancelled: () -> Unit,
        onProgress: (Int) -> Unit,
        emit: (Float) -> Unit
    ) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw MidiConversionException("文件里没有可解码的音频轨")
            val format = extractor.getTrackFormat(track)
            val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
            val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else 0
            if (duration > AUDIO_MAX_SECONDS * 1_000_000L) {
                throw MidiConversionException("音频超过 10 分钟，请先剪短")
            }
            extractor.selectTrack(track)
            val codec = MediaCodec.createDecoderByType(mime)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                readPcm(extractor, codec, format, duration, checkCancelled, onProgress, emit)
            } finally {
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    private fun readPcm(
        extractor: MediaExtractor,
        codec: MediaCodec,
        sourceFormat: MediaFormat,
        duration: Long,
        checkCancelled: () -> Unit,
        onProgress: (Int) -> Unit,
        emit: (Float) -> Unit
    ) {
        var inputEnded = false
        var outputEnded = false
        var pcm: PcmStream? = null
        var outputFormat = sourceFormat
        var lastProgress = -1
        var lastOutputAt = SystemClock.elapsedRealtime()
        val info = MediaCodec.BufferInfo()
        while (!outputEnded) {
            checkCancelled()
            if (!inputEnded) {
                val index = codec.dequeueInputBuffer(TIMEOUT_US)
                if (index >= 0) {
                    val input = requireNotNull(codec.getInputBuffer(index))
                    val size = extractor.readSampleData(input, 0)
                    inputEnded = size < 0
                    if (inputEnded) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            when (val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    outputFormat = codec.outputFormat
                    pcm?.checkFormat(outputFormat)
                }
                MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (SystemClock.elapsedRealtime() - lastOutputAt > 15_000) {
                        throw MidiConversionException("读取音频超时，请换一个本地文件")
                    }
                }
                else -> if (index >= 0) {
                    try {
                        if (info.size > 0) {
                            val stream = pcm ?: PcmStream(outputFormat, emit).also { pcm = it }
                            val bytes = requireNotNull(codec.getOutputBuffer(index)).order(ByteOrder.nativeOrder())
                            bytes.limit(info.offset + info.size)
                            bytes.position(info.offset)
                            stream.read(bytes)
                            if (duration > 0) {
                                val progress = (info.presentationTimeUs.toDouble() / duration * 100).toInt().coerceIn(0, 99)
                                if (progress > lastProgress) {
                                    lastProgress = progress
                                    onProgress(progress)
                                }
                            }
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    } finally {
                        codec.releaseOutputBuffer(index, false)
                    }
                    lastOutputAt = SystemClock.elapsedRealtime()
                }
            }
        }
        pcm?.finish()
    }

    private class PcmStream(format: MediaFormat, emit: (Float) -> Unit) {
        private val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        private val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        private val encoding = encoding(format)
        private val frameBytes = channels * when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
            else -> throw MidiConversionException("暂不支持该音频的采样格式")
        }
        private val resampler: MonoResampler

        init {
            if (rate !in 8_000..192_000 || channels !in 1..8) {
                throw MidiConversionException("暂不支持该音频的采样率或声道数")
            }
            resampler = MonoResampler(rate, emit)
        }

        fun checkFormat(format: MediaFormat) {
            if (rate != format.getInteger(MediaFormat.KEY_SAMPLE_RATE) ||
                channels != format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) || encoding != encoding(format)) {
                throw MidiConversionException("音频中途切换了采样格式，请先另存为 WAV")
            }
        }

        fun read(bytes: ByteBuffer) {
            if (bytes.remaining() % frameBytes != 0) throw MidiConversionException("音频帧不完整，请换一个文件")
            while (bytes.hasRemaining()) {
                var mono = 0f
                repeat(channels) {
                    mono += when (encoding) {
                        AudioFormat.ENCODING_PCM_8BIT -> ((bytes.get().toInt() and 0xff) - 128) / 128f
                        AudioFormat.ENCODING_PCM_16BIT -> bytes.short / 32768f
                        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                            val low = bytes.get().toInt() and 0xff
                            val middle = bytes.get().toInt() and 0xff
                            ((bytes.get().toInt() shl 16) or (middle shl 8) or low) / 8388608f
                        }
                        AudioFormat.ENCODING_PCM_32BIT -> bytes.int / 2147483648f
                        else -> bytes.float.let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    }
                }
                resampler.accept(mono / channels)
            }
        }

        fun finish() = resampler.finish()

        private fun encoding(format: MediaFormat): Int =
            if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            else AudioFormat.ENCODING_PCM_16BIT
    }
}
