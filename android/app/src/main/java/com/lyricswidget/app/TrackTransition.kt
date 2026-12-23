package com.lyricswidget.app

import org.json.JSONArray
import org.json.JSONObject

/** Thin adapter for Rust's preceding-track sample hold. */
internal class TrackTransition(private val graceMs: Long = 350) {
    data class Sample(val stamp: Long, val position: Long, val state: Int)
    private var memory: JSONObject? = null

    fun usable(key: List<String>, sample: Sample?, now: Long): Boolean {
        val tuple = sample?.let { JSONArray().put(it.stamp).put(it.position).put(it.state) }
        val result = NativeLyrics.call("trackTransition", "key" to JSONArray(key), "sample" to tuple,
            "nowMs" to now, "graceMs" to graceMs, "memory" to memory) as JSONObject
        memory = result.getJSONObject("memory")
        return result.getBoolean("usable")
    }

    fun reset() { memory = null }
}
