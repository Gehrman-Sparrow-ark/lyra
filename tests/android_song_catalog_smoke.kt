package com.lyricswidget.app

fun main() {
    fun song(title: String, artist: String, player: String, id: String, at: Long, art: String = "") =
        PlayedSong(title, artist, "", player, id, at, art)
    val sp = "com.spotify.music"
    val ym = "io.ymusic.android"
    val a = song("Reminisce", "Said The Sky & Taylor Acorn", sp, "a", 6, "art")
    val b = song("Said The Sky - Reminisce (Lyrics) Feat. Taylor Acorn", "YouTube Music", ym, "b", 8)
    val only = song("Only One", "The Neighbourly", sp, "c", 9)
    val topic = song("Only One", "The Neighbourly - Topic", ym, "d", 1, "cover")
    val angela = song("Angela", "The Lumineers", sp, "e", 10)
    val angelaUpload = song("The Lumineers - Angela", "The Lumineers", ym, "f", 2)
    val other = song("Only One", "Another Band", ym, "g", 11)
    val live = song("Angela (Live)", "The Lumineers", ym, "h", 13)
    val unknown1 = song("Mystery", "", ym, "i", 15)
    val unknown2 = song("Mystery", "", ym, "j", 16)
    val catalog = songCatalog(listOf(a, b, only, topic, angela, angelaUpload, other, live, unknown1, unknown2))
    check(catalog.size == 7)
    fun saved(title: String, artist: String) = catalog.single { it.display.title == title && it.display.artist == artist }
    val grouped = saved("Reminisce", "Said The Sky & Taylor Acorn")
    check(grouped.forPlayer(ym) == b && grouped.forPlayer(sp) == a)
    check(grouped.display.cover == "art")
    check(saved("Only One", "The Neighbourly").display.cover == "cover")
    check(saved("Angela", "The Lumineers").variants.size == 2)
    check(saved("Angela (Live)", "The Lumineers").variants.size == 1)
    check(saved("Only One", "Another Band").variants.size == 1)
    check(catalog.count { it.display.title == "Mystery" } == 2)
    check(songCatalog(listOf(a.copy(playedAt = 20), b)).single().display.identity == grouped.display.identity)
    check(searchSongs(catalog.map { it.display }, "taylor acorn").single().title == "Reminisce")
    val songwriterA = song("A-One", "ABC", sp, "a", 6)
    val songwriterB = song("A One", "ÀBC", ym, "b", 6)
    check(songCatalog(listOf(songwriterA, songwriterB)).size == 2)
    check(artworkLookupTitle("Example Song.MP3") == "Example Song")
    check(artworkLookupTitle("Example Song (Live).flac ") == "Example Song (Live)")
    check(artworkLookupTitle("Song.with.punctuation") == "Song.with.punctuation")
    val raw = listOf(a, b, only, topic, angela, angelaUpload, other, live, unknown1, unknown2)
    check(excludeCatalogEntries(raw, setOf(grouped.display.catalogId)) == raw - setOf(a, b))
    check(excludeCatalogEntries(raw, setOf(unknown1.catalogKeyId())) == raw - unknown1)
    check(excludeCatalogEntries(raw, catalog.map { it.display.catalogId }.toSet()).isEmpty())
    println("Passed catalog deduplication, metadata preservation, version separation and search checks.")
}
