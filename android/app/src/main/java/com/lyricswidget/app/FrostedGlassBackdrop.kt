package com.lyricswidget.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils

/**
 * A soft frost backdrop on phones where Android disables cross-window blur.
 * No wallpaper pixels are read or copied. A user-selected blurred photo, if
 * present, draws on top and takes precedence over this built-in background.
 */
internal class FrostedGlassBackdrop(
    private val surface: Int,
    private val accent: Int,
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private var bands: List<Shader> = emptyList()
    private var overallAlpha = 255

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) {
            bands = emptyList()
            return
        }
        val length = maxOf(w, h)
        val x = bounds.left.toFloat()
        val y = bounds.top.toFloat()
        fun mist(cx: Float, cy: Float, radius: Float, tint: Int, opacity: Int): Shader =
            RadialGradient(
                x + w * cx, y + h * cy, maxOf(1f, length * radius),
                intArrayOf(
                    ColorUtils.setAlphaComponent(tint, opacity),
                    ColorUtils.setAlphaComponent(tint, opacity / 3),
                    ColorUtils.setAlphaComponent(tint, 0),
                ),
                floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP
            )
        bands = listOf(
            mist(0.12f, 0.08f, 0.66f, accent, 145),
            mist(0.94f, 0.37f, 0.54f, Color.rgb(133, 117, 224), 94),
            mist(0.27f, 0.95f, 0.52f, Color.rgb(111, 196, 205), 98),
        )
    }

    override fun draw(canvas: Canvas) {
        fill.shader = null
        fill.color = surface
        fill.alpha = overallAlpha
        canvas.drawRect(bounds, fill)
        for (mist in bands) {
            fill.shader = mist
            fill.alpha = overallAlpha
            canvas.drawRect(bounds, fill)
        }
        fill.shader = null
    }

    override fun setAlpha(alpha: Int) {
        overallAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fill.colorFilter = colorFilter
        invalidateSelf()
    }

    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
