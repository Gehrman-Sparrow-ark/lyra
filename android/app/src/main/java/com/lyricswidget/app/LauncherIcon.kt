package com.lyricswidget.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal object LauncherIcon {
    fun apply(context: Context, white: Boolean): Boolean = runCatching {
        val pm = context.packageManager
        val packageName = MainActivity::class.java.name.substringBeforeLast('.')
        val enabled = ComponentName(context, "$packageName.Launcher" + if (white) "White" else "Black")
        val disabled = ComponentName(context, "$packageName.Launcher" + if (white) "Black" else "White")
        val on = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val off = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val flag = PackageManager.DONT_KILL_APP
        if (pm.getComponentEnabledSetting(enabled) == on && pm.getComponentEnabledSetting(disabled) == off)
            return@runCatching
        // Do not send a package-change broadcast on every fresh launch.
        if (!white && pm.getComponentEnabledSetting(enabled) == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT &&
            pm.getComponentEnabledSetting(disabled) == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) return@runCatching
        if (Build.VERSION.SDK_INT >= 33) {
            pm.setComponentEnabledSettings(listOf(
                PackageManager.ComponentEnabledSetting(enabled, on, flag),
                PackageManager.ComponentEnabledSetting(disabled, off, flag)
            ))
        } else {
            pm.setComponentEnabledSetting(enabled, on, flag)
            pm.setComponentEnabledSetting(disabled, off, flag)
        }
    }.isSuccess
}
