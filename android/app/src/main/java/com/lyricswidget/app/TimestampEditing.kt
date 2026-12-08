package com.lyricswidget.app

internal data class TimestampEdit(val start: Int, val end: Int, val replacement: String)

internal fun timestampEdit(text: String, cursor: Int, stamp: String? = null, shiftMs: Int = 0): TimestampEdit? {
    val at = cursor.coerceIn(0, text.length)
    val start = if (at == 0) 0 else text.lastIndexOf('\n', at - 1) + 1
    val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
    val line = text.substring(start, end)
    val pattern = Regex("""\[\d{1,5}:\d{1,2}(?:[.:]\d{1,6})?]""")
    val tags = mutableListOf<MatchResult>()
    var tagStart = 0
    for (tag in pattern.findAll(line)) {
        if (tag.range.first != tagStart) break
        tags.add(tag)
        tagStart = tag.range.last + 1
    }
    val relativeCursor = at - start
    val tag = tags.firstOrNull { relativeCursor in it.range } ?: tags.firstOrNull()
    if (tag == null) return stamp?.let { TimestampEdit(start, start, "$it ") }
    val value = stamp ?: Lrc.parse(tag.value + " x").first.firstOrNull()?.let {
        Lrc.stamp((it.t + shiftMs / 1000.0).coerceAtLeast(0.0))
    } ?: return null
    return TimestampEdit(start + tag.range.first, start + tag.range.last + 1, value)
}

internal fun durationMatchPercent(first: Double, second: Double): Int? {
    if (!first.isFinite() || !second.isFinite() || first <= 0.0 || second <= 0.0) return null
    return (100.0 * (minOf(first, second) / maxOf(first, second))).toInt().coerceIn(0, 100)
}

internal fun durationMatchLabel(lyrics: Double, song: Double) =
    durationMatchPercent(lyrics, song)?.let { "Time match: $it%" } ?: "Time match: N/A"
