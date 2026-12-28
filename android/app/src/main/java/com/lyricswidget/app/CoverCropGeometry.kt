package com.lyricswidget.app

import kotlin.math.min

/** Square crop in source pixels, independent of device density or viewport size. */
internal data class CoverCropBounds(val left: Float, val top: Float, val edge: Float)

internal class CoverCropGeometry(private val width: Int, private val height: Int) {
    init { require(width > 0 && height > 0) }
    var zoom: Float = 1f
        private set
    private var centerX = width * 0.5f
    private var centerY = height * 0.5f
    private val side get() = min(width, height).toFloat() / zoom

    fun reset() {
        zoom = 1f
        centerX = width * 0.5f
        centerY = height * 0.5f
    }

    fun setZoom(value: Float, focusX: Float = 0.5f, focusY: Float = 0.5f) {
        if (!value.isFinite() || !focusX.isFinite() || !focusY.isFinite()) return
        val x = focusX.coerceIn(0f, 1f) - 0.5f
        val y = focusY.coerceIn(0f, 1f) - 0.5f
        val oldSide = side
        zoom = value.coerceIn(1f, MAX_ZOOM)
        centerX += x * (oldSide - side)
        centerY += y * (oldSide - side)
        clamp()
    }

    fun panBy(deltaX: Float, deltaY: Float) {
        if (!deltaX.isFinite() || !deltaY.isFinite()) return
        centerX -= deltaX.coerceIn(-2f, 2f) * side
        centerY -= deltaY.coerceIn(-2f, 2f) * side
        clamp()
    }

    fun bounds(): CoverCropBounds = CoverCropBounds(centerX - side / 2f, centerY - side / 2f, side)

    private fun clamp() {
        val radius = side * 0.5f
        centerX = centerX.coerceIn(radius, width - radius)
        centerY = centerY.coerceIn(radius, height - radius)
    }

    companion object { const val MAX_ZOOM = 6f }
}
