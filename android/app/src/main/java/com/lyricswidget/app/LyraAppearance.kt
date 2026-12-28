package com.lyricswidget.app

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils

/** Layout and texture only. Widget colours and app accent still come from their original preferences. */
internal enum class LyraAppearance(val id: String, val title: String, val description: String) {
    CLASSIC("classic", "Classic", "The familiar rounded Lyra."),
    BOTANICAL("botanical", "Botanical Gloss", "Soft highlights and layered translucent surfaces."),
    CHROME("chrome", "Chrome", "Dimensional bevels and raised metal-style controls."),
    INK("ink", "Ink", "Paper-like surfaces, ink outlines and serif headings."),
    FUTURE("future", "Futuristic / System OS", "Angular cards, outlined controls and instrument-style headings."),
    GLASS("glass", "Liquid Glass", "Glossy transparent cards, highlights and rounded icons."),
    WORKFLOWS("workflows", "Workflows", "Quiet dashboard panels and compact sidebar-style icons."),
    WALLPAPER("wallpaper", "Wallpaper Overlay", "The phone wallpaper shows behind translucent panels and controls."),
    CERAMIC("ceramic", "Ceramic Mint", "Soft raised ceramic, recessed wells and an airy floating dock.");

    fun radius(base: Int): Int = when (this) {
        CLASSIC -> base
        BOTANICAL -> base.coerceAtMost(34)
        CHROME -> base * 7 / 10
        INK -> (base / 8).coerceAtLeast(if (base == 0) 0 else 1)
        FUTURE -> (base / 4).coerceAtLeast(if (base == 0) 0 else 2)
        GLASS -> (base * 1.35f).toInt().coerceAtMost(44)
        WORKFLOWS -> base * 4 / 10
        WALLPAPER -> base * 6 / 10
        CERAMIC -> if (base == 0) 0 else (base + 6).coerceAtMost(32)
    }

    fun surface(context: Context, fill: Int, ink: Int, radiusDp: Int, alpha: Float = 1f): GradientDrawable {
        val light = ColorUtils.calculateLuminance(fill) > 0.42
        fun tinted(weight: Float) = ColorUtils.blendARGB(fill, ink, weight)
        fun metal(weight: Float) = ColorUtils.blendARGB(fill, if (light) 0xff78818d.toInt() else 0xffc4cad5.toInt(), weight)
        fun pearl(weight: Float) = ColorUtils.blendARGB(fill, if (light) 0xffebf2ff.toInt() else 0xffbbcaff.toInt(), weight)
        val colors = when (this) {
            CLASSIC -> intArrayOf(fill.withAlpha(alpha), fill.withAlpha(alpha))
            BOTANICAL -> intArrayOf(tinted(0.19f).withAlpha(alpha * 0.94f), fill.withAlpha(alpha * 0.76f),
                tinted(0.10f).withAlpha(alpha * 0.94f))
            CHROME -> intArrayOf(metal(0.47f).withAlpha(alpha), metal(0.12f).withAlpha(alpha),
                fill.withAlpha(alpha), metal(0.28f).withAlpha(alpha), metal(0.10f).withAlpha(alpha))
            INK -> intArrayOf(tinted(0.065f).withAlpha(alpha), fill.withAlpha(alpha))
            FUTURE -> intArrayOf(tinted(0.18f).withAlpha(alpha), fill.withAlpha(alpha))
            GLASS -> intArrayOf(pearl(0.43f).withAlpha(alpha * 0.94f), fill.withAlpha(alpha * 0.62f),
                tinted(0.12f).withAlpha(alpha * 0.82f), pearl(0.30f).withAlpha(alpha * 0.94f))
            WORKFLOWS -> intArrayOf(tinted(0.045f).withAlpha(alpha), fill.withAlpha(alpha))
            CERAMIC -> intArrayOf(
                ColorUtils.blendARGB(fill, 0xffffffff.toInt(), if (light) 0.56f else 0.13f).withAlpha(alpha),
                fill.withAlpha(alpha),
                ColorUtils.blendARGB(fill, 0xff232b2e.toInt(), if (light) 0.09f else 0.28f).withAlpha(alpha))
            WALLPAPER -> intArrayOf(tinted(0.12f).withAlpha(alpha * 0.59f), fill.withAlpha(alpha * 0.79f))
        }
        val outline = when (this) {
            CLASSIC -> 0f
            BOTANICAL -> 0.33f
            CHROME -> 0.40f
            INK -> 0.55f
            FUTURE -> 0.62f
            GLASS -> 0.48f
            WORKFLOWS -> 0.20f
            WALLPAPER -> 0.28f
            CERAMIC -> if (light) 0.85f else 0.19f
        }
        val direction = when (this) {
            CHROME, GLASS -> GradientDrawable.Orientation.TOP_BOTTOM
            WORKFLOWS -> GradientDrawable.Orientation.LEFT_RIGHT
            else -> GradientDrawable.Orientation.TL_BR
        }
        return GradientDrawable(direction, colors).apply {
            val r = context.dp(radius(radiusDp)).toFloat()
            if (this@LyraAppearance == BOTANICAL && r > 0) {
                cornerRadii = floatArrayOf(r, r, r * 0.65f, r * 0.65f, r, r, r * 0.53f, r * 0.53f)
            } else cornerRadius = r
            val edge = if (this@LyraAppearance == CHROME) metal(0.85f)
                else if (this@LyraAppearance == GLASS) pearl(0.90f)
                else if (this@LyraAppearance == CERAMIC) 0xffffffff.toInt() else ink
            if (outline > 0) setStroke(context.dp(1), edge.withAlpha(outline * alpha))
        }
    }

    fun heading(): Typeface = Typeface.create(when (this) {
        FUTURE, INK -> "monospace"
        BOTANICAL -> "serif"
        CHROME -> "sans-serif-condensed"
        GLASS -> "sans-serif-light"
        WORKFLOWS, CERAMIC -> "sans-serif-medium"
        else -> "sans-serif"
    }, Typeface.BOLD)

    fun icon(context: Context, resource: Int): Drawable? =
        ContextCompat.getDrawable(context, when (this) {
            CLASSIC -> resource
            BOTANICAL -> botanicalIconResource(resource)
            CHROME -> chromeIconResource(resource)
            INK -> inkIconResource(resource)
            FUTURE -> futureIconResource(resource)
            GLASS -> glassIconResource(resource)
            WORKFLOWS -> workflowsIconResource(resource)
            WALLPAPER -> wallpaperIconResource(resource)
            CERAMIC -> ceramicIconResource(resource)
        })?.mutate()

    companion object {
        fun fromId(id: String): LyraAppearance = entries.firstOrNull { it.id == id } ?: CLASSIC
    }
}

internal val appAppearance get() = LyraAppearance.fromId(Prefs.appAppearance)
internal fun themedIcon(context: Context, resource: Int): Drawable? = appAppearance.icon(context, resource)
