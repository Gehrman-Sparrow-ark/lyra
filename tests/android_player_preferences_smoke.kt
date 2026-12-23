package com.lyricswidget.app

fun main() {
    val original = parsePlayerChoices("original")
    check(original == listOf("original"))
    val spotify = togglePlayerChoice(original, "spotify")
    val all = togglePlayerChoice(spotify, "custom:xyz.mpv.rex")
    check(all == listOf("custom:xyz.mpv.rex", "spotify", "original"))
    check(togglePlayerChoice(all, "spotify") == listOf("custom:xyz.mpv.rex", "original"))
    check(parsePlayerChoices("ymusic|spotify|ymusic|invalid|custom:bad package") == listOf("ymusic", "spotify"))
    check(parsePlayerChoices("").isEmpty())
    check(artworkLookupTitle("I Hope It ALL Works Out (Official Visualizer)") == "I Hope It ALL Works Out")
    check(artworkLookupTitle("Same song (Live).flac") == "Same song (Live)")
    check(artworkLookupTitle("Song (Official Audio) [Lyrics].mp4") == "Song")
    println("Lyra player preferences and artwork titles passed")
}
