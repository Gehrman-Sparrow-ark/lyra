package com.lyricswidget.app

/** MediaSession's update time is elapsed realtime; zero means no update timestamp. */
internal fun estimatePosition(positionMs: Long, updatedMs: Long, nowMs: Long,
                              playing: Boolean, speed: Double): Double {
    val elapsed = if (playing && updatedMs > 0 && updatedMs <= nowMs) nowMs - updatedMs else 0L
    return positionMs / 1000.0 + elapsed / 1000.0 * speed
}

internal fun isYMusicPackage(name: String): Boolean =
    name == "io.ymusic.android" || name == "io.ymusic.android.debug" ||
        name == "com.kapp.youtube.final"

/**
 * Extra tolerance for YMusic's sampled progress during session/menu/buffer transitions.
 * Anchor to fresh positions (including backwards seeks); never require monotonic song position.
 * Only the time base is monotonic.
 */
internal class YMusicClock {
    private var anchor: Double? = null
    private var anchorAt = 0L
    private var advancing = false
    private var speed = 1.0
    val lastRate: Double get() = speed
    private var previousPositionMs: Long? = null
    private var previousStampMs = 0L

    fun reset() {
        anchor = null
        anchorAt = 0
        advancing = false
        speed = 1.0
        previousPositionMs = null
        previousStampMs = 0
    }

    fun observe(
        positionMs: Long, stampMs: Long, nowMs: Long, playing: Boolean,
        buffering: Boolean, rate: Double
    ): Double? {
        val predicted = anchor?.plus(
            if (advancing) (nowMs - anchorAt).coerceAtLeast(0L) * speed / 1000.0 else 0.0
        )
        val validStamp = stampMs in 1L..nowMs
        val timestampWentBack = validStamp && previousStampMs > stampMs
        // Unstamped samples are still meaningful when they move. A repeated old anchor must
        // not be treated as a new snapshot every time a binder poll returns it.
        val repeated = previousPositionMs == positionMs &&
            (!validStamp || previousStampMs == stampMs || positionMs == 0L) && advancing == playing
        val transientZero = positionMs == 0L && predicted != null && predicted > 1.0 &&
            (buffering || (playing && !validStamp))
        val sampled = if (positionMs >= 0 && !timestampWentBack && !transientZero && !repeated) {
            previousPositionMs = positionMs
            previousStampMs = if (validStamp) stampMs else 0L
            estimatePosition(positionMs, stampMs, nowMs, playing, rate)
        } else null

        // Ignore sub-frame corrections while advancing; apply real clock changes immediately.
        val position = if (sampled != null && predicted != null && playing && advancing &&
            speed == rate && positionMs != 0L && kotlin.math.abs(sampled - predicted) < 0.08
        ) predicted else sampled ?: predicted

        anchor = position
        anchorAt = nowMs
        advancing = playing && !buffering
        speed = rate
        return position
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

private val LENGTH_TAG = Regex("""^\s*\[length:\s*([0-9:.]+)\s*]""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
private val DURATION_SECONDS = Regex("""\d+(?:\.\d+)?""")

internal fun positiveDuration(seconds: Double): Double =
    seconds.takeIf { it.isFinite() && it > 0.0 } ?: 0.0

internal fun lyricDurationTag(lrc: String): Double {
    val parts = LENGTH_TAG.find(lrc)?.groupValues?.get(1)?.split(':') ?: return 0.0
    if (parts.size > 3 || parts.dropLast(1).any { it.toLongOrNull() == null } ||
        !DURATION_SECONDS.matches(parts.last())) return 0.0
    val total = parts.fold(0.0) { sum, part -> sum * 60.0 + (part.toDoubleOrNull() ?: return 0.0) }
    return positiveDuration(total)
}

internal fun makeLyricSpeedEstimate(reference: Double, lastLine: Double, song: Double): LyricSpeedEstimate? {
    val duration = positiveDuration(song)
    val full = positiveDuration(reference)
    val lyric = full.takeIf { it > 0.0 } ?: positiveDuration(lastLine)
    if (duration == 0.0 || lyric == 0.0) return null
    val ratio = 100.0 * lyric / duration
    if (!ratio.isFinite() || ratio !in 0.5..10000.0) return null
    return LyricSpeedEstimate(kotlin.math.floor(ratio + 0.5).toInt(), lyric, duration, full == 0.0)
}

internal fun lyricClock(position: Double, lead: Double, percent: Int): Double =
    (position + lead) * (percent / 100.0)
