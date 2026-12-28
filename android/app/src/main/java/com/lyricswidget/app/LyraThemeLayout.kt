package com.lyricswidget.app

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils
import kotlin.math.min

/** Theme chrome changes layout and materials; it never changes the selected palette or functions. */
internal enum class ThemeDock { STOCK, GARDEN, BEVEL, LEDGER, CONSOLE, CAPSULE, RAIL, SHEET, FLOAT }
internal enum class ThemeTile { VERTICAL, FEATURE, ROW }

internal data class ThemeLayout(
    val dock: ThemeDock,
    val side: Int,
    val space: Int,
    val toolbar: Int,
    val titleSp: Float,
    val tileHeight: Int
) {
    fun rows(size: Int): List<IntRange> {
        val pattern = when (dock) {
            ThemeDock.STOCK, ThemeDock.SHEET, ThemeDock.FLOAT -> intArrayOf(2)
            ThemeDock.GARDEN, ThemeDock.CONSOLE -> intArrayOf(1, 2, 2)
            ThemeDock.BEVEL -> intArrayOf(2, 1, 2)
            ThemeDock.CAPSULE -> intArrayOf(2, 2, 1)
            ThemeDock.LEDGER, ThemeDock.RAIL -> intArrayOf(1)
        }
        return buildList {
            var start = 0
            var index = 0
            while (start < size) {
                val end = min(size, start + pattern[index++ % pattern.size])
                add(start until end)
                start = end
            }
        }
    }

    fun tile(width: Int): ThemeTile = when {
        dock == ThemeDock.RAIL || dock == ThemeDock.LEDGER -> ThemeTile.ROW
        width == 1 && dock in setOf(ThemeDock.GARDEN, ThemeDock.BEVEL, ThemeDock.CONSOLE, ThemeDock.CAPSULE) ->
            ThemeTile.FEATURE
        else -> ThemeTile.VERTICAL
    }
}

internal fun LyraAppearance.layout() = when (this) {
    LyraAppearance.CLASSIC -> ThemeLayout(ThemeDock.STOCK, 16, 9, 60, 24f, 106)
    LyraAppearance.BOTANICAL -> ThemeLayout(ThemeDock.GARDEN, 17, 10, 76, 29f, 110)
    LyraAppearance.CHROME -> ThemeLayout(ThemeDock.BEVEL, 16, 12, 72, 30f, 106)
    LyraAppearance.INK -> ThemeLayout(ThemeDock.LEDGER, 18, 3, 76, 30f, 64)
    LyraAppearance.FUTURE -> ThemeLayout(ThemeDock.CONSOLE, 10, 8, 69, 27f, 90)
    LyraAppearance.GLASS -> ThemeLayout(ThemeDock.CAPSULE, 16, 12, 78, 30f, 116)
    LyraAppearance.WORKFLOWS -> ThemeLayout(ThemeDock.RAIL, 12, 5, 62, 25f, 58)
    LyraAppearance.WALLPAPER -> ThemeLayout(ThemeDock.SHEET, 13, 8, 64, 24f, 88)
    LyraAppearance.CERAMIC -> ThemeLayout(ThemeDock.FLOAT, 18, 12, 72, 31f, 106)
}

/** Painted once per drawable bounds. No bitmap assets, runtime blur, or continuous invalidation. */
internal class ThemeCanvas(
    private val appearance: LyraAppearance,
    private val base: Int,
    private val secondary: Int,
    private val accent: Int,
    private val ink: Int,
    private val density: Float
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var fieldGradient: LinearGradient? = null
    private var gleam: RadialGradient? = null
    private var opacity = 255

    override fun onBoundsChange(bounds: Rect) {
        val w = bounds.width().toFloat().coerceAtLeast(1f)
        val h = bounds.height().toFloat().coerceAtLeast(1f)
        val tint = when (appearance) {
            LyraAppearance.CERAMIC -> 0f
            LyraAppearance.BOTANICAL -> 0.22f
            LyraAppearance.FUTURE, LyraAppearance.GLASS -> 0.13f
            else -> 0.04f
        }
        fieldGradient = LinearGradient(0f, 0f, w, h, intArrayOf(
            ColorUtils.blendARGB(base, accent, tint), base, secondary
        ), null, Shader.TileMode.CLAMP)
        gleam = RadialGradient(w * 0.77f, h * 0.18f, w * 0.78f, intArrayOf(
            (if (appearance == LyraAppearance.CERAMIC) 0xffffffff.toInt() else accent)
                .withAlpha(when (appearance) {
                    LyraAppearance.GLASS -> 0.24f
                    LyraAppearance.CERAMIC -> if (ColorUtils.calculateLuminance(base) > 0.4) 0.42f else 0.04f
                    else -> 0.12f
                }),
            (if (appearance == LyraAppearance.CERAMIC) 0xffffffff.toInt() else accent).withAlpha(0f)
        ), null, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0 || h <= 0) return
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        paint.style = Paint.Style.FILL
        paint.shader = fieldGradient
        paint.alpha = opacity
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        when (appearance) {
            LyraAppearance.BOTANICAL -> {
                paint.shader = gleam
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
                for (n in 0..3) {
                    val x = w * (0.75f + n * 0.12f)
                    val y = h * (0.36f - n * 0.075f)
                    path.reset()
                    path.moveTo(w * 0.20f, h * 0.63f)
                    path.cubicTo(x - w * 0.36f, y, x - w * 0.20f, y - h * 0.20f, x, y)
                    path.cubicTo(x - w * 0.015f, y + h * 0.35f, w * 0.51f, h * 0.78f, w * 0.20f, h * 0.63f)
                    paint.color = accent.withAlpha(0.045f + n * 0.011f)
                    canvas.drawPath(path, paint)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = density
                    paint.color = ink.withAlpha(0.065f)
                    canvas.drawPath(path, paint)
                    paint.style = Paint.Style.FILL
                }
            }
            LyraAppearance.CHROME -> {
                val sheen = when {
                    ColorUtils.calculateLuminance(base) < 0.3 -> 0xffe5e8ef.toInt()
                    else -> 0xff6f7684.toInt()
                }
                paint.shader = LinearGradient(0f, 0f, w, h, intArrayOf(
                    sheen.withAlpha(0f), sheen.withAlpha(0.14f), sheen.withAlpha(0.02f),
                    sheen.withAlpha(0.13f), sheen.withAlpha(0f)
                ), floatArrayOf(0f, 0.20f, 0.38f, 0.67f, 1f), Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
            }
            LyraAppearance.INK, LyraAppearance.FUTURE -> {
                val instrument = appearance == LyraAppearance.FUTURE
                val step = (if (instrument) 18 else 29) * density
                paint.strokeWidth = density * 0.65f
                paint.color = ink.withAlpha(if (instrument) 0.115f else 0.045f)
                var y = step
                while (y < h) { canvas.drawLine(0f, y, w, y, paint); y += step }
                if (instrument) {
                    var x = step
                    while (x < w) { canvas.drawLine(x, 0f, x, h, paint); x += step }
                } else {
                    // An understated pixel skyline, drawn behind content like the reference's game view.
                    for (n in 0..12) {
                        val bw = w / 13f
                        val bh = ((n * 7 % 11) + 3) * 4f * density
                        paint.color = ink.withAlpha(if (n % 2 == 0) 0.07f else 0.10f)
                        canvas.drawRect(n * bw, h - bh, n * bw + bw - density, h, paint)
                    }
                }
            }
            LyraAppearance.GLASS -> {
                paint.shader = gleam
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
                paint.style = Paint.Style.STROKE
                for (n in 0..2) {
                    paint.strokeWidth = (1 + n) * density
                    paint.color = ink.withAlpha(0.095f - n * 0.018f)
                    canvas.drawOval(RectF(w * (0.47f - n * 0.14f), -h * 0.13f,
                        w * (1.43f + n * 0.13f), h * (0.43f + n * 0.13f)), paint)
                }
            }
            LyraAppearance.CERAMIC -> {
                paint.shader = gleam
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
            }
            else -> Unit
        }
        paint.style = Paint.Style.FILL
        paint.shader = null
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { opacity = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Android drawable contract")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Clipped upper-right/lower-left corners and inset instrumentation lines. */
internal class ConsolePanel(private val fill: Int, private val edge: Int, private val size: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    override fun onBoundsChange(b: Rect) {
        val l = b.left + 1f
        val t = b.top + 1f
        val r = b.right - 1f
        val y = b.bottom - 1f
        val s = size.coerceAtMost(min(b.width(), b.height()) * 0.35f)
        shape.reset()
        shape.moveTo(l, t); shape.lineTo(r - s, t); shape.lineTo(r, t + s)
        shape.lineTo(r, y); shape.lineTo(l + s, y); shape.lineTo(l, y - s); shape.close()
    }
    override fun draw(canvas: Canvas) {
        paint.color = fill
        paint.style = Paint.Style.FILL
        canvas.drawPath(shape, paint)
        paint.color = edge
        paint.strokeWidth = size / 8f
        paint.style = Paint.Style.STROKE
        canvas.drawPath(shape, paint)
    }
    override fun getOutline(outline: Outline) { outline.setRect(bounds) }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Android drawable contract")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
