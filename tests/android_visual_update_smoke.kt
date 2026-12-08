package com.lyricswidget.app

import java.io.File

fun main(args: Array<String>) {
    for (r in 0..2) for (center in listOf(28, 40, 56)) {
        val side = center * 7 / 10
        val height = 4 + center + r * side * 2 + 2
        val tops = (-r..r).map { LyricWaveMotion.rowTop(it.toFloat(), 4, r, center, side) }
        check(tops.zipWithNext().all { (a, b) -> a < b })
        for ((i, top) in tops.withIndex()) {
            val rendered = if (i == r) center else side
            val y = top + center / 2f
            check(y - rendered / 2f >= 0 && y + rendered / 2f <= height)
        }
    }
    val solid = IntArray(180) { 0xff445566.toInt() }
    check(blurWallpaperPixels(solid, 12, 15, 4).contentEquals(solid))
    val impulse = IntArray(225) { 0xff000000.toInt() }.apply { this[112] = -1 }
    val blurred = blurWallpaperPixels(impulse, 15, 15, 2)
    check((blurred[112] and 255) in 1..254)
    check((blurred[111] and 255) > 0 && blurred[111] == blurred[113])
    check(impulse[112] == -1)
    check(blurWallpaperPixels(intArrayOf(-1), 1, 1, 14).single() == -1)
    check(runCatching { blurWallpaperPixels(impulse, Int.MAX_VALUE, Int.MAX_VALUE, 2) }.isFailure)
    val feed = """
        <feed>
        <id>tag:github.com,2008:Repository/1466455542/android-v1.1.0</id>
        <id>tag:github.com,2008:Repository/1466455542/android-v1.0.5</id>
        <id>tag:github.com,2008:Repository/1466455542/android-v1.2.0-beta</id>
        <id>tag:github.com,2008:Repository/1466455542/android-latest</id>
        <id>tag:github.com,2008:Repository/1466455542/android-v1.1.2</id>
        </feed>
    """.trimIndent()
    val tags = AndroidReleaseTags.feedTags(feed)
    check(AndroidReleaseTags.newer(tags, "1.0.5") == listOf("android-v1.1.2", "android-v1.1.0"))
    check(AndroidReleaseTags.newer(tags, "1.1.0-test3") == listOf("android-v1.1.2"))
    check(AndroidReleaseTags.newer(tags, "1.1.2").isEmpty())
    check(runCatching { AndroidReleaseTags.feedTags("<html>403</html>") }.isFailure)
    if (args.isNotEmpty()) {
        val live = AndroidReleaseTags.feedTags(File(args[0]).readText())
        check("android-v1.0.5" in live)
        check(AndroidReleaseTags.newer(live, "1.1.0-test3").isEmpty())
    }
    println("Lyric row geometry, software wallpaper blur, and Android release feed checks passed.")
}
