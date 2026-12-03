package com.lyricswidget.app

fun main() {
    val cases = listOf(
        estimatePosition(25_000, 0, 100_000, true, 1.0) to 25.0,
        estimatePosition(25_000, 110_000, 100_000, true, 1.0) to 25.0,
        estimatePosition(25_000, 98_000, 100_000, true, 1.5) to 28.0,
        estimatePosition(25_000, 98_000, 100_000, false, 1.0) to 25.0,
        estimatePosition(0, 0, 100_000, true, 1.0) to 0.0
    )
    cases.forEach { (actual, expected) -> check(actual == expected) { "$actual != $expected" } }
    fun close(actual: Double?, expected: Double) {
        check(actual != null && kotlin.math.abs(actual - expected) < 0.000001) { "$actual != $expected" }
    }

    check(isYMusicPackage("io.ymusic.android"))
    check(isYMusicPackage("com.kapp.youtube.final"))
    check(!isYMusicPackage("com.spotify.music"))
    val ym = YMusicClock()
    check(ym.observe(-1, 0, 1000, true, false, 1.0) == null)
    close(ym.observe(20_000, 1000, 1000, true, false, 1.0), 20.0)
    close(ym.observe(20_000, 1000, 1500, true, false, 1.0), 20.5)
    close(ym.observe(20_000, 0, 2000, true, false, 1.0), 21.0)
    close(ym.observe(0, 0, 2500, true, false, 1.0), 21.5)
    close(ym.observe(0, 2500, 2600, false, true, 1.0), 21.6)
    close(ym.observe(0, 2500, 3000, false, true, 1.0), 21.6)
    // A later, time-stamped seek to zero is different from a missing/buffering position.
    close(ym.observe(0, 3000, 3000, true, false, 1.0), 0.0)
    close(ym.observe(71_000, 3500, 3500, true, false, 1.5), 71.0)
    close(ym.observe(120_000, 3300, 4000, true, false, 1.5), 71.75)
    close(ym.observe(71_000, 3500, 4500, true, false, 1.5), 72.5)
    // Media3 may publish a newer position without changing the millisecond stamp.
    close(ym.observe(31_000, 3500, 4500, true, false, 1.5), 32.5)
    close(ym.observe(72_750, 4700, 5000, false, false, 1.0), 72.75)
    close(ym.observe(-1, 0, 5500, false, false, 1.0), 72.75)
    ym.reset()
    check(ym.observe(-1, 0, 6000, false, false, 1.0) == null)
    close(ym.observe(0, 0, 6000, true, false, 1.0), 0.0)
    close(ym.observe(0, 0, 6500, true, false, 1.0), 0.5)
    close(ym.observe(0, 7000, 7000, true, false, 1.0), 1.0)
    close(ym.observe(0, 7500, 7500, true, false, 1.0), 1.5)

    close(lyricDurationTag("[length:1:02:03.4]"), 3723.4)
    close(lyricDurationTag("[length:210.5]"), 210.5)
    close(lyricDurationTag("[length:1::1]"), 0.0)
    close(lyricDurationTag("[01:59]last line"), 0.0)
    val exact = makeLyricSpeedEstimate(240.0, 200.0, 192.0)!!
    check(exact.percent == 125 && !exact.approximate && exact.canApply)
    val estimated = makeLyricSpeedEstimate(0.0, 144.0, 192.0)!!
    check(estimated.percent == 75 && estimated.approximate && estimated.canApply)
    check(makeLyricSpeedEstimate(400.0, 80.0, 100.0)?.canApply == false)
    check(makeLyricSpeedEstimate(240.0, 200.0, 0.0) == null)
    check(makeLyricSpeedEstimate(0.0, Double.NaN, 100.0) == null)
    close(lyricClock(16.0, 0.0, 125), 20.0)
    close(lyricClock(20.0, 0.15, 75), 15.1125)
    println("PASS: generic projection, YMusic startup/buffering/recovery/forward and zero seeks, lyric clock and ratio")
}
