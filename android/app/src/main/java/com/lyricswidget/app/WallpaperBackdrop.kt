package com.lyricswidget.app

import android.app.Activity
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.core.view.WindowCompat
import java.util.function.Consumer

/** Use the system wallpaper surface, not a copied bitmap or a gradient. */
internal class WallpaperBackdrop(
    private val activity: Activity,
    private val surface: Int,
    initialMode: BackdropMode,
    private val frostFallback: Boolean = false,
    private val showPhoto: (Boolean) -> Unit
) {
    private val window get() = activity.window
    private var mode = initialMode
    private var attached = false
    private var observingBlur = false
    private var blurAvailable = false
    private var hasPhoto = false
    private val blurListener = Consumer<Boolean> { enabled ->
        if (attached && observingBlur && mode == BackdropMode.BLURRED && Build.VERSION.SDK_INT >= 31) {
            updateBlur(enabled)
        }
    }

    fun attach() {
        if (attached) return
        attached = true
        // Allocate the alpha-capable app surface once, during onCreate, even for Off. Off
        // stays visually opaque. Enabling Transparent later must not replace the surface.
        window.setFormat(PixelFormat.TRANSLUCENT)
        applyWindowMode()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = luminance(surface) > 0.55
            isAppearanceLightNavigationBars = luminance(surface) > 0.55
        }
        if (mode == BackdropMode.BLURRED && Build.VERSION.SDK_INT >= 31) {
            updateBlur(window.windowManager.isCrossWindowBlurEnabled)
            observingBlur = true
            window.windowManager.addCrossWindowBlurEnabledListener(activity.mainExecutor, blurListener)
        }
    }

    fun applyLiveMode(next: BackdropMode) {
        check(attached && next.canApplyInPlace)
        if (mode == next) return
        stopBlurListener()
        mode = next
        blurAvailable = false
        hasPhoto = false
        applyWindowMode()
    }

    private fun applyWindowMode() {
        val showWallpaper = WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER
        val blurBehind = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        // Wallpaper and blur flags must both be reset when leaving a photo or blur mode.
        window.setFlags(if (mode.showSystemWallpaper) showWallpaper else 0, showWallpaper or blurBehind)
        updateTintAndPhoto()
    }

    fun setPhotoAvailable(present: Boolean) {
        if (!attached || !mode.needsPhotoLayer) return
        hasPhoto = present
        updateTintAndPhoto()
    }

    private fun updateTintAndPhoto() {
        val visiblePhoto = mode.showLocalPhoto(
            hasPhoto || (frostFallback && mode == BackdropMode.BLURRED), blurAvailable
        )
        window.setBackgroundDrawable(ColorDrawable(surface.withAlpha(mode.backgroundOpacity(blurAvailable))))
        showPhoto(visiblePhoto)
        val bar = surface.withAlpha(mode.barOpacity(visiblePhoto))
        window.statusBarColor = bar
        window.navigationBarColor = bar
    }

    @RequiresApi(31)
    private fun updateBlur(enabled: Boolean) {
        blurAvailable = enabled
        if (enabled) {
            window.attributes = window.attributes.apply { blurBehindRadius = activity.dp(32) }
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        }
        updateTintAndPhoto()
    }

    private fun stopBlurListener() {
        if (observingBlur && Build.VERSION.SDK_INT >= 31) {
            observingBlur = false
            window.windowManager.removeCrossWindowBlurEnabledListener(blurListener)
        }
    }

    fun detach() {
        attached = false
        stopBlurListener()
    }
}
