package com.lyricswidget.app

/** Only two short, nearby taps, with no intervening drag, cancel or control tap, count. */
internal class FreeAreaTap(private val timeoutMs: Int, private val slop: Int) {
    private var waitingForSecondTap = false
    private var firstUp = 0L
    private var firstX = 0f
    private var firstY = 0f

    fun reset() { waitingForSecondTap = false }

    fun onTap(down: Long, up: Long, x: Float, y: Float): Boolean {
        if (up - down !in 0L..timeoutMs.toLong()) {
            reset()
            return false
        }
        val elapsed = down - firstUp
        val dx = x - firstX
        val dy = y - firstY
        if (waitingForSecondTap && elapsed in 0L..timeoutMs.toLong() && dx * dx + dy * dy <= slop.toFloat() * slop) {
            reset()
            return true
        }
        waitingForSecondTap = true
        firstUp = up
        firstX = x
        firstY = y
        return false
    }
}
