package com.lyricswidget.app

fun main() {
    val tap = FreeAreaTap(timeoutMs = 300, slop = 40)
    check(!tap.onTap(0, 60, 50f, 50f))
    check(tap.onTap(110, 172, 58f, 45f))
    check(!tap.onTap(190, 240, 50f, 50f)) // Third tap cannot open a second time.
    check(!tap.onTap(541, 600, 50f, 50f)) // Too late.
    check(!tap.onTap(620, 671, 100f, 100f)) // Different free space.
    check(!tap.onTap(710, 1030, 100f, 100f)) // Held longer than a tap.
    check(!tap.onTap(1080, 1130, 100f, 100f))
    tap.reset() // Drag, cancel, multi-touch, or child control breaks the sequence.
    check(!tap.onTap(1200, 1250, 100f, 100f))
    check(tap.onTap(1320, 1360, 100f, 100f))
    println("Android free-area tap smoke test passed")
}
