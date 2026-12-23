package com.lyricswidget.app

import org.json.JSONArray

data class Line(val t: Double, val text: String)

/** UI and document-picker projection of the native LRC codec. */
object Lrc {
    fun parse(text: String): Pair<List<Line>, Int> {
        val parsed = NativeLyrics.call("parse", "text" to text) as JSONArray
        val lines = parsed.getJSONArray(0)
        return lines.items {
            val line = lines.getJSONArray(it)
            Line(line.getDouble(0), line.getString(1))
        } to parsed.getLong(1).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
    }

    fun synced(lrc: String?): Boolean = lrc != null && NativeLyrics.call("synced", "text" to lrc) == true
    fun withOffset(lrc: String, offMs: Int): String =
        NativeLyrics.call("withOffset", "text" to lrc, "ms" to offMs) as String
    fun editFileName(artist: String, title: String): String =
        NativeLyrics.call("filename", "artist" to artist, "title" to title) as String
    fun stamp(seconds: Double): String =
        NativeLyrics.call("stamp", "seconds" to seconds.takeIf { it.isFinite() }) as String
    fun safeName(artist: String, title: String): String =
        NativeLyrics.call("safeName", "artist" to artist, "title" to title) as String
}
