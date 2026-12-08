package com.lyricswidget.app

import android.app.Activity
import android.os.Build
import android.view.Display
import android.view.WindowManager

internal object DisplayRefreshRate {
    @Suppress("DEPRECATION")
    fun display(activity: Activity): Display =
        if (Build.VERSION.SDK_INT >= 30) activity.display ?: activity.windowManager.defaultDisplay
        else activity.windowManager.defaultDisplay

    fun supportedRates(display: Display): List<Float> {
        val current = display.mode
        return display.supportedModes.asSequence()
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .map { it.refreshRate }.distinct().toList()
    }

    fun apply(activity: Activity) {
        val window = activity.window
        val attrs = window.attributes
        val rate = RefreshRateSelection.preferredRate(Prefs.refreshRateHz, supportedRates(display(activity)))
        if (attrs.preferredRefreshRate != rate) {
            attrs.preferredRefreshRate = rate
            window.attributes = attrs
        }
    }

    fun apply(params: WindowManager.LayoutParams, display: Display) {
        params.preferredRefreshRate = RefreshRateSelection.preferredRate(Prefs.refreshRateHz, supportedRates(display))
    }
}
