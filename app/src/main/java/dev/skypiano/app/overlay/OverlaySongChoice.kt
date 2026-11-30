package dev.skypiano.app.overlay

data class OverlaySongChoice(
    val id: String?,
    val title: String,
    val selected: Boolean,
    val isFavorite: Boolean = false
)

internal fun List<OverlaySongChoice>.filterSongs(keyword: String, favoritesOnly: Boolean): List<OverlaySongChoice> {
    val query = keyword.trim()
    if (query.isEmpty() && !favoritesOnly) return this
    return filter { item ->
        (!favoritesOnly || item.isFavorite) && item.title.contains(query, ignoreCase = true)
    }
}
