package dev.skypiano.app.music

import org.junit.Assert.*
import org.junit.Test

class SkyStudioParserTest {
    private val parser = SkyStudioParser()
    private fun note(key: String = "0Key0", time: Long = 0, extra: String = "") =
        """{"key":"$key","time":$time$extra}"""
    private fun parseNotes(vararg notes: String) = parser.parse(notes.joinToString(",", "[", "]"), "sample.txt")
    private fun expect(error: ScoreParseError, operation: () -> Unit): ScoreParseException {
        val actual = assertThrows(ScoreParseException::class.java, operation)
        assertEquals(error, actual.error)
        assertFalse(actual.message.isNullOrBlank())
        return actual
    }

    @Test fun plainArrayUsesDefaults() {
        val result = parseNotes(note())
        assertEquals("sample", result.score.name)
        assertEquals(MusicNote(0, 0, 60, 100), result.score.events.single().notes.single())
        assertEquals(60, result.score.durationMs)
        assertEquals(1, result.sourceNoteCount)
    }

    @Test fun bothWrapperFormsPreserveMetadata() {
        val song = """{"name":" 测试曲 ","author":" 作者 ","songNotes":[${note()}],"unused":{"data":5}}"""
        for (input in listOf(song, "[$song]")) {
            val score = parser.parse(input).score
            assertEquals("测试曲", score.name)
            assertEquals("作者", score.author)
        }
    }

    @Test fun sortsGroupsAndMergesDeterministically() {
        val result = parseNotes(
            note("0Key7", 200), note("Key4", 0, ""","duration":100,"velocity":40"""),
            note("0Key0", 0), note("Key4", 0, ""","durationMs":180,"velocity":110""")
        )
        assertEquals(listOf(0L, 200L), result.score.events.map { it.timeMs })
        assertEquals(listOf(0, 4), result.score.events[0].notes.map { it.key })
        assertEquals(180, result.score.events[0].notes[1].durationMs)
        assertEquals(110, result.score.events[0].notes[1].velocity)
        assertEquals(1, result.mergedDuplicateCount)
        assertEquals(3, result.score.noteCount)
        assertEquals(260, result.score.durationMs)
    }

    @Test fun distinctRepeatedKeysRemainSeparateEvents() {
        val result = parseNotes(note(time = 0), note(time = 50))
        assertEquals(2, result.score.events.size)
        assertEquals(0, result.mergedDuplicateCount)
    }

    @Test fun allFifteenKeysCanFormChord() {
        val result = parseNotes(*(0..14).map { note("0Key$it") }.toTypedArray())
        assertEquals(15, result.score.events.single().notes.size)
    }

    @Test fun supportsBomAndBomlessEncodings() {
        val text = """{"name":"中文🎹","songNotes":[${note()}]}"""
        val utf8 = text.toByteArray(Charsets.UTF_8)
        val le = text.toByteArray(Charsets.UTF_16LE)
        val be = text.toByteArray(Charsets.UTF_16BE)
        val inputs = listOf(utf8, byteArrayOf(-17,-69,-65) + utf8, le, be,
            byteArrayOf(-1,-2) + le, byteArrayOf(-2,-1) + be)
        inputs.forEach { assertEquals("中文🎹", parser.parse(it).score.name) }
        for (charset in listOf(Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            assertEquals("中文🎹", parser.parse((" \n" + text).toByteArray(charset)).score.name)
        }
    }

    @Test fun rejectsMalformedEncodingWithoutReplacement() {
        expect(ScoreParseError.ENCODING) { parser.parse(byteArrayOf(-61,40)) }
        expect(ScoreParseError.ENCODING) { parser.parse(byteArrayOf(-1,-2,91)) }
        expect(ScoreParseError.ENCODING) { parser.parse(byteArrayOf(-2,-1,0,-40,0)) }
    }

    @Test fun customDurationAndTimelineLimit() {
        val custom = SkyStudioParser(ParseOptions(defaultDurationMs = 25, maxTimelineMs = 100))
        assertEquals(100, custom.parse("[${note(time=75)}]").score.durationMs)
        expect(ScoreParseError.INVALID_DURATION) { custom.parse("[${note(time=76)}]") }
    }

    @Test fun durationAliasesMustAgree() {
        assertEquals(90, parseNotes(note(extra = ""","duration":90,"durationMs":90""")).score.durationMs)
        expect(ScoreParseError.INVALID_DURATION) {
            parseNotes(note(extra = ""","duration":90,"durationMs":91"""))
        }
    }

    @Test fun validatesMetadata() {
        assertEquals("未命名曲谱", parser.parse("[${note()}]", "").score.name)
        assertEquals("曲谱", parser.parse("[${note()}]", "C:\\scores\\曲谱.JSON").score.name)
        assertEquals("sample", parser.parse("""{"name":" ","author":null,"songNotes":[${note()}]}""", "sample.txt").score.name)
        expect(ScoreParseError.INVALID_METADATA) { parser.parse("""{"name":1,"songNotes":[${note()}]}""") }
        expect(ScoreParseError.INVALID_METADATA) { parser.parse("""{"author":false,"songNotes":[${note()}]}""") }
    }

    @Test fun rejectsEncryptedAndMalformedFlag() {
        expect(ScoreParseError.ENCRYPTED) { parser.parse("""{"isEncrypted":true,"songNotes":[]}""") }
        expect(ScoreParseError.INVALID_METADATA) { parser.parse("""{"isEncrypted":"false","songNotes":[]}""") }
        assertEquals(1, parser.parse("""{"isEncrypted":false,"songNotes":[${note()}]}""").score.noteCount)
    }

    @Test fun enforcesSizeAndCountLimits() {
        val tiny = SkyStudioParser(ParseOptions(maxFileBytes = 3))
        expect(ScoreParseError.TOO_LARGE) { tiny.parse("    ") }
        expect(ScoreParseError.TOO_LARGE) { tiny.parse(byteArrayOf(1,2,3,4)) }
        expect(ScoreParseError.TOO_LARGE) { tiny.parse("中中") }
        val one = SkyStudioParser(ParseOptions(maxNotes = 1))
        expect(ScoreParseError.TOO_MANY_NOTES) { one.parse("[${note()},${note()}]") }
    }

    @Test fun rejectsDeepJsonButIgnoresBracketsInsideStrings() {
        val shallow = SkyStudioParser(ParseOptions(maxJsonDepth = 2))
        expect(ScoreParseError.INVALID_JSON) { shallow.parse("[[[[]]]]") }
        assertEquals(1, shallow.parse("[${note()}]").score.noteCount)
        val score = parser.parse("""{"name":"[[[ \"quoted\"","songNotes":[${note()}]}""")
        assertEquals(1, score.score.noteCount)
    }

    @Test fun largeSyntheticScoreIsOrderedAndComplete() {
        val input = (19_999 downTo 0).joinToString(",", "[", "]") { note("0Key${it % 15}", it * 10L) }
        val result = parser.parse(input)
        assertEquals(20_000, result.score.events.size)
        assertEquals(0, result.mergedDuplicateCount)
        assertEquals(200_050, result.score.durationMs)
    }

    @Test fun acceptsSingleNonzeroPrefixAndPreservesIt() {
        val result = parseNotes(note("1Key0"), note("1Key4"))
        assertEquals("1", result.sourceKeyPrefix)
        assertEquals(listOf(0, 4), result.score.events.single().notes.map { it.key })
    }

    @Test fun reportsZeroBasedNoteIndex() {
        val exception = expect(ScoreParseError.INVALID_KEY) { parseNotes(note(), note("Key15")) }
        assertEquals(1, exception.noteIndex)
    }

    @Test fun modelRejectsInconsistentStatesAndOverflow() {
        assertThrows(IllegalArgumentException::class.java) { MusicNote(15, 0, 60) }
        assertThrows(IllegalArgumentException::class.java) { MusicNote(0, -1, 60) }
        assertThrows(IllegalArgumentException::class.java) { MusicNote(0, Long.MAX_VALUE, 1) }
        assertThrows(IllegalArgumentException::class.java) { MusicNote(0, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { MusicNote(0, 0, 1, 128) }
        assertThrows(IllegalArgumentException::class.java) { MusicEvent(0, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { MusicEvent(1, listOf(MusicNote(0, 0, 60))) }
        val event = MusicEvent(0, listOf(MusicNote(0,0,60)))
        assertThrows(IllegalArgumentException::class.java) { MusicEvent(0, event.notes + event.notes) }
        assertThrows(IllegalArgumentException::class.java) { MusicScore("x", listOf(event, event)) }
        assertThrows(IllegalArgumentException::class.java) { MusicScore("", listOf(event)) }
        assertThrows(IllegalArgumentException::class.java) { MusicScore("x", emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { ParseOptions(defaultDurationMs=0) }
    }
}


