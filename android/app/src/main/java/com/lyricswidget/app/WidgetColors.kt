package com.lyricswidget.app

import android.graphics.Bitmap
import android.graphics.Color

internal data class WidgetColors(val background: Int, val ink: Int)

/** Return the cover shade and text contrast, falling back to the user's manual colors. */
internal fun widgetColors(art: Bitmap?): WidgetColors {
    val cover = if (Prefs.coverColors && art != null) coverShade(art) else null
    val base = cover ?: parseColorOr(Prefs.bg, Color.BLACK)
    val ink = when {
        Prefs.line.isNotEmpty() -> parseColorOr(Prefs.line, Color.WHITE)
        cover != null -> Color.WHITE
        luminance(base) > 0.6 -> 0xFF1B1410.toInt()
        else -> Color.WHITE
    }
    return WidgetColors(base, ink)
}

/** Sample small color clusters rather than averaging unrelated hues into grey. */
private fun coverShade(art: Bitmap): Int? {
    if (art.isRecycled || art.width == 0 || art.height == 0) return null
    val sample = runCatching { Bitmap.createScaledBitmap(art, 20, 20, true) }.getOrNull() ?: return null
    val readable = if (sample.config == Bitmap.Config.HARDWARE) {
        runCatching { sample.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
    } else sample
    try {
        if (readable == null) return null
        return runCatching {
            val pixels = IntArray(400)
            readable.getPixels(pixels, 0, 20, 0, 0, 20, 20)
            // Neutral shades have four brightness groups; color shades each span 30° of hue.
            val weight = FloatArray(16)
            val red = FloatArray(16)
            val green = FloatArray(16)
            val blue = FloatArray(16)
            val hsv = FloatArray(3)
            for (pixel in pixels) {
                if (Color.alpha(pixel) < 128) continue
                Color.colorToHSV(pixel, hsv)
                val vivid = hsv[1] >= 0.18f && hsv[2] >= 0.13f
                val index = if (vivid) ((hsv[0] + 15f) / 30f).toInt() % 12
                            else 12 + (hsv[2] * 4).toInt().coerceAtMost(3)
                val w = if (vivid) 1f + hsv[1] else 1f
                weight[index] += w
                red[index] += Color.red(pixel) * w
                green[index] += Color.green(pixel) * w
                blue[index] += Color.blue(pixel) * w
            }
            val i = weight.indices.maxByOrNull { weight[it] } ?: return@runCatching null
            if (weight[i] == 0f) return@runCatching null
            Color.RGBToHSV((red[i] / weight[i]).toInt(), (green[i] / weight[i]).toInt(), (blue[i] / weight[i]).toInt(), hsv)
            // Keep the cover's hue while guaranteeing a readable white foreground on the solid card.
            hsv[1] = hsv[1].coerceAtMost(0.83f)
            hsv[2] = (0.16f + hsv[2] * 0.25f).coerceIn(0.16f, 0.41f)
            Color.HSVToColor(hsv)
        }.getOrNull()
    } finally {
        if (readable != null && readable !== sample && readable !== art) readable.recycle()
        if (sample !== art) sample.recycle()
    }
}
