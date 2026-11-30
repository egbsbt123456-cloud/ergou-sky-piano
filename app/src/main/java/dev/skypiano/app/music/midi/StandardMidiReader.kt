package dev.skypiano.app.music.midi

internal class MidiConversionException(message: String) : IllegalArgumentException(message)

internal data class MidiNote(val pitch: Int, val velocity: Int, val startMs: Long, val endMs: Long, val trackIndex: Int)
internal data class MidiTrack(val index: Int, val name: String?, val noteCount: Int, val drumCount: Int)
internal data class MidiSequence(val notes: List<MidiNote>, val tracks: List<MidiTrack>)
internal data class MidiDocument(val fileName: String, val sequence: MidiSequence)

internal object StandardMidiReader {
    const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_NOTES = 100_000
    private const val MAX_TIME_MS = 86_400_000L

    private data class Start(val tick: Long, val velocity: Int)
    private data class TickNote(val pitch: Int, val velocity: Int, val start: Long, val end: Long, val trackIndex: Int)
    private data class Tempo(val tick: Long, val micros: Int)
    private data class Segment(val tick: Long, val scaledMicros: Long, val tempo: Int)

    fun read(bytes: ByteArray): MidiSequence {
        if (bytes.size > MAX_BYTES) fail("MIDI 文件超过 8 MB")
        val source = Cursor(bytes)
        if (source.tag() != "MThd") fail("请选择标准 MIDI 文件（.mid 或 .midi）")
        val header = source.chunk()
        val format = header.u16()
        val trackCount = header.u16()
        val division = header.u16()
        if (format !in 0..1) fail("只支持 MIDI 格式 0 和 1")
        if (trackCount == 0 || (format == 0 && trackCount != 1)) fail("MIDI 轨道数量无效")
        if (division and 0x8000 != 0) fail("暂不支持 SMPTE 时间基准")
        if (division == 0) fail("MIDI 节拍分辨率无效")

        val notes = mutableListOf<TickNote>()
        val tempos = mutableListOf<Tempo>()
        val trackInfo = mutableListOf<MidiTrack>()
        var starts = 0
        var tracks = 0
        while (tracks < trackCount) {
            val tag = source.tag()
            val track = source.chunk()
            if (tag != "MTrk") continue
            val trackIndex = tracks++
            var name: String? = null
            var melodicStarts = 0
            var drums = 0
            var tick = 0L
            var running = 0
            val active = mutableMapOf<Int, ArrayDeque<Start>>()
            var ended = false
            while (!track.done && !ended) {
                tick += track.vlq()
                val first = track.byte()
                val firstData: Int?
                val status: Int
                if (first < 0x80) {
                    if (running == 0) fail("MIDI 轨道缺少 Running Status")
                    status = running
                    firstData = first
                } else {
                    status = first
                    firstData = null
                }
                when (status) {
                    0xff -> {
                        running = 0
                        val kind = track.byte()
                        val payload = track.slice(track.vlq())
                        when (kind) {
                            0x03 -> if (name == null) name = payload.trackName()
                            0x51 -> {
                                if (payload.remaining != 3) fail("MIDI 速度事件长度无效")
                                val value = (payload.u16() shl 8) or payload.byte()
                                if (value == 0) fail("MIDI 速度事件无效")
                                if (tempos.size >= MAX_NOTES) fail("MIDI 速度事件过多")
                                tempos += Tempo(tick, value)
                            }
                            0x2f -> {
                                if (!payload.done) fail("MIDI 轨道结束事件无效")
                                ended = true
                            }
                        }
                    }
                    0xf0, 0xf7 -> {
                        running = 0
                        track.slice(track.vlq())
                    }
                    in 0x80..0xef -> {
                        running = status
                        val kind = status and 0xf0
                        val channel = status and 0x0f
                        val pitch = firstData ?: track.data()
                        val velocity = if (kind == 0xc0 || kind == 0xd0) 0 else track.data()
                        if (kind == 0x90 && velocity > 0) {
                            if (++starts > MAX_NOTES) fail("MIDI 音符超过 100000 个")
                            if (channel == 9) drums++ else {
                                melodicStarts++
                                val key = channel * 128 + pitch
                                active.getOrPut(key) { ArrayDeque() }.addLast(Start(tick, velocity))
                            }
                        } else if ((kind == 0x80 || kind == 0x90) && channel != 9) {
                            val queue = active[channel * 128 + pitch]
                            val start = queue?.removeFirstOrNull()
                            if (start != null) notes += TickNote(pitch, start.velocity, start.tick, tick, trackIndex)
                        }
                    }
                    else -> fail("MIDI 轨道包含不支持的系统事件")
                }
            }
            if (!ended) fail("MIDI 轨道缺少结束事件")
            trackInfo += MidiTrack(trackIndex, name, melodicStarts, drums)
            for ((key, queue) in active) {
                for (start in queue) notes += TickNote(key % 128, start.velocity, start.tick, tick, trackIndex)
            }
        }
        if (notes.isEmpty()) fail("MIDI 中没有可转换的旋律音符")
        val cap = MAX_TIME_MS * 1000 * division
        val segments = mutableListOf(Segment(0, 0, 500_000))
        for (tempo in tempos.sortedBy { it.tick }) {
            val last = segments.last()
            val offset = accumulate(last, tempo.tick, cap)
            val item = Segment(tempo.tick, offset, tempo.micros)
            if (last.tick == tempo.tick) segments[segments.lastIndex] = item else segments += item
        }
        fun milliseconds(tick: Long): Long {
            val index = segments.binarySearchBy(tick) { it.tick }.let { if (it < 0) -it - 2 else it }
            val scaled = accumulate(segments[index], tick, cap)
            if (scaled > cap) fail("MIDI 演奏时间超过 24 小时")
            return scaled / (division * 1000L)
        }
        val timed = notes.map {
            val start = milliseconds(it.start)
            val end = maxOf(start + 1, milliseconds(it.end))
            if (end > MAX_TIME_MS) fail("MIDI 演奏时间超过 24 小时")
            MidiNote(it.pitch, it.velocity, start, end, it.trackIndex)
        }
        return MidiSequence(timed, trackInfo)
    }

    private fun accumulate(base: Segment, tick: Long, cap: Long): Long {
        if (base.scaledMicros > cap || tick - base.tick > (cap - base.scaledMicros) / base.tempo) return cap + 1
        return base.scaledMicros + (tick - base.tick) * base.tempo
    }

    private class Cursor(private val bytes: ByteArray, start: Int = 0, private val end: Int = bytes.size) {
        private var position = start
        val remaining get() = end - position
        val done get() = remaining == 0

        fun byte(): Int {
            if (done) fail("MIDI 文件或轨道已截断")
            return bytes[position++].toInt() and 0xff
        }

        fun data(): Int = byte().also { if (it >= 0x80) fail("MIDI 音符数据无效") }
        fun u16(): Int = (byte() shl 8) or byte()
        fun tag(): String = CharArray(4) { byte().toChar() }.concatToString()

        fun vlq(): Int {
            var value = 0
            repeat(4) {
                val next = byte()
                value = (value shl 7) or (next and 0x7f)
                if (next < 0x80) return value
            }
            fail("MIDI 可变长整数超过 4 字节")
        }

        fun trackName(): String? =
            bytes.decodeToString(position, position + minOf(remaining, 240))
                .filterNot { it.isISOControl() }.trim().ifEmpty { null }

        fun chunk(): Cursor {
            val size = (u16().toLong() shl 16) or u16().toLong()
            if (size > remaining) fail("MIDI 数据块已截断")
            return slice(size.toInt())
        }

        fun slice(size: Int): Cursor {
            if (size > remaining) fail("MIDI 事件已截断")
            val start = position
            position += size
            return Cursor(bytes, start, position)
        }
    }

    private fun fail(message: String): Nothing = throw MidiConversionException(message)
}
