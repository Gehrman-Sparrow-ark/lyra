package com.lyricswidget.app

import java.util.Locale

internal data class PlayedSong(val title: String, val artist: String, val album: String, val player: String,
    val mediaId: String, val playedAt: Long, val cover: String = "", val mediaUri: String = "", val catalogId: String = "") {
    val identity get() = if (catalogId.isNotEmpty()) listOf(catalogId) else listOf(title, artist, player).map { it.trim().lowercase(Locale.ROOT) }.let {
        if (artist.isBlank() && mediaId.isNotBlank()) it + mediaId else it
    }
    val query get() = listOf(title, artist).filter(String::isNotBlank).joinToString(" ")
}

/** Rust selects the retained rows and cover/URI source indices, without copying bitmap data. */
internal fun mergeSongs(incoming: List<PlayedSong>, old: List<PlayedSong>): List<PlayedSong> {
    val input = incoming + old
    val rows = AndroidDomain.array("merge", "songs" to AndroidDomain.songs(input))
    return (0 until rows.length()).map { i ->
        val row = rows.getJSONArray(i)
        input[row.getInt(0)].copy(
            cover = if (row.isNull(1)) "" else input[row.getInt(1)].cover,
            mediaUri = if (row.isNull(2)) "" else input[row.getInt(2)].mediaUri)
    }
}

internal fun searchSongs(songs: List<PlayedSong>, query: String): List<PlayedSong> =
    AndroidDomain.indices(AndroidDomain.array("search", "songs" to AndroidDomain.songs(songs),
        "query" to query)).map(songs::get)

internal fun artworkLookupTitle(title: String): String = AndroidDomain.value("artTitle", "value" to title) as String
