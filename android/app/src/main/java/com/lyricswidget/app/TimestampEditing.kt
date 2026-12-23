package com.lyricswidget.app

internal data class TimestampEdit(val start: Int, val end: Int, val replacement: String)

internal fun timestampEdit(text: String, cursor: Int, stamp: String? = null, shiftMs: Int = 0): TimestampEdit? {
    val at = cursor.coerceIn(0, text.length)
    val start = if (at == 0) 0 else text.lastIndexOf('\n', at - 1) + 1
    val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
    val line = text.substring(start, end)
    val leading = line.indexOfFirst { !it.isWhitespace() && !(start == 0 && it == '\uFEFF') }
        .let { if (it < 0) line.length else it }
    if (editorMetadata.matchAt(line, leading) != null) return null
    val tags = mutableListOf<MatchResult>()
    var tagStart = leading
    while (tagStart < line.length) {
        val tag = leadingLrcStamp.matchAt(line, tagStart) ?: break
        tags.add(tag)
        tagStart = tag.range.last + 1
    }
    val relativeCursor = at - start
    val tag = tags.firstOrNull { relativeCursor in it.range } ?: tags.firstOrNull()
    if (tag == null) return stamp?.let { TimestampEdit(start + leading, start + leading, "$it ") }
    val value = stamp ?: Lrc.parse(tag.value + " x").first.firstOrNull()?.let {
        Lrc.stamp((it.t + shiftMs / 1000.0).coerceIn(0.0, MAX_EDITOR_TIME_MS / 1000.0))
    } ?: return null
    return TimestampEdit(start + tag.range.first, start + tag.range.last + 1, value)
}

internal fun durationMatchPercent(first: Double, second: Double): Int? {
    if (!first.isFinite() || !second.isFinite() || first <= 0.0 || second <= 0.0) return null
    return (100.0 * (minOf(first, second) / maxOf(first, second))).toInt().coerceIn(0, 100)
}

internal fun durationMatchLabel(lyrics: Double, song: Double) =
    durationMatchPercent(lyrics, song)?.let { "Time match: $it%" } ?: "Time match: N/A"

private val editorMetadata = Regex("""\[[A-Za-z][A-Za-z0-9_-]*\s*:""")

internal fun firstEditableLyric(text: String): Int {
    var offset = 0
    while (offset < text.length) {
        val end = text.indexOf('\n', offset).let { if (it < 0) text.length else it }
        var start = offset
        while (start < end && (text[start].isWhitespace() || (offset == 0 && text[start] == '\uFEFF'))) start++
        if (start < end && editorMetadata.matchAt(text, start) == null) return start
        offset = end + 1
    }
    return text.length
}

private val leadingLrcStamp = Regex("""\[(\d{1,5}):(\d{1,2})(?:[.:](\d{1,9}))?]""")
private val exactEditorTime = Regex("""(\d{1,5}):([0-5]\d)(?:[.,](\d{1,3}))?""")
private const val MAX_EDITOR_TIME_MS = 86_400_000L // Same 24-hour ceiling as the Rust LRC codec.

internal fun exactEditorStamp(input: String): String? {
    val match = exactEditorTime.matchEntire(input.trim()) ?: return null
    val (_, minutes, seconds, fraction) = match.groupValues
    val ms = minutes.toLong() * 60_000 + seconds.toInt() * 1_000 + fraction.padEnd(3, '0').toInt()
    return ms.takeIf { it <= MAX_EDITOR_TIME_MS }?.let(::formatEditorStamp)
}

private fun formatEditorStamp(millis: Long): String {
    val ms = millis.coerceIn(0, MAX_EDITOR_TIME_MS)
    return "[${(ms / 60_000).toString().padStart(2, '0')}:${(ms / 1_000 % 60).toString().padStart(2, '0')}." +
        "${(ms % 1_000).toString().padStart(3, '0')}]"
}

internal fun shiftEditorStamps(text: String, byMs: Int): String = buildString(text.length) {
    var start = 0
    while (start < text.length) {
        val newline = text.indexOf('\n', start)
        val end = if (newline < 0) text.length else newline + 1
        var cursor = start
        while (cursor < end && text[cursor] != '\n' &&
            (text[cursor].isWhitespace() || (start == 0 && text[cursor] == '\uFEFF'))) cursor++
        append(text, start, cursor)
        while (cursor < end) {
            val tag = leadingLrcStamp.matchAt(text, cursor) ?: break
            val (_, minutes, seconds, fraction) = tag.groupValues
            val fractionMs = if (fraction.isEmpty()) 0
                else fraction.padEnd(9, '0').toInt().let { (it + 500_000) / 1_000_000 }
            val millis = minutes.toLong() * 60_000 + seconds.toInt() * 1_000 + fractionMs
            if (seconds.toInt() < 60 && millis <= MAX_EDITOR_TIME_MS)
                append(formatEditorStamp(millis + byMs))
            else append(tag.value)
            cursor = tag.range.last + 1
        }
        append(text, cursor, end)
        start = end
    }
}

internal data class EditorSnapshot(val text: String, val cursor: Int)

internal class EditorHistory(private val limit: Int = 20) {
    private val past = ArrayDeque<EditorSnapshot>()
    private val future = ArrayDeque<EditorSnapshot>()
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun clear() {
        past.clear()
        future.clear()
    }

    fun record(previous: EditorSnapshot) {
        if (past.lastOrNull() != previous) {
            past.addLast(previous)
            if (past.size > limit) past.removeFirst()
        }
        future.clear()
    }

    fun undo(current: EditorSnapshot): EditorSnapshot? = past.removeLastOrNull()?.also {
        future.addLast(current)
    }

    fun redo(current: EditorSnapshot): EditorSnapshot? = future.removeLastOrNull()?.also {
        past.addLast(current)
    }
}
