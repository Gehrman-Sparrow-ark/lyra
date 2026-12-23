package com.lyricswidget.app

/** Coordinates in a single display space, independent of WindowManager. */
internal data class OverlayRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun contains(x: Float, y: Float): Boolean = width > 0 && height > 0 &&
        x >= left && x < right && y >= top && y < bottom

    fun intersection(other: OverlayRect): OverlayRect? = OverlayRect(
        maxOf(left, other.left), maxOf(top, other.top),
        minOf(right, other.right), minOf(bottom, other.bottom)
    ).takeIf { it.width > 0 && it.height > 0 }
}

internal data class OverlayInsets(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** Display-space insets only. A small overlay's *window* frame is not usable display bounds. */
internal fun safeOverlayDisplay(display: OverlayRect, bars: OverlayInsets, imeBottom: Int): OverlayRect =
    OverlayRect(display.left + bars.left.coerceAtLeast(0), display.top + bars.top.coerceAtLeast(0),
        display.right - bars.right.coerceAtLeast(0), display.bottom - maxOf(0, bars.bottom, imeBottom))

internal fun overlayBinBounds(safe: OverlayRect, width: Int, height: Int, bottomGap: Int,
    minimumWidth: Int = width, minimumHeight: Int = height): OverlayRect? {
    if (minimumWidth <= 0 || minimumHeight <= 0 || bottomGap < 0) return null
    val usableWidth = minOf(width, safe.width)
    val usableHeight = minOf(height, safe.height - bottomGap)
    if (usableWidth < minimumWidth || usableHeight < minimumHeight) return null
    val left = safe.left + (safe.width - usableWidth) / 2
    val bottom = safe.bottom - bottomGap
    return OverlayRect(left, bottom - usableHeight, left + usableWidth, bottom)
}

internal fun crossedOverlaySlop(dx: Float, dy: Float, slop: Int): Boolean =
    dx.isFinite() && dy.isFinite() && slop >= 0 &&
        dx * dx + dy * dy > slop.toFloat() * slop

internal enum class OverlayDropResult { IGNORE, MOVE, DISMISS }

/** Release is the only path to dismiss. A cancel can never become a later drop. */
internal class OverlayDropSession {
    var active = false
        private set
    var hovered = false
        private set

    fun start() { active = true; hovered = false }

    fun update(x: Float, y: Float, visibleTarget: OverlayRect?) {
        hovered = active && visibleTarget?.contains(x, y) == true
    }

    fun release(x: Float, y: Float, visibleTarget: OverlayRect?): OverlayDropResult {
        if (!active) return OverlayDropResult.IGNORE
        val result = if (visibleTarget?.contains(x, y) == true) OverlayDropResult.DISMISS else OverlayDropResult.MOVE
        cancel()
        return result
    }

    fun cancel(): Boolean {
        val wasActive = active
        active = false
        hovered = false
        return wasActive
    }
}
