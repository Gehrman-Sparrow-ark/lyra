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
internal class WallpaperBackdrop(private val activity: Activity, private val surface: Int, private val mode: String, private val showPhoto: (Boolean) -> Unit) {
    private val window get() = activity.window
    private val wantsBlur = mode == "blur"
    private var available = false
    private var hasPhoto = false
    private val blurListener = Consumer<Boolean> { enabled ->
        if (Build.VERSION.SDK_INT >= 31) updateBlur(enabled)
    }

    fun attach() {
        if (mode == "blur" || mode == "transparent") {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            window.setBackgroundDrawable(ColorDrawable(surface.withAlpha(if (wantsBlur) 0.62f else 0.48f)))
            window.setFormat(PixelFormat.TRANSLUCENT)
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = luminance(surface) > 0.55
            isAppearanceLightNavigationBars = luminance(surface) > 0.55
        }
        val bar = if (mode == "solid" || mode == "photo") surface else surface.withAlpha(0.38f)
        window.statusBarColor = bar
        window.navigationBarColor = bar
        if (wantsBlur && Build.VERSION.SDK_INT >= 31) {
            updateBlur(window.windowManager.isCrossWindowBlurEnabled)
            window.windowManager.addCrossWindowBlurEnabledListener(activity.mainExecutor, blurListener)
        }
    }

    fun setPhotoAvailable(present: Boolean) {
        hasPhoto = present
        renderPhoto()
    }

    private fun renderPhoto() {
        val usePhoto = hasPhoto && (mode == "photo" || wantsBlur && !available)
        showPhoto(usePhoto)
        if (mode != "solid") {
            val bar = if (usePhoto || mode == "photo") surface else surface.withAlpha(0.38f)
            window.statusBarColor = bar
            window.navigationBarColor = bar
        }
    }

    @RequiresApi(31)
    private fun updateBlur(enabled: Boolean) {
        available = enabled
        if (enabled) {
            window.attributes = window.attributes.apply { blurBehindRadius = activity.dp(32) }
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        }
        // Give clear mode enough tint for contrast when Android turns blur off.
        window.setBackgroundDrawable(ColorDrawable(surface.withAlpha(if (enabled) 0.46f else 0.62f)))
        window.setFormat(PixelFormat.TRANSLUCENT)
        renderPhoto()
    }

    fun detach() {
        if (wantsBlur && Build.VERSION.SDK_INT >= 31) {
            window.windowManager.removeCrossWindowBlurEnabledListener(blurListener)
        }
    }
}
