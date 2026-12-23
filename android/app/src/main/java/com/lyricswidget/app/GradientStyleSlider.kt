package com.lyricswidget.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import com.google.android.material.slider.LabelFormatter
import com.google.android.material.slider.Slider

/** Native Slider gestures, range and accessibility; only the track and thumb are redrawn. */
internal class GradientStyleSlider(context: Context, preset: String) : Slider(context) {
    private val stops = accentStops(context, preset)
    private val legacyGradient = preset == "gradient"
    private val surface = com.google.android.material.color.MaterialColors.getColor(context,
        com.google.android.material.R.attr.colorSurfaceContainer, 0xFF282345.toInt())
    private val rail = if (legacyGradient) 0xFF30294B.toInt()
        else androidx.core.graphics.ColorUtils.blendARGB(surface, stops[0], 0.22f)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbWidth = context.dp(15)
    private val thumbHeight = context.dp(32)
    private val look = appAppearance
    private val trackHalf = context.dp(if (look == LyraAppearance.WORKFLOWS || look == LyraAppearance.INK) 4 else 7).toFloat()
    private val trackRadius = context.dp(look.radius(7)).toFloat().coerceAtMost(trackHalf)
    private val track = RectF()

    init {
        val transparent = ColorStateList.valueOf(Color.TRANSPARENT)
        labelBehavior = LabelFormatter.LABEL_GONE
        trackTintList = transparent
        isTickVisible = false
        thumbRadius = thumbHeight / 2
        setCustomThumbDrawable(Handle(thumbWidth, thumbHeight, if (legacyGradient) 0xFF282345.toInt() else surface,
            if (legacyGradient) 0xFFF4F0FF.toInt() else stops[0], look))
        haloTintList = ColorStateList.valueOf(stops[0].withAlpha(0.22f))
    }

    override fun onDraw(canvas: Canvas) {
        val left = trackSidePadding.toFloat()
        val right = left + trackWidth
        val mid = height * 0.5f
        if (right > left && valueTo > valueFrom) {
            val span = ((value - valueFrom) / (valueTo - valueFrom)).coerceIn(0f, 1f)
            val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
            val start = if (rtl) right else left
            val end = start + (if (rtl) -1f else 1f) * (right - left) * span
            track.set(left, mid - trackHalf, right, mid + trackHalf)
            trackPaint.shader = null
            trackPaint.color = rail.withAlpha(if (isEnabled) 0.83f else 0.53f)
            canvas.drawRoundRect(track, trackRadius, trackRadius, trackPaint)
            if (start != end) {
                trackPaint.color = Color.WHITE
                trackPaint.alpha = if (isEnabled) 255 else 110
                trackPaint.shader = LinearGradient(start, mid, end, mid,
                    stops[0], stops[1], Shader.TileMode.CLAMP)
                track.set(minOf(start, end), mid - trackHalf, maxOf(start, end), mid + trackHalf)
                canvas.drawRoundRect(track, trackRadius, trackRadius, trackPaint)
                trackPaint.shader = null
            }
        }
        super.onDraw(canvas)
    }

    private class Handle(private val w: Int, private val h: Int, private val fill: Int, private val edge: Int,
        private val style: LyraAppearance) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val body = RectF()
        private var opacity = 255
        override fun getIntrinsicWidth(): Int = w
        override fun getIntrinsicHeight(): Int = h
        // Material 1.12 clones a custom thumb through its ConstantState.
        override fun getConstantState(): ConstantState = object : ConstantState() {
            override fun newDrawable(): Drawable = Handle(w, h, fill, edge, style)
            override fun getChangingConfigurations(): Int = 0
        }
        override fun draw(canvas: Canvas) {
            if (bounds.isEmpty) return
            val stroke = (bounds.width() * 0.085f).coerceAtLeast(1f)
            body.set(bounds)
            body.inset(stroke / 2, stroke / 2)
            val radius = body.width() * when (style) {
                LyraAppearance.FUTURE, LyraAppearance.INK -> 0.10f
                LyraAppearance.WORKFLOWS -> 0.22f
                else -> 0.5f
            }
            paint.style = Paint.Style.FILL
            paint.color = fill
            paint.alpha = opacity
            if (style in setOf(LyraAppearance.GLASS, LyraAppearance.BOTANICAL, LyraAppearance.CHROME))
                paint.shader = LinearGradient(body.left, body.top, body.right, body.bottom,
                    androidx.core.graphics.ColorUtils.blendARGB(fill, edge, 0.28f), fill, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(body, radius, radius, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke
            paint.color = edge
            paint.alpha = opacity
            canvas.drawRoundRect(body, radius, radius, paint)
        }
        override fun setAlpha(alpha: Int) { opacity = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
        @Suppress("DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
