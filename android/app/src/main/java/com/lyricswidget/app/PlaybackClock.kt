package com.lyricswidget.app

import org.json.JSONObject

/** MediaSession timestamps are elapsed realtime. Rust corrects position; Kotlin carries the sample. */
internal fun estimatePosition(positionMs: Long, updatedMs: Long, nowMs: Long,
                              playing: Boolean, speed: Double): Double =
    (NativeLyrics.call("estimatePosition", "positionMs" to positionMs, "stampMs" to updatedMs,
        "nowMs" to nowMs, "playing" to playing, "rate" to speed.takeIf { it.isFinite() }) as Number).toDouble()

internal fun isYMusicPackage(name: String): Boolean = NativeLyrics.call("isYMusic", "package" to name) == true

internal class YMusicClock {
    private var memory: JSONObject? = null
    var lastRate: Double = 1.0
        private set

    fun reset() { memory = null; lastRate = 1.0 }

    fun observe(
        positionMs: Long, stampMs: Long, nowMs: Long, playing: Boolean,
        buffering: Boolean, rate: Double
    ): Double? {
        val result = NativeLyrics.call("yMusicSample", "memory" to memory, "positionMs" to positionMs,
            "stampMs" to stampMs, "nowMs" to nowMs, "playing" to playing, "buffering" to buffering,
            "rate" to rate.takeIf { it.isFinite() }) as JSONObject
        memory = result.getJSONObject("memory")
        lastRate = result.getDouble("rate")
        return (result.opt("position") as? Number)?.toDouble()
    }
}

const val MIN_LYRIC_SPEED = 50
const val NORMAL_LYRIC_SPEED = 100
const val MAX_LYRIC_SPEED = 200

data class LyricSpeedEstimate(
    val percent: Int, val lyric: Double, val song: Double, val approximate: Boolean
) {
    val canApply: Boolean get() = percent in MIN_LYRIC_SPEED..MAX_LYRIC_SPEED
}

internal fun lyricDurationTag(lrc: String): Double =
    (NativeLyrics.call("taggedDuration", "text" to lrc) as Number).toDouble()

internal fun makeLyricSpeedEstimate(reference: Double, lastLine: Double, song: Double): LyricSpeedEstimate? =
    (NativeLyrics.call("speedEstimate", "reference" to reference.takeIf { it.isFinite() },
        "lastLine" to lastLine.takeIf { it.isFinite() }, "song" to song.takeIf { it.isFinite() }) as? JSONObject)?.let {
        LyricSpeedEstimate(it.getInt("percent"), it.getDouble("lyric"), it.getDouble("song"), it.getBoolean("approximate"))
    }

internal fun lyricClock(position: Double, lead: Double, percent: Int): Double =
    (NativeLyrics.call("lyricClock", "position" to position, "lead" to lead, "percent" to percent) as Number).toDouble()
