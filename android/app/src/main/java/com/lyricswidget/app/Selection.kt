package com.lyricswidget.app

internal fun toggleAllSelected(visible: Set<String>, selected: MutableSet<String>) {
    if (selected.containsAll(visible)) selected.removeAll(visible)
    else selected.addAll(visible)
}
