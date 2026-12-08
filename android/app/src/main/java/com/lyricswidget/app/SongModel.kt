package com.lyricswidget.app

import java.util.Locale

internal data class PlayedSong(val title: String, val artist: String, val album: String, val player: String,
    val mediaId: String, val playedAt: Long, val cover: String = "", val mediaUri: String = "", val catalogId: String = "") {
    val identity get() = if (catalogId.isNotEmpty()) listOf(catalogId) else listOf(title, artist, player).map { it.trim().lowercase(Locale.ROOT) }.let {
        if (artist.isBlank() && mediaId.isNotBlank()) it + mediaId else it
    }
    val query get() = listOf(title, artist).filter(String::isNotBlank).joinToString(" ")
}

/** Latest play wins; late metadata with no picture must not erase older art. */
internal fun mergeSongs(incoming: List<PlayedSong>, old: List<PlayedSong>): List<PlayedSong> {
    val sorted = (incoming + old).sortedByDescending { it.playedAt }
    val covers = sorted.filter { it.cover.isNotEmpty() }.groupBy { it.identity }
    return sorted.distinctBy { it.identity }.take(50).map { entry ->
        val older = sorted.firstOrNull { it.identity == entry.identity && it.mediaId == entry.mediaId && it.mediaUri.isNotBlank() }
        entry.copy(cover = entry.cover.ifEmpty { covers[entry.identity]?.firstOrNull()?.cover.orEmpty() },
            mediaUri = entry.mediaUri.ifEmpty { older?.mediaUri.orEmpty() })
    }
}

internal fun searchSongs(songs: List<PlayedSong>, query: String): List<PlayedSong> {
    val terms = query.trim().split(Regex("""\s+""")).filter(String::isNotEmpty)
    return songs.filter { song ->
        val haystack = listOf(song.title, song.artist, song.album).joinToString(" ")
        terms.all { haystack.contains(it, ignoreCase = true) }
    }
}
