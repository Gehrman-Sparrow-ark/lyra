package com.lyricswidget.app

import java.text.Normalizer
import java.util.Locale

private data class TrackLabel(val title: String, val artist: String, val titleKey: String, val artistKey: String)
private val uploadLabel = Regex("""[\[(]\s*(?:(?:official\s+)?(?:music\s+video|lyric\s+video|audio|video)|lyrics)\s*[\])]""", RegexOption.IGNORE_CASE)
private val featuring = Regex("""\s*[\[(]?\b(?:feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
private val topic = Regex("""\s*[-–—]\s*topic\s*$""", RegexOption.IGNORE_CASE)
private val providers = setOf("ymusic", "you tube music", "youtube music", "youtube", "spotify", "unknown artist")
private val creditSplit = Regex("""\s+[-–—]\s+""")
private val joinArtist = Regex("""\s+(?:&|and|x|with)\s+|,\s*""", RegexOption.IGNORE_CASE)

private fun normalized(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    .replace(Regex("""['’]"""), "").replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
private fun artistName(value: String) = topic.replace(value.trim(), "").trim()
private fun primary(value: String) = normalized(joinArtist.split(featuring.replace(value, ""), 2).first())

private fun PlayedSong.trackLabel(): TrackLabel {
    var credited = artistName(artist).takeUnless { normalized(it) in providers }.orEmpty()
    val output = uploadLabel.replace(title, " ").let { featuring.replace(it, "") }.trim(' ', '-', '–', '—')
    val parts = creditSplit.split(output, limit = 2)
    val cleanTitle = if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank() &&
        (credited.isEmpty() || primary(credited) == primary(parts[0]))) {
        if (credited.isEmpty()) credited = parts[0].trim()
        parts[1].trim()
    } else output
    val safeTitle = cleanTitle.ifBlank { title.trim() }
    return TrackLabel(safeTitle, credited, normalized(safeTitle), primary(credited))
}

internal data class SavedSong(val display: PlayedSong, val variants: List<PlayedSong>) {
    fun forPlayer(player: String): PlayedSong? = variants
        .filter { it.player == player }
        .maxWithOrNull(compareBy<PlayedSong>({ it.mediaId.isNotBlank() || it.mediaUri.isNotBlank() }, { it.playedAt }))
}

internal fun songCatalog(songs: List<PlayedSong>): List<SavedSong> {
    val bySong = linkedMapOf<List<String>, MutableList<Pair<PlayedSong, TrackLabel>>>()
    for (song in songs.sortedByDescending { it.playedAt }) {
        val label = song.trackLabel()
        // Missing artists are ambiguous. Never merge them across player/recording IDs from title alone.
        val key = if (label.artistKey.isNotEmpty() && label.titleKey.isNotEmpty()) listOf(label.titleKey, label.artistKey)
            else listOf(label.titleKey, song.player, song.mediaId.ifBlank { song.artist })
        bySong.getOrPut(key) { mutableListOf() }.add(song to label)
    }
    return bySong.map { (key, group) ->
        val mostRecent = group.first().first
        val clean = group.maxBy { (song, label) ->
            (if (normalized(song.title) == label.titleKey) 4 else 0) +
                (if (label.artist.isNotBlank() && label.artist == song.artist) 2 else 0) +
                (if (song.cover.isNotBlank()) 1 else 0)
        }.second
        // The display key survives a switch between Spotify/YMusic metadata and credit variants.
        val displayKey = key.joinToString("") { "${it.length}:$it" }
        val cover = group.firstNotNullOfOrNull { it.first.cover.takeIf(String::isNotBlank) }.orEmpty()
        val display = mostRecent.copy(title = clean.title, artist = clean.artist, cover = cover, catalogId = displayKey)
        SavedSong(display, group.map { it.first })
    }
}
