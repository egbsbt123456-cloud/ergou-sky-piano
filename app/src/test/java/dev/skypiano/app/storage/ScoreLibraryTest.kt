package dev.skypiano.app.storage

import dev.skypiano.app.music.ScoreParseException
import dev.skypiano.app.music.SkyStudioParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScoreLibraryTest {
    @get:Rule val folder = TemporaryFolder()

    private fun score(title: String, key: Int) =
        """{"name":"$title","songNotes":[{"key":"Key$key","time":300}]}""".toByteArray()

    @Test fun savesMultipleScoresAndRestoresSelectionAfterReopen() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        val first = library.import("a.json", score("第一首", 5)).first
        val second = library.import("b.json", score("第二首", 9)).first
        assertNotEquals(first.id, second.id)
        assertEquals(listOf(second, first), ScoreLibrary(dir).snapshot().scores)
        assertEquals(second.id, ScoreLibrary(dir).snapshot().selectedId)
        library.select(first.id)
        val reopened = ScoreLibrary(dir)
        assertEquals(first.id, reopened.snapshot().selectedId)
        assertEquals("第一首", reopened.selected()?.score?.name)
        assertEquals(5, reopened.selected()?.score?.events?.single()?.notes?.single()?.key)
        reopened.select(second.id)
        assertEquals(9, ScoreLibrary(dir).selected()?.score?.events?.single()?.notes?.single()?.key)
    }

    @Test fun failedImportAndUnknownIdPreserveLibraryAndSelection() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        library.import("good.json", score("有效谱", 7))
        val before = library.snapshot()
        assertThrows(ScoreParseException::class.java) { library.import("bad.json", score("坏谱", 99)) }
        assertThrows(IOException::class.java) { library.select("unknown") }
        assertEquals(before, ScoreLibrary(dir).snapshot())
        assertEquals("有效谱", ScoreLibrary(dir).selected()?.score?.name)
    }

    @Test fun migratesLegacyScoreOnceAndNeverReselectsItAfterChoosingDemo() {
        val dir = folder.newFolder()
        val legacy = File(dir, "selected-score.bin")
        val payload = score("旧版琴谱", 7)
        DataOutputStream(legacy.outputStream()).use {
            it.writeUTF("old.json")
            it.writeInt(payload.size)
            it.write(payload)
        }
        val original = legacy.readBytes()
        val first = ScoreLibrary(dir).snapshot()
        assertEquals("旧版琴谱", first.scores.single().title)
        assertEquals(first.scores.single().id, first.selectedId)
        assertEquals("旧版琴谱", ScoreLibrary(dir).selected()?.score?.name)
        ScoreLibrary(dir).select(null)
        val reopened = ScoreLibrary(dir)
        assertNull(reopened.selected())
        assertEquals(first.scores, reopened.snapshot().scores)
        assertArrayEquals(original, legacy.readBytes())
        reopened.select(first.scores.single().id)
        assertEquals("旧版琴谱", ScoreLibrary(dir).selected()?.score?.name)
    }

    @Test fun corruptIndexDoesNotReplaceLibraryWithAnEmptyOne() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        library.import("music.json", score("已保存", 7))
        val index = File(dir, "score-library/index.json")
        index.writeText("""{"version":2}""")
        assertThrows(IOException::class.java) { library.import("other.json", score("其他", 8)) }
        assertEquals("""{"version":2}""", index.readText())
    }

    @Test fun renameAndFavoriteSurviveReopenAndRenameFeedsPlayback() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        val saved = library.import("original.json", score("原名", 5)).first
        val copy = File(dir, "score-library/${saved.id}.bin")
        val bytes = copy.readBytes()
        assertTrue(library.rename(saved.id, "  新曲名  "))
        assertTrue(library.setFavorite(saved.id, true))
        val reopened = ScoreLibrary(dir)
        val row = reopened.snapshot().scores.single()
        assertEquals(saved.copy(title = "新曲名", isFavorite = true), row)
        assertEquals("新曲名", reopened.selected()?.score?.name)
        assertArrayEquals(bytes, copy.readBytes())
        assertFalse(reopened.rename(saved.id, "新曲名"))
        assertTrue(reopened.setFavorite(saved.id, false))
        assertFalse(ScoreLibrary(dir).snapshot().scores.single().isFavorite)
    }

    @Test fun deletingUnselectedPreservesSelectionAndDeletingSelectedFallsBackToDemo() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        val first = library.import("a.json", score("第一首", 5)).first
        val second = library.import("b.json", score("第二首", 9)).first
        val third = library.import("c.json", score("第三首", 3)).first
        assertEquals(ScoreDeletion(false, true), library.delete(first.id))
        assertEquals(third.id, library.snapshot().selectedId)
        assertEquals(ScoreDeletion(true, true), library.delete(third.id))
        val reopened = ScoreLibrary(dir)
        assertEquals(listOf(second), reopened.snapshot().scores)
        assertNull(reopened.snapshot().selectedId)
        assertNull(reopened.selected())
        assertFalse(File(dir, "score-library/${first.id}.bin").exists())
        assertFalse(File(dir, "score-library/${third.id}.bin").exists())
        reopened.select(second.id)
        assertEquals("第二首", reopened.selected()?.score?.name)
    }

    @Test fun deletingMigratedScoreDoesNotReviveItAfterReopen() {
        val dir = folder.newFolder()
        val legacy = File(dir, "selected-score.bin")
        val payload = score("旧谱", 7)
        DataOutputStream(legacy.outputStream()).use {
            it.writeUTF("old.json")
            it.writeInt(payload.size)
            it.write(payload)
        }
        val library = ScoreLibrary(dir)
        val old = library.snapshot().scores.single()
        assertFalse(old.isFavorite)
        assertEquals(ScoreDeletion(true, true), library.delete(old.id))
        assertFalse(legacy.exists())
        assertTrue(ScoreLibrary(dir).snapshot().scores.isEmpty())
        assertNull(ScoreLibrary(dir).selected())
    }

    @Test fun invalidTitleOrMissingIdsLeaveIndexUnchanged() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        val first = library.import("a.json", score("第一首", 5)).first
        val before = library.snapshot()
        assertThrows(IllegalArgumentException::class.java) { library.rename(first.id, "  ") }
        assertThrows(IllegalArgumentException::class.java) { library.rename(first.id, "a\nb") }
        assertThrows(IOException::class.java) { library.rename("unknown", "新曲名") }
        assertThrows(IOException::class.java) { library.setFavorite("unknown", true) }
        assertThrows(IOException::class.java) { library.delete("unknown") }
        assertEquals(before, ScoreLibrary(dir).snapshot())
    }

    @Test fun copyCleanupFailureDoesNotLeaveDeletedScoreSelected() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        val saved = library.import("music.json", score("待删除", 7)).first
        val copy = File(dir, "score-library/${saved.id}.bin")
        assertTrue(copy.delete())
        assertTrue(copy.mkdir())
        File(copy, "cannot-remove-nonempty-directory").writeText("fixture")
        assertEquals(ScoreDeletion(true, false), library.delete(saved.id))
        assertTrue(ScoreLibrary(dir).snapshot().scores.isEmpty())
        assertNull(ScoreLibrary(dir).selected())
    }

    @Test fun mixedQueryUsesCurrentTitleAndFavoritesWithoutChangingSelection() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        val renamed = library.import("old.json", score("旧名", 5)).first
        library.rename(renamed.id, "雨中 Song")
        library.setFavorite(renamed.id, true)
        val other = library.import("other.json", score("晚风 SONG", 7)).first
        val query = ScoreLibraryQuery(titleContains = "  sOnG  ", favoritesOnly = true)
        val filtered = library.snapshot(query)
        assertEquals(listOf(renamed.id), filtered.scores.map { it.id })
        assertEquals(other.id, filtered.selectedId)
        assertEquals(other.id, ScoreLibrary(dir).snapshot().selectedId)
        assertEquals("晚风 SONG", library.selected()?.score?.name)
        assertTrue(library.snapshot(ScoreLibraryQuery(titleContains = "旧名")).scores.isEmpty())
        assertEquals(2, library.snapshot(ScoreLibraryQuery(titleContains = "  ")).scores.size)
    }

    @Test fun sortsInBothDirectionsAndKeepsNewestFirstForTiesAfterReopen() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        fun add(title: String, time: Int): LibraryScore {
            val bytes = """{"name":"$title","songNotes":[{"key":"Key5","time":$time}]}""".toByteArray()
            return library.import("$title.json", bytes).first
        }
        val olderTie = add("Zulu", 500)
        val brief = add("Alpha", 100)
        val newerTie = add("Zulu", 500)
        val reopened = ScoreLibrary(dir)
        fun ids(sort: ScoreLibrarySort) = reopened.snapshot(ScoreLibraryQuery(sort = sort)).scores.map { it.id }
        val recent = listOf(newerTie.id, brief.id, olderTie.id)
        assertEquals(recent, reopened.snapshot().scores.map { it.id })
        assertEquals(recent, ids(ScoreLibrarySort.NEWEST_FIRST))
        assertEquals(recent.reversed(), ids(ScoreLibrarySort.OLDEST_FIRST))
        assertEquals(listOf(brief.id, newerTie.id, olderTie.id), ids(ScoreLibrarySort.TITLE_ASCENDING))
        assertEquals(listOf(newerTie.id, olderTie.id, brief.id), ids(ScoreLibrarySort.TITLE_DESCENDING))
        assertEquals(listOf(brief.id, newerTie.id, olderTie.id), ids(ScoreLibrarySort.SHORTEST_FIRST))
        assertEquals(listOf(newerTie.id, olderTie.id, brief.id), ids(ScoreLibrarySort.LONGEST_FIRST))
    }

    @Test fun batchContinuesAfterBadFileAndPreservesCommittedFiles() = runBlocking {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        val items = runScoreBatch(3) { index ->
            library.import("$index.json", score("曲谱$index", listOf(5, 99, 8)[index])).first
        }
        assertEquals(listOf(0, 1, 2), items.map { it.index })
        assertTrue(items[0] is ScoreBatchItem.Imported)
        assertTrue(items[1] is ScoreBatchItem.Failed)
        assertTrue(items[2] is ScoreBatchItem.Imported)
        assertEquals(listOf("曲谱2", "曲谱0"), ScoreLibrary(dir).snapshot().scores.map { it.title })
        assertEquals("曲谱2", ScoreLibrary(dir).selected()?.score?.name)
        Unit
    }

    @Test fun batchCancellationStopsBeforeLaterItems() {
        val calls = mutableListOf<Int>()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                runScoreBatch(3) { index ->
                    calls += index
                    throw CancellationException("cancelled")
                }
            }
        }
        assertEquals(listOf(0), calls)
    }

    @Test fun exportedScoreRoundTripsRenamedMetadataAndPerformanceData() {
        val library = ScoreLibrary(folder.newFolder())
        val original = """{"name":"原名","author":"作曲者","songNotes":[
            {"key":"2Key5","time":100,"duration":90,"velocity":71},
            {"key":"2Key7","time":100,"duration":70,"velocity":80},
            {"key":"2Key9","time":600}
        ]}""".toByteArray()
        val (entry, parsed) = library.import("source.txt", original)
        library.rename(entry.id, "新曲名")
        val restored = SkyStudioParser().parse(library.export(entry.id))
        assertEquals(parsed.score.copy(name = "新曲名"), restored.score)
        assertEquals(parsed.sourceKeyPrefix, restored.sourceKeyPrefix)
        assertEquals(entry.id, library.snapshot().selectedId)
    }

    @Test fun categorySurvivesReopenAndDeletingItKeepsSongsAndSelection() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        val first = library.import("a.json", score("雨声", 5)).first
        library.setFavorite(first.id, true)
        val second = library.import("b.json", score("晚风", 7)).first
        val category = library.createCategory("  Chill  ")
        library.setCategory(first.id, category.id)
        assertThrows(IllegalArgumentException::class.java) { library.createCategory("chill") }
        val reopened = ScoreLibrary(dir)
        assertTrue(reopened.renameCategory(category.id, "夜间"))
        val filter = ScoreLibraryQuery("雨", true, category = ScoreCategoryFilter.Category(category.id))
        assertEquals(listOf(first.id), reopened.snapshot(filter).scores.map { it.id })
        assertEquals(listOf(category.copy(title = "夜间")), reopened.snapshot(filter).categories)
        assertEquals(listOf(second.id), reopened.snapshot(ScoreLibraryQuery(
            category = ScoreCategoryFilter.Uncategorized)).scores.map { it.id })
        reopened.deleteCategory(category.id)
        val afterDelete = ScoreLibrary(dir).snapshot()
        assertEquals(listOf(second.id, first.id), afterDelete.scores.map { it.id })
        assertEquals(second.id, afterDelete.selectedId)
        assertTrue(afterDelete.categories.isEmpty())
        assertTrue(afterDelete.scores.all { it.categoryId == null })
    }

    @Test fun recentlyPlayedQueryCombinesFiltersWithoutChangingHiddenSelection() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        val older = library.import("older.json", score("雨 A", 0)).first
        val newer = library.import("newer.json", score("雨 B", 1)).first
        val sameTime = library.import("same.json", score("雨 C", 2)).first
        val neverPlayed = library.import("never.json", score("雨 D", 3)).first
        val notFavorite = library.import("other.json", score("雨 E", 4)).first
        val category = library.createCategory("练习")
        for (item in listOf(older, newer, sameTime, neverPlayed, notFavorite)) {
            library.setCategory(item.id, category.id)
        }
        for (item in listOf(older, newer, sameTime, neverPlayed)) library.setFavorite(item.id, true)
        library.recordPlayed(older.id, 100)
        library.recordPlayed(newer.id, 200)
        library.recordPlayed(sameTime.id, 200)
        library.recordPlayed(notFavorite.id, 300)
        library.select(neverPlayed.id)

        val query = ScoreLibraryQuery(
            titleContains = "雨",
            favoritesOnly = true,
            sort = ScoreLibrarySort.TITLE_DESCENDING,
            category = ScoreCategoryFilter.Category(category.id),
            recentOnly = true
        )
        val result = ScoreLibrary(dir).snapshot(query)
        assertEquals(listOf(sameTime.id, newer.id, older.id), result.scores.map { it.id })
        assertEquals(neverPlayed.id, result.selectedId)
    }

    @Test fun recentKeepsLatestPlayPerScoreAndDoesNotReviveDeletedScore() {
        val dir = folder.newFolder()
        val library = ScoreLibrary(dir)
        val first = library.import("a.json", score("早先", 5)).first
        val second = library.import("b.json", score("后来", 9)).first
        library.import("c.json", score("未播放", 8))
        assertEquals("未播放", library.selectedWithId()?.parsed?.score?.name)
        assertTrue(library.recent(20).isEmpty())
        assertTrue(library.recordPlayed(first.id, 100L))
        assertTrue(library.recordPlayed(second.id, 200L))
        assertTrue(library.recordPlayed(first.id, 300L))
        assertFalse(library.recordPlayed(first.id, 250L))
        val reopened = ScoreLibrary(dir)
        assertEquals(listOf(first.id, second.id), reopened.recent(20).map { it.id })
        assertEquals(300L, reopened.recent(1).single().lastPlayedAtMs)
        reopened.delete(first.id)
        assertFalse(reopened.recordPlayed(first.id, 400L))
        assertEquals(listOf(second.id), ScoreLibrary(dir).recent(20).map { it.id })
    }
}
