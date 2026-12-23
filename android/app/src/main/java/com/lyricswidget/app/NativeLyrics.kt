package com.lyricswidget.app

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Serialization and OS boundary. The Rust library owns lyric and synchronization state. */
internal object NativeLyrics {
    init { System.loadLibrary("lyra_core") }

    private external fun dispatch(input: String): String
    private external fun nativePosition(now: Double): Double
    private external fun nativeTick(now: Double): Int

    fun call(op: String, vararg fields: Pair<String, Any?>): Any? {
        val request = JSONObject().put("op", op)
        for ((key, value) in fields) request.put(key, value ?: JSONObject.NULL)
        return call(request)
    }

    fun call(request: JSONObject): Any? = JSONTokener(dispatch(request.toString())).nextValue()
        .let { if (it == JSONObject.NULL) null else it }

    fun position(now: Double): Double = nativePosition(now)
    fun tick(now: Double): Int = nativeTick(now)
}

internal inline fun <T> JSONArray.items(read: (Int) -> T): List<T> = List(length(), read)
