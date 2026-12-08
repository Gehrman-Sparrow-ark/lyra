package com.lyricswidget.app

fun main() {
    val match = RefreshRateSelection::preferredRate
    val modes = listOf(59.94f, 90f, 119.88f, 144f)
    check(RefreshRateSelection.choices == listOf(0, 60, 90, 120, 144))
    check(match(0, modes) == 0f)
    check(match(60, modes) == 59.94f)
    check(match(90, modes) == 90f)
    check(match(120, modes) == 119.88f)
    check(match(144, modes) == 144f)
    check(match(144, listOf(60f, 120f)) == 0f)
    check(match(120, emptyList()) == 0f)
    check(match(90, listOf(Float.NaN, Float.POSITIVE_INFINITY, 60f)) == 0f)
    check(match(60, listOf(59.94f, 60f)) == 60f)
    check(match(75, listOf(75f, 90f)) == 0f)
    println("11 refresh-rate selection checks passed.")
}
