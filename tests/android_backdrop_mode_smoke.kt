package com.lyricswidget.app

fun main() {
    val off = BackdropMode.fromPreference("solid")
    val transparent = BackdropMode.fromPreference("transparent")
    val blur = BackdropMode.fromPreference("blur")
    val photo = BackdropMode.fromPreference("photo")

    check(off.canApplyInPlace && transparent.canApplyInPlace)
    check(!blur.canApplyInPlace && !photo.canApplyInPlace)
    check(!off.showSystemWallpaper && transparent.showSystemWallpaper)
    check(off.backgroundOpacity(false) == 1f && transparent.backgroundOpacity(false) == 0.48f)
    check(transparent.barOpacity(false) == 0.38f)
    check(!transparent.showLocalPhoto(true, false) && !off.showLocalPhoto(true, false))
    check(blur.showLocalPhoto(true, false) && !blur.showLocalPhoto(true, true))
    check(blur.backgroundOpacity(false) > blur.backgroundOpacity(true))
    check(blur.barOpacity(true) == 1f)
    check(photo.showSystemWallpaper && photo.showLocalPhoto(true, true))
    check(!photo.showLocalPhoto(false, false) && photo.backgroundOpacity(false) == 0f)
    check(BackdropMode.fromPreference("unknown") == off)
    println("Backdrop policy smoke passed")
}
