package com.lyricswidget.app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        LyricsStore.init(this)
        SongHistory.init(this)
        applyAppMode()
        LauncherIcon.apply(this)
        DynamicColors.applyToActivitiesIfAvailable(
            this,
            DynamicColorsOptions.Builder()
                .setPrecondition { activity, _ -> (activity is MainActivity || activity is PickerActivity) && Prefs.appAccent == "wallpaper" }
                .build()
        )
    }
}

internal fun applyAppMode() = AppCompatDelegate.setDefaultNightMode(
    when (Prefs.appMode) {
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }
)
