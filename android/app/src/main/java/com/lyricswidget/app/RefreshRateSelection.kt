package com.lyricswidget.app

import kotlin.math.abs

internal object RefreshRateSelection {
    val choices = listOf(0, 60, 90, 120, 144)

    /** Match fractional rates (e.g. 59.94 Hz), without substituting another preset. */
    fun preferredRate(choice: Int, supported: List<Float>): Float {
        if (choice == 0 || choice !in choices) return 0f
        return supported.asSequence().filter { it.isFinite() && abs(it - choice) <= 0.75f }
            .minByOrNull { abs(it - choice) } ?: 0f
    }
}
