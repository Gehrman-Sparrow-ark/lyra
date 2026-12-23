package com.lyricswidget.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Bound Android document stream I/O before handing it to the Rust validator. */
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

    private fun fields(json: JSONObject): Map<String, Any> =
        json.keys().asSequence().associateWith(json::get)

    fun validatePrefs(json: JSONObject): Map<String, Any> =
        fields(AndroidDomain.value("backupPrefs", "settings" to json) as JSONObject)

    fun safeName(name: String): Boolean = AndroidDomain.value("backupName", "value" to name) as Boolean

    data class Payload(val settings: Map<String, Any>, val speeds: Map<String, Any>, val songs: JSONArray,
        val lyrics: Map<String, String>)

    fun read(json: JSONObject): Payload = read(json.toString(), json)

    fun read(text: String): Payload = read(text, null)

    private fun read(text: String, alreadyParsed: JSONObject?): Payload {
        val settings = fields(AndroidDomain.backup(text))
        val json = alreadyParsed ?: JSONObject(text)
        val lyrics = json.getJSONObject("lyrics")
        return Payload(settings, fields(json.getJSONObject("speeds")), json.getJSONArray("songs"),
            lyrics.keys().asSequence().associateWith(lyrics::getString))
    }
}
