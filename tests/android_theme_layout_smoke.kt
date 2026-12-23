package com.lyricswidget.app

fun main() {
    val expected = mapOf(
        LyraAppearance.CLASSIC to listOf(2, 2, 1),
        LyraAppearance.BOTANICAL to listOf(1, 2, 2),
        LyraAppearance.CHROME to listOf(2, 1, 2),
        LyraAppearance.INK to listOf(1, 1, 1, 1, 1),
        LyraAppearance.FUTURE to listOf(1, 2, 2),
        LyraAppearance.GLASS to listOf(2, 2, 1),
        LyraAppearance.WORKFLOWS to listOf(1, 1, 1, 1, 1),
        LyraAppearance.WALLPAPER to listOf(2, 2, 1)
    )
    check(LyraAppearance.entries.size == expected.size)
    check(LyraAppearance.entries.map { it.layout().dock }.toSet().size == expected.size)
    expected.forEach { (theme, widths) ->
        val layout = theme.layout()
        check(layout.rows(5).map { it.count() } == widths)
        for (length in 0..12) {
            check(layout.rows(length).flatten() == (0 until length).toList())
            check(layout.rows(length).all { it.count() in 1..2 })
        }
        check(layout.side >= 10 && layout.toolbar >= 48 && layout.tileHeight >= 48)
    }
    check(LyraAppearance.WORKFLOWS.layout().dock == ThemeDock.RAIL)
    check(LyraAppearance.GLASS.layout().dock == ThemeDock.CAPSULE)
    check(LyraAppearance.BOTANICAL.layout().tile(1) == ThemeTile.FEATURE)
    check(LyraAppearance.INK.layout().tile(1) == ThemeTile.ROW)
    check(LyraAppearance.CLASSIC.layout().tile(1) == ThemeTile.VERTICAL)
    println("PASS: distinct docks and card arrangements retain every destination and settings tile")
}
