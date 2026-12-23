package com.lyricswidget.app

import org.json.JSONObject

/** Immutable view projection of a candidate already matched and ranked by Rust. */
class Cand(
    val source: String,
    val artist: String,
    val title: String,
    val album: String,
    val duration: Double,
    val score: Double,
    val lrc: String,
    val path: String
) {
    internal companion object {
        fun decode(obj: JSONObject) = Cand(
            obj.optString("source"), obj.optString("artist"), obj.optString("title"), obj.optString("album"),
            obj.optDouble("duration", 0.0), obj.optDouble("score", 0.0), obj.optString("lrc"), obj.optString("path")
        )
    }
}
