package com.lyricswidget.app

fun main() {
    fun song(n: Int, player: String = "spotify", cover: String = "") =
        PlayedSong("Song $n", "Singer $n", "Album $n", player, "id$n", n.toLong(), cover)

    val recent = mergeSongs((1..60).map { song(it) }, emptyList())
    check(recent.size == 50 && recent.first().title == "Song 60" && recent.last().title == "Song 11")
    val replayed = song(14).copy(playedAt = 61)
    val reordered = mergeSongs(listOf(replayed), recent)
    check(reordered.first() == replayed && reordered.count { it.title == "Song 14" } == 1)
    val same = replayed.copy(title = " SONG 14 ", playedAt = 62)
    val retained = mergeSongs(listOf(same), listOf(replayed.copy(cover = "old")))
    check(retained.single().cover == "old")
    check(mergeSongs(listOf(replayed), listOf(replayed.copy(player = "youtube"))).size == 2)
    check(searchSongs(recent, "singer  11").single().title == "Song 11")
    check(searchSongs(recent, "ALBUM 60").single().title == "Song 60")
    check(searchSongs(recent, "not present").isEmpty())
    check(searchSongs(recent, " ").size == 50)

    val edited = "[offset:-100]\n[00:03.004]third\n[00:01.250][00:02.000]repeat"
    val (parsed, offset) = Lrc.parse(edited)
    check(offset == -100 && parsed == listOf(Line(1.25, "repeat"), Line(2.0, "repeat"), Line(3.004, "third")))
    check(Lrc.stamp(59.9996) == "[01:00.000]")
    check(Lrc.stamp(12.345) == "[00:12.345]")
    check(Lrc.stamp(-0.25) == "[00:00.000]")
    check(Lrc.parse("[9999999999999:00] malformed").first.isEmpty())
    check(Lrc.parse("[00:02] One line").first.single() == Line(2.0, "One line"))
    check(Lrc.editFileName("AB", "C") != Lrc.editFileName("A", "BC"))
    check(Lrc.editFileName("/", "../").matches(Regex("""edit-[0-9a-f]{64}\.lrc""")))
    println("16 song-history and timestamp checks passed.")
}
