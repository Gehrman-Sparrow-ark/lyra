package com.lyricswidget.app

internal val appAppearanceIds = setOf("classic", "botanical", "chrome", "ink", "future", "glass", "workflows", "wallpaper", "ceramic")
internal val legacyAccentIds = setOf("wallpaper", "classic", "ocean", "forest", "lavender")
internal val themePresetIds = legacyAccentIds + setOf("gradient", "chrome", "ink", "system_os", "liquid_glass", "workflows")
internal fun legacyAccent(id: String) = id.takeIf { it in legacyAccentIds } ?: "lavender"
internal fun legacyPlayer(id: String?) = id?.takeIf {
    it in setOf("original", "spotify", "youtube", "ymusic")
} ?: "original"
