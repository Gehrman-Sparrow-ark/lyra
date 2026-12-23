package com.lyricswidget.app

import org.json.JSONArray

internal fun sameReplayMetadata(song: PlayedSong, title: String?, artist: String?): Boolean =
    AndroidDomain.value("sameMetadata", "song" to AndroidDomain.song(song), "title" to title, "artist" to artist) as Boolean

internal fun spotifyReplayId(value: String): String? = AndroidDomain.value("spotify", "value" to value) as? String

internal fun youtubeReplayId(value: String): String? = AndroidDomain.value("youtube", "value" to value) as? String

internal fun matchesReplayTrack(song: PlayedSong, player: String, id: String?, title: String?, artist: String?): Boolean =
    AndroidDomain.value("replayMatches", "song" to AndroidDomain.song(song), "player" to player,
        "id" to id, "title" to title, "artist" to artist) as Boolean

internal fun stableSwipeDeck(previous: List<List<String>>, matches: List<PlayedSong>): List<PlayedSong> =
    AndroidDomain.indices(AndroidDomain.array("deck", "previous" to JSONArray().apply {
        previous.forEach { put(JSONArray(it)) }
    }, "songs" to AndroidDomain.songs(matches))).map(matches::get)

internal fun musicPackageName(value: String): Boolean = AndroidDomain.value("musicPackage", "value" to value) as Boolean

internal fun localReplayUri(song: PlayedSong, target: String): String? =
    AndroidDomain.value("localReplay", "song" to AndroidDomain.song(song), "target" to target) as? String
