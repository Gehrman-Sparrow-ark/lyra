package com.lyricswidget.app

import org.json.JSONArray
import org.json.JSONObject

/** Marshals Android DTOs; matching and validation belong to the Rust core. */
internal object AndroidDomain {
    init { System.loadLibrary("lyra_core") }

    private external fun callNative(request: String, backupOnly: Boolean): String?

    fun value(op: String, vararg fields: Pair<String, Any?>): Any? {
        val request = JSONObject().put("op", op)
        fields.forEach { (key, value) -> request.put(key, value ?: JSONObject.NULL) }
        return decode(request.toString(), false)
    }

    private fun decode(request: String, backupOnly: Boolean): Any? {
        val reply = JSONObject(checkNotNull(callNative(request, backupOnly)) { "Lyra's native engine did not respond." })
        if (reply.has("error")) throw IllegalArgumentException(reply.getString("error"))
        return if (reply.isNull("value")) null else reply.get("value")
    }

    fun backup(text: String): JSONObject = decode(text, true) as JSONObject

    fun array(op: String, vararg fields: Pair<String, Any?>) = value(op, *fields) as JSONArray
    fun indices(array: JSONArray): List<Int> = (0 until array.length()).map(array::getInt)
    fun strings(array: JSONArray): List<String> = (0 until array.length()).map(array::getString)
    fun songs(items: List<PlayedSong>): JSONArray = JSONArray().apply {
        items.forEach { put(song(it)) }
    }
    fun song(item: PlayedSong): JSONObject = JSONObject().put("title", item.title)
        .put("artist", item.artist).put("album", item.album).put("player", item.player)
        .put("mediaId", item.mediaId).put("playedAt", item.playedAt).put("hasCover", item.cover.isNotEmpty())
        .put("mediaUri", item.mediaUri).put("catalogId", item.catalogId)
}
