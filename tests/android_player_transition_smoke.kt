package com.lyricswidget.app

fun main() {
    val player = "com.example.offline"
    val local = "content://media/external/audio/media/3"
    val song = PlayedSong("Title", "Artist", "Album", player, local, 0)
    check(musicPackageName(player))
    check(!musicPackageName("com.example/path"))
    check(!musicPackageName("com.example\n.other"))
    check(localReplayUri(song, player) == local)
    check(localReplayUri(song, "com.other.player") == null)
    check(localReplayUri(song.copy(mediaId = "file:///private.mp3"), player) == null)
    check(localReplayUri(song.copy(mediaId = "https://example.invalid/song"), player) == null)
    val gate = TrackTransition()
    val old = TrackTransition.Sample(1000, 190_000, 3)
    val fresh = TrackTransition.Sample(1210, 40, 3)
    check(gate.usable(listOf("A"), old, 1000))
    check(!gate.usable(listOf("B"), old, 1100))
    check(!gate.usable(listOf("C"), old, 1150))
    check(gate.usable(listOf("C"), fresh, 1210))
    check(!gate.usable(listOf("D"), fresh, 1220))
    check(gate.usable(listOf("D"), fresh, 1570))
    gate.reset()
    check(gate.usable(listOf("A"), old, 1590))
    println("Offline URI and rapid A → B → C transition checks passed.")
}
