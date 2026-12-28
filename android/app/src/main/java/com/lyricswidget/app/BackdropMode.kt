package com.lyricswidget.app

/** Photo modes need the photo layer; Off and Transparent can use the existing window. */
internal enum class BackdropMode(val preference: String, val needsPhotoLayer: Boolean) {
    OFF("solid", false),
    TRANSPARENT("transparent", false),
    BLURRED("blur", true),
    PHOTO("photo", true);

    val canApplyInPlace: Boolean get() = !needsPhotoLayer
    val showSystemWallpaper: Boolean get() = this != OFF

    fun backgroundOpacity(blurAvailable: Boolean): Float = when (this) {
        OFF -> 1f
        TRANSPARENT -> 0.48f
        BLURRED -> if (blurAvailable) 0.46f else 0.62f
        PHOTO -> 0f
    }

    fun showLocalPhoto(photoAvailable: Boolean, blurAvailable: Boolean): Boolean =
        photoAvailable && (this == PHOTO || this == BLURRED && !blurAvailable)

    fun barOpacity(showingLocalPhoto: Boolean): Float =
        if (this == OFF || this == PHOTO || showingLocalPhoto) 1f else 0.38f

    companion object {
        /** A choice made in another theme does not override Liquid Glass. */
        fun forAppearance(themeId: String, global: String?, glassOverride: String?): BackdropMode {
            fun decode(value: String?) = entries.firstOrNull { it.preference == value }
            return if (themeId == "glass") decode(glassOverride) ?: BLURRED
            else decode(global) ?: if (themeId == "wallpaper") TRANSPARENT else OFF
        }

        fun fromPreference(pref: String): BackdropMode =
            entries.firstOrNull { it.preference == pref } ?: OFF
    }
}
