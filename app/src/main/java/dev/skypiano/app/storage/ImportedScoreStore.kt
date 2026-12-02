package dev.skypiano.app.storage

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.skypiano.app.music.ParseOptions
import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.music.midi.MidiDocument
import dev.skypiano.app.music.midi.StandardMidiReader
import dev.skypiano.app.music.ScoreParseError
import dev.skypiano.app.music.ScoreParseException
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Single local repository for library screens and the playback host. */
internal object ImportedScoreStore {
    private val maxBytes = ParseOptions().maxFileBytes
    private val mutex = Mutex()
    private val mutableRevision = MutableStateFlow(0L)
    val revision = mutableRevision.asStateFlow()

    private suspend fun <T> access(context: Context, action: (ScoreLibrary) -> T): T =
        withContext(Dispatchers.IO) {
            mutex.withLock { action(ScoreLibrary(context.filesDir)) }
        }

    /** Bounded copy from a user-selected document. Import adds and selects the new entry. */
    suspend fun import(context: Context, uri: Uri) = importOne(context, uri).second

    suspend fun importBatch(context: Context, uris: List<Uri>): List<ScoreBatchItem> =
        runScoreBatch(uris.size) { index -> importOne(context, uris[index]).first }

    private suspend fun importOne(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val (name, bytes) = readDocument(context, uri, "未命名曲谱")
        access(context) { library ->
            library.import(name, bytes).also { mutableRevision.value++ }
        }
    }

    suspend fun openMidi(context: Context, uri: Uri): MidiDocument = withContext(Dispatchers.IO) {
        val (name, bytes) = readDocument(context, uri, "MIDI 琴谱.mid")
        MidiDocument(name, StandardMidiReader.read(bytes))
    }

    suspend fun saveScore(context: Context, score: MusicScore): LibraryScore =
        access(context) { library ->
            library.importConverted(score).also { mutableRevision.value++ }
        }

    private fun readDocument(context: Context, uri: Uri, fallbackName: String): Pair<String, ByteArray> {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            ?.take(255) ?: fallbackName
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (output.size() <= maxBytes) {
                val requested = minOf(buffer.size, maxBytes + 1 - output.size())
                val count = input.read(buffer, 0, requested)
                if (count < 0) break
                if (count == 0) {
                    val single = input.read()
                    if (single < 0) break
                    output.write(single)
                } else {
                    output.write(buffer, 0, count)
                }
            }
            output.toByteArray()
        } ?: throw IOException("无法打开所选文件")
        if (bytes.size > maxBytes) throw ScoreParseException(ScoreParseError.TOO_LARGE, "琴谱文件超过 8 MB")
        return name to bytes
    }

    /** The destination URI comes from the system CreateDocument picker. */
    suspend fun export(context: Context, id: String, destination: Uri) = withContext(Dispatchers.IO) {
        val bytes = access(context) { it.export(id) }
        val output = context.contentResolver.openOutputStream(destination, "wt")
            ?: throw IOException("无法写入导出文件")
        output.use { it.write(bytes) }
    }

    /** Selected ID is the library's selection even when the query hides its row. */
    suspend fun snapshot(
        context: Context,
        query: ScoreLibraryQuery = ScoreLibraryQuery()
    ): ScoreLibrarySnapshot = access(context) { it.snapshot(query) }

    /** Null selects the built-in demo and retains every saved score. */
    suspend fun select(context: Context, id: String?) = access(context) { library ->
        library.select(id)
        mutableRevision.value++
    }

    suspend fun rename(context: Context, id: String, title: String) {
        access(context) { if (it.rename(id, title)) mutableRevision.value++ }
    }

    suspend fun setFavorite(context: Context, id: String, isFavorite: Boolean) {
        access(context) { if (it.setFavorite(id, isFavorite)) mutableRevision.value++ }
    }

    suspend fun createCategory(context: Context, title: String): ScoreCategory = access(context) {
        it.createCategory(title).also { mutableRevision.value++ }
    }

    suspend fun renameCategory(context: Context, id: String, title: String) {
        access(context) { if (it.renameCategory(id, title)) mutableRevision.value++ }
    }

    suspend fun setCategory(context: Context, scoreId: String, categoryId: String?) {
        access(context) { if (it.setCategory(scoreId, categoryId)) mutableRevision.value++ }
    }

    suspend fun deleteCategory(context: Context, id: String) {
        access(context) { it.deleteCategory(id); mutableRevision.value++ }
    }

    /** Clears the active selection if needed. An already started run owns its score snapshot. */
    suspend fun delete(context: Context, id: String): ScoreDeletion = access(context) {
        val result = it.delete(id)
        mutableRevision.value++
        result
    }

    /** Resolve the current score for playback. Null means the built-in demo. */
    suspend fun readScore(context: Context, id: String): MusicScore =
        access(context) { it.readScore(id).score }

    suspend fun selected(context: Context) = access(context, ScoreLibrary::selected)

    suspend fun selectedWithId(context: Context): SelectedLibraryScore? =
        access(context, ScoreLibrary::selectedWithId)

    suspend fun recent(context: Context, limit: Int = 20): List<LibraryScore> =
        access(context) { it.recent(limit) }

    suspend fun recordPlayed(context: Context, id: String, atMs: Long) {
        access(context) { if (it.recordPlayed(id, atMs)) mutableRevision.value++ }
    }
}
