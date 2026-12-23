package com.lyricswidget.app

import android.content.Context
import android.graphics.drawable.GradientDrawable
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors

internal data class LyraColorPreset(val id: String, val label: String, val style: Int)

internal val lyraColors = listOf(
    LyraColorPreset("gradient", "Gradient", R.style.AppAccent_Gradient),
    LyraColorPreset("chrome", "Chrome", R.style.AppAccent_Chrome),
    LyraColorPreset("ink", "Ink", R.style.AppAccent_Ink),
    LyraColorPreset("system_os", "System OS", R.style.AppAccent_SystemOs),
    LyraColorPreset("liquid_glass", "Iridescent", R.style.AppAccent_LiquidGlass),
    LyraColorPreset("workflows", "Graphite", R.style.AppAccent_Workflows),
    LyraColorPreset("wallpaper", "System colours", 0),
    LyraColorPreset("classic", "Classic", 0),
    LyraColorPreset("ocean", "Ocean", R.style.AppAccent_Ocean),
    LyraColorPreset("forest", "Forest", R.style.AppAccent_Forest),
    LyraColorPreset("lavender", "Lavender", R.style.AppAccent_Lavender)
)
internal fun lyraColor(id: String) = lyraColors.firstOrNull { it.id == id } ?: lyraColors.first()

internal fun accentStops(context: Context, id: String): IntArray {
    if (id == "gradient") return intArrayOf(0xFF00E6A1.toInt(), 0xFF3158FA.toInt())
    val primary = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0xFF626A83.toInt())
    val surface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, 0xFF202020.toInt())
    val secondary = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSecondary, primary)
    return intArrayOf(primary, if (lyraColor(id).style != 0 && id !in legacyAccentIds) secondary
        else ColorUtils.blendARGB(primary, surface, 0.27f))
}

internal fun lyraAccentRule(context: Context, id: String, radius: Float) = GradientDrawable(
    GradientDrawable.Orientation.LEFT_RIGHT, accentStops(context, id)
).apply { cornerRadius = radius }
