package dev.skypiano.app.music

import android.content.Context
import android.util.Log
import dev.skypiano.app.music.midi.MidiDocument
import dev.skypiano.app.music.midi.MidiToSkyConverter
import dev.skypiano.app.music.midi.StandardMidiReader
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The existing built-in selection. A local debug build may supply a replacement MIDI. */
internal object BuiltInScore {
    private const val PERSONAL_DIRECTORY = "personal-demo"

    private val trial = MusicScore("单音、和弦与试奏短曲",
        listOf(listOf(7), listOf(5, 9), listOf(5), listOf(6), listOf(7), listOf(9),
            listOf(8), listOf(7), listOf(5, 7, 9)).mapIndexed { index, keys ->
            val time = if (index < 2) 500L + index * 700 else 2000L + (index - 2) * 330
            MusicEvent(time, keys.map { MusicNote(it, time, 80) })
        })

    private val mutex = Mutex()
    private var cached: MusicScore? = null

    suspend fun load(context: Context): MusicScore = withContext(Dispatchers.IO) {
        mutex.withLock {
            cached ?: (loadPersonal(context) ?: trial).also { cached = it }
        }
    }

    private fun loadPersonal(context: Context): MusicScore? = try {
        if ("score.mid" !in context.assets.list(PERSONAL_DIRECTORY).orEmpty()) {
            null
        } else {
            val title = context.assets.open("$PERSONAL_DIRECTORY/title.txt").bufferedReader().use { it.readText().trim() }
            val bytes = context.assets.open("$PERSONAL_DIRECTORY/score.mid").use { it.readBytes() }
            MidiToSkyConverter.convert(MidiDocument("$title.mid", StandardMidiReader.read(bytes))).score
        }
    } catch (error: IOException) {
        Log.w("BuiltInScore", "Unable to read local demo asset", error)
        null
    } catch (error: IllegalArgumentException) {
        Log.w("BuiltInScore", "Unable to convert local demo asset", error)
        null
    }
}
