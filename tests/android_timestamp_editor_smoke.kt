package com.lyricswidget.app

fun main() {
    check(exactEditorStamp("1:05.25") == "[01:05.250]")
    check(exactEditorStamp("0:00") == "[00:00.000]")
    check(exactEditorStamp(" 0:12,5 ") == "[00:12.500]")
    check(exactEditorStamp("0:60") == null)
    check(exactEditorStamp("0:12.1234") == null)
    check(exactEditorStamp("1440:00.001") == null)
    check(exactEditorStamp("1440:00") == "[1440:00.000]")

    val before = "\uFEFF  [00:00.020][00:03.2] 第一行 [00:50]\r\n[offset:-25]\r\n[ti:Test]\r\n" +
        "[0:70][00:02.0] lyric\n  Untimed\n[1440:00.000] End\n"
    val shifted = "\uFEFF  [00:00.000][00:02.700] 第一行 [00:50]\r\n[offset:-25]\r\n[ti:Test]\r\n" +
        "[0:70][00:01.500] lyric\n  Untimed\n[1439:59.500] End\n"
    check(shiftEditorStamps(before, -500) == shifted)
    check(Lrc.parse(shifted).second == -25)
    check(Lrc.parse(shifted).first.map { it.t } == listOf(0.0, 1.5, 2.7, 86399.5))
    check(shiftEditorStamps("[00:59.950] next minute", 100) == "[01:00.050] next minute")
    check(shiftEditorStamps("[1440:00.000] End", 500) == "[1440:00.000] End")
    check(shiftEditorStamps("   \nplain\n\n[ar:Name]", 500) == "   \nplain\n\n[ar:Name]")

    val history = EditorHistory(2)
    val a = EditorSnapshot("a", 1)
    val b = EditorSnapshot("ab", 2)
    val c = EditorSnapshot("abc", 3)
    val d = EditorSnapshot("abcd", 4)
    check(!history.canUndo && !history.canRedo)
    history.record(a); history.record(b); history.record(c)
    check(history.undo(d) == c)
    check(history.undo(c) == b && !history.canUndo)
    check(history.redo(b) == c)
    history.record(c)
    check(!history.canRedo)
    history.clear()
    check(history.undo(a) == null && history.redo(a) == null)
    val metadata = "\uFEFF[ti:Example]\r\n[offset:0]\r\n  [00:03.000] Lyrics"
    check(firstEditableLyric(metadata) == metadata.indexOf("[00:03"))
    check(firstEditableLyric("[ti:Example]") == 12)
    check(timestampEdit(metadata, 0, "[00:05.000]") == null)
    val exact = exactEditorStamp("0:02.25")!!
    val file = "[00:01.000] first\nsecond"
    val edit = timestampEdit(file, file.length, exact)!!
    check(file.replaceRange(edit.start, edit.end, edit.replacement) == "[00:01.000] first\n[00:02.250] second")
    println("Android editor: exact time, shift, metadata, Rust parsing, undo/redo, and inserted stamp passed.")
}
