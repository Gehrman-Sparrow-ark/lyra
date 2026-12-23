package com.lyricswidget.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal object LauncherIcon {
    fun apply(context: Context): Boolean = runCatching {
        val pm = context.packageManager
        val packageName = MainActivity::class.java.name.substringBeforeLast('.')
        // Legacy themed aliases are retained for a safe upgrade, but are never selected again.
        val aliases = listOf("Black", "White", "Botanical", "Chrome", "Ink", "Glass", "Future", "Workflows", "Wallpaper")
            .associateWith { ComponentName(context, "$packageName.Launcher$it") }
        // Keep the user's explicit logo preference. Themes only change in-app artwork.
        val current = if (Prefs.whiteLogo) "White" else "Black"
        val selected = aliases.getValue(current)
        val on = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val off = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val def = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val flag = PackageManager.DONT_KILL_APP
        val changes = aliases.mapNotNull { (alias, component) ->
            val old = pm.getComponentEnabledSetting(component)
            val wantOn = component == selected
            val isOn = old == on || old == def && alias == "Black"
            if (wantOn == isOn) null else component to if (wantOn) on else off
        }.sortedByDescending { it.second == on } // Pre-33: enable the new entry before disabling the old.
        if (changes.isEmpty()) return@runCatching
        if (Build.VERSION.SDK_INT >= 33) {
            pm.setComponentEnabledSettings(changes.map { (component, state) ->
                PackageManager.ComponentEnabledSetting(component, state, flag)
            })
        } else {
            for ((component, state) in changes) pm.setComponentEnabledSetting(component, state, flag)
        }
    }.isSuccess
}
