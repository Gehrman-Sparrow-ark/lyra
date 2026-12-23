package com.lyricswidget.app

fun main() {
    val selected = linkedSetOf("a")
    val shown = setOf("a", "b", "c")
    toggleAllSelected(shown, selected)
    check(selected == shown)
    toggleAllSelected(shown, selected)
    check(selected.isEmpty())
    toggleAllSelected(shown, selected)
    check(selected == shown)
    toggleAllSelected(setOf("a", "b"), selected)
    check(selected == setOf("c"))
    toggleAllSelected(emptySet(), selected)
    check(selected == setOf("c"))
    println("Select All and Deselect All passed for partial, full, filtered and empty selections.")
}
