package com.lyricswidget.app

import java.net.URI

internal fun sameReplayMetadata(song: PlayedSong, title: String?, artist: String?): Boolean =
    title?.trim()?.equals(song.title.trim(), ignoreCase = true) == true &&
        artist.orEmpty().trim().equals(song.artist.trim(), ignoreCase = true)

internal fun spotifyReplayId(value: String): String? {
    val id = if (value.startsWith("spotify:track:")) value.removePrefix("spotify:track:")
        else if (value.startsWith("https://open.spotify.com/track/")) value.substringAfter("/track/").substringBefore('?')
        else value
    return id.takeIf { it.matches(Regex("[A-Za-z0-9]{22}")) }
}

internal fun youtubeReplayId(value: String): String? {
    val pattern = Regex("[A-Za-z0-9_-]{11}")
    if (pattern.matches(value)) return value
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    if (uri.scheme != "https" || uri.rawUserInfo != null) return null
    val id = when (uri.host) {
        "youtu.be" -> uri.path.removePrefix("/")
        "www.youtube.com", "youtube.com", "music.youtube.com", "m.youtube.com" ->
            if (uri.path == "/watch") uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("v=") }?.substring(2)
            else null
        else -> null
    }
    return id?.takeIf(pattern::matches)
}

internal fun matchesReplayTrack(song: PlayedSong, player: String, id: String?, title: String?, artist: String?): Boolean =
    if (player == song.player && song.mediaId.isNotBlank() && !id.isNullOrBlank()) id == song.mediaId
    else sameReplayMetadata(song, title, artist)

/** Recent-play changes must not move the active card, but new and removed songs still update the deck. */
internal fun stableSwipeDeck(previous: List<List<String>>, matches: List<PlayedSong>): List<PlayedSong> {
    val byIdentity = matches.associateBy { it.identity }
    val known = previous.toHashSet()
    return previous.mapNotNull(byIdentity::get) + matches.filterNot { it.identity in known }
}
