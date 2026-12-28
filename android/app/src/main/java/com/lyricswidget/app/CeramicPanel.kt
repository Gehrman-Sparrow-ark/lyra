package com.lyricswidget.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils
import kotlin.math.min

/** Layered ceramic edge and glaze. Draws with cached gradients, no blur layers or bitmap assets. */
internal class CeramicPanel(
    private val fill: Int,
    private val rounding: Float,
    private val density: Float,
    private val recessed: Boolean,
    private val transparency: Float
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val face = RectF()
    private val edge = RectF()
    private var glaze: Shader? = null
    private var lip: Shader? = null
    private var radius = 0f
    private var drawableAlpha = 255

    override fun onBoundsChange(bounds: Rect) {
        if (bounds.isEmpty) return
        edge.set(bounds)
        val inset = min(density * if (recessed) 2.1f else 1.55f, min(edge.width(), edge.height()) / 6f)
        face.set(edge)
        face.inset(inset, inset)
        radius = min(rounding, min(edge.width(), edge.height()) / 2f)
        val light = ColorUtils.calculateLuminance(fill) > 0.4
        val flash = ColorUtils.blendARGB(fill, Color.WHITE, if (light) 0.90f else 0.20f)
        val shade = ColorUtils.blendARGB(fill, 0xff233738.toInt(), if (light) 0.23f else 0.72f)
        val top = ColorUtils.blendARGB(fill, Color.WHITE, if (light) 0.56f else 0.10f)
        val bottom = ColorUtils.blendARGB(fill, 0xff304445.toInt(), if (light) 0.075f else 0.35f)

        lip = LinearGradient(edge.left, edge.top, edge.right, edge.bottom,
            if (recessed) intArrayOf(shade, fill, flash) else intArrayOf(flash, fill, shade),
            floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
        glaze = LinearGradient(face.left, face.top, face.right, face.bottom,
            if (recessed) intArrayOf(bottom, fill, top) else intArrayOf(top, fill, bottom),
            floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        paint.alpha = (drawableAlpha * transparency.coerceIn(0f, 1f)).toInt()
        paint.shader = lip
        canvas.drawRoundRect(edge, radius, radius, paint)
        paint.shader = glaze
        val inside = (radius - (face.left - edge.left)).coerceAtLeast(0f)
        canvas.drawRoundRect(face, inside, inside, paint)
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, radius)
        outline.alpha = drawableAlpha / 255f * transparency
    }

    override fun setAlpha(alpha: Int) { drawableAlpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Android drawable contract")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal fun applyCeramicMaterial(context: android.content.Context, defaultMint: Boolean) {
    context.theme.applyStyle(R.style.LyraCeramicMaterial, true)
    if (defaultMint) context.theme.applyStyle(R.style.LyraCeramicMint, true)
}
