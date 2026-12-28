package com.lyricswidget.app

import android.content.Context
import android.content.SharedPreferences
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

private class BoolP(val key: String, val def: Boolean) : ReadWriteProperty<Any?, Boolean> {
    override fun getValue(thisRef: Any?, property: KProperty<*>): Boolean = Prefs.sp.getBoolean(key, def)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) {
        Prefs.sp.edit().putBoolean(key, value).apply()
    }
}

private class IntP(val key: String, val def: Int) : ReadWriteProperty<Any?, Int> {
    override fun getValue(thisRef: Any?, property: KProperty<*>): Int = Prefs.sp.getInt(key, def)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) {
        Prefs.sp.edit().putInt(key, value).apply()
    }
}

private class StrP(val key: String, val def: String) : ReadWriteProperty<Any?, String> {
    override fun getValue(thisRef: Any?, property: KProperty<*>): String = Prefs.sp.getString(key, def) ?: def
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
        Prefs.sp.edit().putString(key, value).apply()
    }
}

/** Every customization lives here and is edited from the app's settings screen. */
object Prefs {
    lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        if (!::sp.isInitialized) {
            sp = ctx.applicationContext.getSharedPreferences("lyrics_widget", Context.MODE_PRIVATE)
            if (sp.getString("bg", null) == "art") {
                val edit = sp.edit().putString("bg", "#000000")
                if (!sp.contains("coverColors")) edit.putBoolean("coverColors", true)
                edit.apply()
            }
        }
    }

    var saveHistory by BoolP("saveHistory", true)
    var historyView by IntP("historyView", 0)
    private var legacyPreferredPlayer by StrP("preferredPlayer", "original")
    var preferredPlayers: List<String>
        get() = parsePlayerChoices(sp.getString("preferredPlayers", null) ?: legacyPreferredPlayer)
        set(value) {
            val clean = parsePlayerChoices(value.joinToString("|"))
            sp.edit().putString("preferredPlayers", clean.joinToString("|"))
                .putString("preferredPlayer", clean.firstOrNull().orEmpty().ifEmpty { "original" }).apply()
        }
    var lyricsOnly by BoolP("lyricsOnly", false)
    var addedPlayers: Set<String>
        get() = sp.getStringSet("addedPlayers", emptySet()).orEmpty().filter(::musicPackageName).toSet()
        set(value) { sp.edit().putStringSet("addedPlayers", value.filter(::musicPackageName).take(30).toSet()).apply() }
    var appBackdrop by StrP("appBackdrop", "solid")
    var appGlassBackdrop by StrP("appGlassBackdrop", "")
    var refreshRateHz by IntP("refreshRateHz", 0)
    var autoUpdate by BoolP("autoUpdate", false)

    var enabled by BoolP("enabled", true)
    var dismissed by BoolP("dismissed", false)
    var lockScreenWidget by BoolP("lockScreenWidget", false)

    // Manual background stays saved while cover colours are enabled.
    // line "" means automatic (light on dark, dark on light).
    var bg by StrP("bg", "#000000")
    var line by StrP("line", "")
    var coverColors by BoolP("coverColors", false)

    // Colors and Themes are independent, and the floating card keeps its own colours.
    var appAppearance by StrP("appAppearance", "classic")
    var appAccent by StrP("appAccent", "gradient")
    var whiteLogo by BoolP("whiteLogo", false)
    var appMode by StrP("appMode", "system")

    var bgOpacity by IntP("bgOpacity", 92)      // percent
    var textScale by IntP("textScale", 100)     // percent
    var visibleLines by IntP("visibleLines", 3) // 1, 3 or 5
    var radius by IntP("radius", 24)            // dp
    var widthPct by IntP("widthPct", 94)        // percent of screen width
    var alignLeft by BoolP("alignLeft", false)

    var showArt by BoolP("showArt", true)
    var showTitle by BoolP("showTitle", true)
    var showProgress by BoolP("showProgress", false)
    var showControls by BoolP("showControls", false)

    var hideWhenPaused by BoolP("hideWhenPaused", false)
    var hideNoLyrics by BoolP("hideNoLyrics", false)

    var lockPos by BoolP("lockPos", false)
    var posX by IntP("posX", 0)   // dp from horizontal centre
    var posY by IntP("posY", -1)  // dp from the top of the screen, -1 = just under the status bar

    fun applyPreset(name: String) {
        when (name) {
            "lyrics" -> lyricsOnly = true
            "player" -> { lyricsOnly = false; showArt = true; showTitle = true; showProgress = true; showControls = true; visibleLines = 1 }
            else -> { lyricsOnly = false; showArt = true; showTitle = true; showProgress = false; showControls = false; visibleLines = 3 }
        }
    }
}
