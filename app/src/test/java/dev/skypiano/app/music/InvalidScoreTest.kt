package dev.skypiano.app.music

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class InvalidScoreTest(private val label: String, private val text: String, private val error: ScoreParseError) {
    @Test fun rejectsInvalidInput() {
        val actual = assertThrows(label, ScoreParseException::class.java) { SkyStudioParser().parse(text) }
        assertEquals(label, error, actual.error)
        assertFalse(actual.message.isNullOrBlank())
    }
    companion object {
        @JvmStatic @Parameterized.Parameters(name="{0}")
        fun cases(): List<Array<Any>> = listOf(
            arrayOf("blank", " \n", ScoreParseError.EMPTY),
            arrayOf("empty array", "[]", ScoreParseError.EMPTY),
            arrayOf("empty wrapped", """{"songNotes":[]}""", ScoreParseError.EMPTY),
            arrayOf("broken", "[{", ScoreParseError.INVALID_JSON),
            arrayOf("trailing comma", """[{"key":"Key0","time":0},]""", ScoreParseError.INVALID_JSON),
            arrayOf("trailing text", "[] junk", ScoreParseError.INVALID_JSON),
            arrayOf("comments", "/*a*/[]", ScoreParseError.INVALID_JSON),
            arrayOf("unquoted key", """[{key:"Key0","time":0}]""", ScoreParseError.INVALID_JSON),
            arrayOf("null root", "null", ScoreParseError.UNSUPPORTED_STRUCTURE),
            arrayOf("primitive root", "1", ScoreParseError.UNSUPPORTED_STRUCTURE),
            arrayOf("missing notes", "{}", ScoreParseError.UNSUPPORTED_STRUCTURE),
            arrayOf("notes not array", """{"songNotes":{}}""", ScoreParseError.UNSUPPORTED_STRUCTURE),
            arrayOf("multiple songs", """[{"songNotes":[]},{"songNotes":[]}]""", ScoreParseError.UNSUPPORTED_STRUCTURE),
            arrayOf("mixed wrapper", """[{"songNotes":[]},{"key":"Key0","time":0}]""", ScoreParseError.UNSUPPORTED_STRUCTURE),
            arrayOf("null note", "[null]", ScoreParseError.UNSUPPORTED_STRUCTURE),
            arrayOf("missing key", """[{"time":0}]""", ScoreParseError.INVALID_KEY),
            arrayOf("number key", """[{"key":0,"time":0}]""", ScoreParseError.INVALID_KEY),
            arrayOf("negative key", """[{"key":"Key-1","time":0}]""", ScoreParseError.INVALID_KEY),
            arrayOf("too high key", """[{"key":"Key15","time":0}]""", ScoreParseError.INVALID_KEY),
            arrayOf("overflow key", """[{"key":"Key9999999999999999","time":0}]""", ScoreParseError.INVALID_KEY),
            arrayOf("mixed prefixes", """[{"key":"0Key0","time":0},{"key":"1Key0","time":0}]""", ScoreParseError.MIXED_KEY_PREFIXES),
            arrayOf("missing time", """[{"key":"Key0"}]""", ScoreParseError.INVALID_TIME),
            arrayOf("negative time", """[{"key":"Key0","time":-1}]""", ScoreParseError.INVALID_TIME),
            arrayOf("decimal time", """[{"key":"Key0","time":0.5}]""", ScoreParseError.INVALID_TIME),
            arrayOf("string time", """[{"key":"Key0","time":"0"}]""", ScoreParseError.INVALID_TIME),
            arrayOf("null time", """[{"key":"Key0","time":null}]""", ScoreParseError.INVALID_TIME),
            arrayOf("boolean time", """[{"key":"Key0","time":true}]""", ScoreParseError.INVALID_TIME),
            arrayOf("exponent time", """[{"key":"Key0","time":1e2}]""", ScoreParseError.INVALID_TIME),
            arrayOf("overflow time", """[{"key":"Key0","time":9223372036854775808}]""", ScoreParseError.INVALID_TIME),
            arrayOf("long timeline", """[{"key":"Key0","time":86400001}]""", ScoreParseError.INVALID_TIME),
            arrayOf("negative duration", """[{"key":"Key0","time":0,"duration":-1}]""", ScoreParseError.INVALID_DURATION),
            arrayOf("zero duration", """[{"key":"Key0","time":0,"duration":0}]""", ScoreParseError.INVALID_DURATION),
            arrayOf("null duration", """[{"key":"Key0","time":0,"duration":null}]""", ScoreParseError.INVALID_DURATION),
            arrayOf("duration type", """[{"key":"Key0","time":0,"duration":"60"}]""", ScoreParseError.INVALID_DURATION),
            arrayOf("end limit", """[{"key":"Key0","time":86400000}]""", ScoreParseError.INVALID_DURATION),
            arrayOf("velocity low", """[{"key":"Key0","time":0,"velocity":-1}]""", ScoreParseError.INVALID_VELOCITY),
            arrayOf("velocity high", """[{"key":"Key0","time":0,"velocity":128}]""", ScoreParseError.INVALID_VELOCITY),
            arrayOf("velocity type", """[{"key":"Key0","time":0,"velocity":false}]""", ScoreParseError.INVALID_VELOCITY)
        )
    }
}


