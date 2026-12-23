package com.lyricswidget.app

import org.json.JSONArray

internal data class SavedSong(val display: PlayedSong, val variants: List<PlayedSong>) {
    fun forPlayer(player: String): PlayedSong? = (AndroidDomain.value("forPlayer",
        "songs" to AndroidDomain.songs(variants), "value" to player) as? Number)?.toInt()?.let(variants::get)
}

internal fun songCatalogKey(song: PlayedSong): List<String> =
    AndroidDomain.strings(AndroidDomain.array("catalogKey", "song" to AndroidDomain.song(song)))

internal fun PlayedSong.catalogKeyId(): String =
    AndroidDomain.value("catalogKeyId", "song" to AndroidDomain.song(this)) as String

internal fun excludeCatalogEntries(songs: List<PlayedSong>, ids: Set<String>): List<PlayedSong> =
    AndroidDomain.indices(AndroidDomain.array("exclude", "songs" to AndroidDomain.songs(songs),
        "ids" to JSONArray(ids))).map(songs::get)

internal fun songCatalog(songs: List<PlayedSong>): List<SavedSong> {
    val groups = AndroidDomain.array("catalog", "songs" to AndroidDomain.songs(songs))
    return (0 until groups.length()).map { i ->
        val group = groups.getJSONObject(i)
        val variants = AndroidDomain.indices(group.getJSONArray("variants")).map(songs::get)
        val cover = if (group.isNull("cover")) "" else songs[group.getInt("cover")].cover
        SavedSong(variants.first().copy(title = group.getString("title"), artist = group.getString("artist"),
            cover = cover, catalogId = group.getString("catalogId")), variants)
    }
}
