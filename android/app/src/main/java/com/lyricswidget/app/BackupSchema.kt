package com.lyricswidget.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal fun readBounded(stream: InputStream, max: Int): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = stream.read(buffer)
        if (n < 0) break
        require(out.size() + n <= max) { "The selected file is too large." }
        out.write(buffer, 0, n)
    }
    return out.toString(Charsets.UTF_8.name()).removePrefix("\uFEFF")
}

internal object BackupSchema {
    const val FORMAT = "lyrics-widget-android"
    const val VERSION = 1
    const val MAX_BACKUP = 16 * 1024 * 1024
    internal const val MAX_LRC = 512 * 1024
    const val MAX_FILES = 3000

    private val bools = setOf("enabled", "whiteLogo", "coverColors", "alignLeft", "showArt", "showTitle",
        "showProgress", "showControls", "hideWhenPaused", "hideNoLyrics", "lockPos", "saveHistory", "autoUpdate")
    private val ints = mapOf("bgOpacity" to (20..100), "textScale" to (70..140), "visibleLines" to (1..5),
        "radius" to (0..40), "widthPct" to (60..100), "posX" to (-200..200),
        "posY" to (-1..10000), "historyView" to (0..2))
    private val choices = mapOf("appAccent" to setOf("wallpaper", "classic", "ocean", "forest", "lavender"),
        "appMode" to setOf("system", "light", "dark"), "appBackdrop" to setOf("solid", "transparent", "blur", "photo"),
        "preferredPlayer" to setOf("original", "spotify", "youtube", "ymusic"))

    fun validatePrefs(json: JSONObject): Map<String, Any> {
        val prefs = mutableMapOf<String, Any>()
        for (key in json.keys()) {
            val v = json.get(key)
            when {
                key in bools -> { require(v is Boolean); prefs[key] = v }
                key == "refreshRateHz" -> {
                    require(v is Int && v in RefreshRateSelection.choices)
                    prefs[key] = v
                }
                key in ints -> {
                    require(v is Int && v in ints.getValue(key) && (key != "visibleLines" || v in setOf(1, 3, 5)))
                    prefs[key] = v
                }
                key in choices -> { require(v is String && v in choices.getValue(key)); prefs[key] = v }
                key == "bg" || key == "line" -> {
                    require(v is String && ((v.isEmpty() && key == "line") ||
                        (v.length in 1..32 && isColor(v))))
                    prefs[key] = v
                }
            }
        }
        return prefs
    }

    private fun isColor(value: String): Boolean =
        value.matches(Regex("""#[a-fA-F0-9]{6}([a-fA-F0-9]{2})?""")) ||
            value.lowercase(java.util.Locale.ROOT) in setOf("black", "darkgray", "gray", "lightgray", "white",
                "red", "green", "blue", "yellow", "cyan", "magenta", "aqua", "fuchsia", "darkgrey", "grey",
                "lightgrey", "lime", "maroon", "navy", "olive", "purple", "silver", "teal")

    fun safeName(name: String): Boolean = name.length > 4 && !name.startsWith('.') &&
        name.toByteArray(Charsets.UTF_8).size <= 255 && name.endsWith(".lrc", ignoreCase = true) &&
        name.none { it == '/' || it == '\\' || it.code < 32 }


    data class Payload(val settings: Map<String, Any>, val speeds: Map<String, Any>, val songs: JSONArray,
        val lyrics: Map<String, String>)

    fun read(json: JSONObject): Payload {
        require(json.optString("format") == FORMAT && json.optInt("version") == VERSION) {
            "This is not a supported Lyrics Widget backup."
        }
        val prefs = validatePrefs(json.getJSONObject("settings"))
        val speedJson = json.getJSONObject("speeds")
        require(speedJson.length() <= 20_000)
        val speed = speedJson.keys().asSequence().associateWith { key ->
            val value = speedJson.get(key)
            require(key.isNotEmpty() && key.length <= 3000 && value is Int && value in 50..200)
            value
        }
        val songData = json.getJSONArray("songs")
        require(songData.length() <= 50)
        val lrc = json.getJSONObject("lyrics")
        require(lrc.length() <= MAX_FILES)
        val entries = lrc.keys().asSequence().associateWith { key ->
            require(safeName(key)) { "Invalid lyric filename in backup." }
            val value = lrc.get(key)
            require(value is String && value.toByteArray(Charsets.UTF_8).size <= MAX_LRC)
            value
        }

        return Payload(prefs, speed, songData, entries)
    }
}
