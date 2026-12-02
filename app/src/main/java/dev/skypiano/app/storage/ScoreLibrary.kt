package dev.skypiano.app.storage

import dev.skypiano.app.music.ParseOptions
import dev.skypiano.app.music.MusicScore
import dev.skypiano.app.music.SkyStudioWriter
import dev.skypiano.app.music.ScoreParseResult
import dev.skypiano.app.music.SkyStudioParser
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.Collator
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Metadata for screens. Opening the list does not decode every score. */
@Serializable
internal data class LibraryScore(
    val id: String,
    val title: String,
    val sourceName: String,
    val noteCount: Int,
    val durationMs: Long,
    val isFavorite: Boolean = false,
    val categoryId: String? = null,
    val lastPlayedAtMs: Long? = null
)

@Serializable
internal data class ScoreCategory(val id: String, val title: String)

internal sealed interface ScoreCategoryFilter {
    data object All : ScoreCategoryFilter
    data object Uncategorized : ScoreCategoryFilter
    data class Category(val id: String) : ScoreCategoryFilter
}

internal enum class ScoreLibrarySort {
    NEWEST_FIRST, OLDEST_FIRST,
    TITLE_ASCENDING, TITLE_DESCENDING,
    SHORTEST_FIRST, LONGEST_FIRST
}

internal data class ScoreLibraryQuery(
    val titleContains: String = "",
    val favoritesOnly: Boolean = false,
    val sort: ScoreLibrarySort = ScoreLibrarySort.NEWEST_FIRST,
    val category: ScoreCategoryFilter = ScoreCategoryFilter.All,
    val recentOnly: Boolean = false
)

internal data class ScoreLibrarySnapshot(
    val scores: List<LibraryScore>,
    val selectedId: String?,
    val categories: List<ScoreCategory> = emptyList()
)

internal data class SelectedLibraryScore(val id: String, val parsed: ScoreParseResult)

/** Deletion is committed in the index before removing the private copies. */
internal data class ScoreDeletion(
    val clearedSelection: Boolean,
    val privateCopiesRemoved: Boolean
)

@Serializable
private data class ScoreIndex(
    val version: Int = 1,
    val entries: List<LibraryScore> = emptyList(),
    val selectedId: String? = null,
    val categories: List<ScoreCategory> = emptyList()
)

/** Run disk operations off the UI thread and serialize access to each directory. */
internal class ScoreLibrary(private val filesDir: File) {
    private val directory = File(filesDir, "score-library")
    private val indexFile = File(directory, "index.json")
    private val legacyFile = File(filesDir, "selected-score.bin")
    private val options = ParseOptions()
    private val parser = SkyStudioParser(options)

    fun snapshot(query: ScoreLibraryQuery = ScoreLibraryQuery()): ScoreLibrarySnapshot {
        val index = index()
        val keyword = query.titleContains.trim()
        val matches = index.entries.filter { score ->
            val categoryMatches = when (val category = query.category) {
                ScoreCategoryFilter.All -> true
                ScoreCategoryFilter.Uncategorized -> score.categoryId == null
                is ScoreCategoryFilter.Category -> score.categoryId == category.id
            }
            categoryMatches && (!query.favoritesOnly || score.isFavorite) &&
                score.title.contains(keyword, ignoreCase = true)
        }
        val sorted = when (query.sort) {
            ScoreLibrarySort.NEWEST_FIRST -> matches
            ScoreLibrarySort.OLDEST_FIRST -> matches.asReversed()
            ScoreLibrarySort.TITLE_ASCENDING, ScoreLibrarySort.TITLE_DESCENDING -> {
                val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
                val byTitle = Comparator<LibraryScore> { first, second ->
                    collator.compare(first.title, second.title)
                }
                matches.sortedWith(if (query.sort == ScoreLibrarySort.TITLE_ASCENDING) byTitle else byTitle.reversed())
            }
            ScoreLibrarySort.SHORTEST_FIRST -> matches.sortedBy { it.durationMs }
            ScoreLibrarySort.LONGEST_FIRST -> matches.sortedByDescending { it.durationMs }
        }
        val scores = if (query.recentOnly) {
            sorted.filter { it.lastPlayedAtMs != null }.sortedByDescending { it.lastPlayedAtMs }
        } else sorted
        return ScoreLibrarySnapshot(scores, index.selectedId, index.categories)
    }

    fun import(name: String, bytes: ByteArray): Pair<LibraryScore, ScoreParseResult> {
        val previous = index()
        val result = parser.parse(bytes, name)
        val entry = entry(UUID.randomUUID().toString(), name, result)
        val scoreFile = scoreFile(entry.id)
        writeScore(scoreFile, name, bytes)
        try {
            writeIndex(previous.copy(entries = listOf(entry) + previous.entries, selectedId = entry.id))
        } catch (error: Exception) {
            scoreFile.delete()
            throw error
        }
        return entry to result
    }

    fun select(id: String?) {
        val index = index()
        if (id != null && index.entries.none { it.id == id }) {
            throw IOException("找不到所选琴谱")
        }
        if (index.selectedId != id) writeIndex(index.copy(selectedId = id))
    }

    fun rename(id: String, requestedTitle: String): Boolean {
        val title = requestedTitle.trim()
        require(title.length in 1..MAX_TITLE_LENGTH && title.none { it.isISOControl() }) {
            "曲名须为 1～120 字且不能包含控制字符"
        }
        return updateEntry(id) { it.copy(title = title) }
    }

    fun setFavorite(id: String, isFavorite: Boolean): Boolean =
        updateEntry(id) { it.copy(isFavorite = isFavorite) }

    fun createCategory(title: String): ScoreCategory {
        val index = index()
        val normalized = categoryTitle(index, title)
        val category = ScoreCategory(UUID.randomUUID().toString(), normalized)
        writeIndex(index.copy(categories = index.categories + category))
        return category
    }

    fun renameCategory(id: String, title: String): Boolean {
        val index = index()
        val previous = requireCategory(index, id)
        val normalized = categoryTitle(index, title, exceptId = id)
        if (previous.title == normalized) return false
        val renamed = previous.copy(title = normalized)
        writeIndex(index.copy(categories = index.categories.map { if (it.id == id) renamed else it }))
        return true
    }

    fun setCategory(scoreId: String, categoryId: String?): Boolean {
        val index = index()
        if (categoryId != null) requireCategory(index, categoryId)
        return updateEntry(scoreId, index) { it.copy(categoryId = categoryId) }
    }

    fun deleteCategory(id: String) {
        val index = index()
        requireCategory(index, id)
        writeIndex(index.copy(
            categories = index.categories.filterNot { it.id == id },
            entries = index.entries.map { if (it.categoryId == id) it.copy(categoryId = null) else it }
        ))
    }

    private fun categoryTitle(index: ScoreIndex, input: String, exceptId: String? = null): String {
        val title = input.trim()
        require(title.length in 1..MAX_TITLE_LENGTH && title.none { it.isISOControl() }) {
            "分类名须为 1～120 字且不能包含控制字符"
        }
        require(index.categories.none { it.id != exceptId && it.title.equals(title, ignoreCase = true) }) {
            "分类名已存在"
        }
        return title
    }

    private fun requireCategory(index: ScoreIndex, id: String): ScoreCategory =
        index.categories.firstOrNull { it.id == id } ?: throw IOException("找不到所选分类")

    fun delete(id: String): ScoreDeletion {
        val index = index()
        requireEntry(index, id)
        val clearedSelection = index.selectedId == id
        writeIndex(index.copy(
            entries = index.entries.filterNot { it.id == id },
            selectedId = index.selectedId.takeUnless { clearedSelection }
        ))
        var copiesRemoved = removePrivateCopy(scoreFile(id))
        if (id == LEGACY_ID) {
            val legacyRemoved = removePrivateCopy(legacyFile)
            copiesRemoved = copiesRemoved && legacyRemoved
        }
        return ScoreDeletion(clearedSelection, copiesRemoved)
    }

    fun readScore(id: String): ScoreParseResult = readParsedScore(requireEntry(index(), id))

    fun selected(): ScoreParseResult? = selectedWithId()?.parsed

    fun selectedWithId(): SelectedLibraryScore? {
        val index = index()
        val id = index.selectedId ?: return null
        return SelectedLibraryScore(id, readParsedScore(requireEntry(index, id)))
    }

    /** Can be called after a score was deleted by the user while its session was still finishing. */
    fun recordPlayed(id: String, atMs: Long): Boolean {
        require(atMs >= 0) { "播放时间无效" }
        val index = index()
        val current = index.entries.firstOrNull { it.id == id } ?: return false
        if (current.lastPlayedAtMs?.let { it >= atMs } == true) return false
        return updateEntry(id, index) { it.copy(lastPlayedAtMs = atMs) }
    }

    fun recent(limit: Int): List<LibraryScore> {
        require(limit >= 0) { "最近播放数量不能为负数" }
        return index().entries.filter { it.lastPlayedAtMs != null }
            .sortedByDescending { it.lastPlayedAtMs }
            .take(limit)
    }

    fun export(id: String): ByteArray {
        val parsed = readParsedScore(requireEntry(index(), id))
        return SkyStudioWriter.encode(parsed.score, parsed.sourceKeyPrefix)
    }

    fun importConverted(score: MusicScore): LibraryScore =
        import("${score.name}.json", SkyStudioWriter.encode(score)).first

    private fun readParsedScore(entry: LibraryScore): ScoreParseResult {
        val (name, bytes) = readScore(scoreFile(entry.id))
        val parsed = parser.parse(bytes, name)
        return parsed.copy(score = parsed.score.copy(name = entry.title))
    }

    private fun updateEntry(
        id: String,
        index: ScoreIndex = index(),
        update: (LibraryScore) -> LibraryScore
    ): Boolean {
        val old = requireEntry(index, id)
        val updated = update(old)
        if (updated == old) return false
        writeIndex(index.copy(entries = index.entries.map { if (it.id == id) updated else it }))
        return true
    }

    private fun requireEntry(index: ScoreIndex, id: String): LibraryScore =
        index.entries.firstOrNull { it.id == id } ?: throw IOException("找不到所选琴谱")

    private fun removePrivateCopy(file: File): Boolean =
        try {
            Files.deleteIfExists(file.toPath())
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }

    private fun entry(id: String, name: String, result: ScoreParseResult) =
        LibraryScore(id, result.score.name, name, result.score.noteCount, result.score.durationMs)

    private fun index(): ScoreIndex {
        if (indexFile.exists()) {
            val index = Json.decodeFromString<ScoreIndex>(indexFile.readText())
            val categoryIds = index.categories.map { it.id }.toSet()
            if (index.version != 1 || index.entries.map { it.id }.distinct().size != index.entries.size ||
                categoryIds.size != index.categories.size ||
                index.entries.any { !SCORE_ID.matches(it.id) || (it.categoryId != null && it.categoryId !in categoryIds) } ||
                (index.selectedId != null && index.entries.none { it.id == index.selectedId })) {
                throw IOException("曲库索引无效")
            }
            return index
        }
        // The legacy file stays intact. The atomic index is the migration commit marker.
        if (!legacyFile.exists()) return ScoreIndex()
        val (name, bytes) = readScore(legacyFile)
        val migrated = entry(LEGACY_ID, name, parser.parse(bytes, name))
        writeScore(scoreFile(migrated.id), name, bytes)
        return ScoreIndex(entries = listOf(migrated), selectedId = migrated.id).also(::writeIndex)
    }

    private fun scoreFile(id: String): File = File(directory, "$id.bin")

    private fun readScore(file: File): Pair<String, ByteArray> =
        DataInputStream(file.inputStream().buffered()).use { data ->
            val name = data.readUTF()
            val count = data.readInt()
            if (count !in 1..options.maxFileBytes) throw IOException("本地琴谱文件损坏，请重新导入")
            val bytes = ByteArray(count)
            data.readFully(bytes)
            name to bytes
        }

    private fun writeScore(file: File, name: String, bytes: ByteArray) = atomicWrite(file) { stream ->
        val data = DataOutputStream(stream)
        data.writeUTF(name)
        data.writeInt(bytes.size)
        data.write(bytes)
        data.flush()
    }

    private fun writeIndex(index: ScoreIndex) = atomicWrite(indexFile) {
        it.write(Json.encodeToString(index).toByteArray(Charsets.UTF_8))
    }

    private fun atomicWrite(file: File, write: (FileOutputStream) -> Unit) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("无法创建曲库目录")
        val temporary = File.createTempFile("score-", ".tmp", directory)
        try {
            FileOutputStream(temporary).use {
                write(it)
                it.fd.sync()
            }
            Files.move(temporary.toPath(), file.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }

    private companion object {
        const val MAX_TITLE_LENGTH = 120
        const val LEGACY_ID = "00000000-0000-0000-0000-000000000000"
        val SCORE_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
