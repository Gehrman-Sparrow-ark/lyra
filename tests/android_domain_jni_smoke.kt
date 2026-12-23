package com.lyricswidget.app

fun main() {
    val spotify = "abcdefghijklmnopqrstuvwxyz".take(22)
    val yt = "abcdef012_-"
    val p = "com.example.player"
    val song = PlayedSong("আমার গান", "শিল্পী", "", p, spotify, 10L, "", "content://com.example.library/audio/3")
    check(matchesReplayTrack(song, p, spotify, null, null))
    check(matchesReplayTrack(song, "com.example.other", null, song.title, song.artist))
    check(!matchesReplayTrack(song, p, "wrong", song.title, song.artist))
    check(spotifyReplayId("spotify:track:$spotify") == spotify)
    check(youtubeReplayId("https://music.youtube.com/watch?v=$yt") == yt)
    check(youtubeReplayId("https://evil.example/?v=$yt") == null)
    check(localReplayUri(song,p) == song.mediaUri && localReplayUri(song,"com.example.other") == null)
    check(localReplayUri(song.copy(mediaUri="content://name@evil.example/track"), p) == null)
    check(searchSongs(listOf(song), "আমার").single() == song)
    check(stableSwipeDeck(listOf(song.identity), listOf(song.copy(title = "New"),song)).first() == song)
    check(runCatching { AndroidDomain.backup("""{"op":"backupPrefs","settings":{}}""") }.isFailure)
    println("Passed Android-to-Rust JNI catalog, Unicode, replay URI and backup boundary checks.")
}
