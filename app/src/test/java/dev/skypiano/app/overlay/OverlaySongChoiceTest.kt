package dev.skypiano.app.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class OverlaySongChoiceTest {
    private val songs = listOf(
        OverlaySongChoice(null, "内置 · 试奏", false),
        OverlaySongChoice("a", "Moon 小曲", false, isFavorite = true),
        OverlaySongChoice("b", "Moon 小曲", true),
        OverlaySongChoice("c", "晨曲", false, isFavorite = true)
    )

    @Test fun searchMatchesTitlesIgnoringCaseAndPreservesStableSelection() {
        assertEquals(listOf(songs[1], songs[2]), songs.filterSongs("  mOOn ", favoritesOnly = false))
        assertEquals(songs, songs.filterSongs(" ", favoritesOnly = false))
    }

    @Test fun favoritesCombineWithSearchAndPreserveSongIds() {
        assertEquals(listOf(songs[1], songs[3]), songs.filterSongs("", favoritesOnly = true))
        assertEquals(listOf(songs[1]), songs.filterSongs("小曲", favoritesOnly = true))
        assertEquals(emptyList<OverlaySongChoice>(), songs.filterSongs("内置", favoritesOnly = true))
    }
}
