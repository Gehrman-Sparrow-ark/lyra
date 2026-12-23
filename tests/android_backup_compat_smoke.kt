package com.lyricswidget.app

import org.json.JSONArray
import org.json.JSONObject

fun main() {
    val ranked = "custom:com.example.player|spotify"
    val song = JSONObject().put("title", "Sample track")
    val lrc = "[00:01.00]A sample lyric"
    fun backup(settings: JSONObject) = JSONObject()
        .put("format", BackupSchema.FORMAT).put("version", BackupSchema.VERSION)
        .put("settings", settings).put("speeds", JSONObject().put("Sample track", 125))
        .put("songs", JSONArray().put(song)).put("lyrics", JSONObject().put("sample.lrc", lrc))

    val old = backup(JSONObject().put("appAccent", "forest").put("preferredPlayer", "ymusic"))
    check(BackupSchema.read(old).settings["appAccent"] == "forest")
    check(BackupSchema.read(old).settings["preferredPlayer"] == "ymusic")
    val earlierQa = backup(JSONObject().put("appAccent", "gradient")
        .put("preferredPlayer", "custom:com.example.player").put("preferredPlayers", ranked))
    check(BackupSchema.read(earlierQa).settings["appAccent"] == "gradient")
    check(runCatching { LegacyBackupSchema.read(earlierQa) }.isFailure)
    for (theme in themePresetIds) {
        val exported = backup(JSONObject()
            .put("appAccent", legacyAccent(theme)).put("appThemePreset", theme)
            .put("preferredPlayer", legacyPlayer(ranked.substringBefore('|')))
            .put("preferredPlayers", ranked).put("lyricsOnly", true).put("posY", 12))
        val restored = LegacyBackupSchema.read(exported)
        check(restored.settings["appAccent"] == legacyAccent(theme))
        check(restored.settings["preferredPlayer"] == "original")
        check(restored.settings["posY"] == 12)
        check(restored.songs.getJSONObject(0).getString("title") == "Sample track")
        check(restored.lyrics["sample.lrc"] == lrc && restored.speeds["Sample track"] == 125)
        val new = BackupSchema.read(exported)
        check(new.settings["appAccent"] == theme)
        check(new.settings["preferredPlayers"] == ranked)
        check(new.settings["lyricsOnly"] == true)
    }
    for (appearance in appAppearanceIds) {
        val withAppearance = backup(JSONObject().put("appAppearance", appearance).put("appAccent", "forest"))
        check(BackupSchema.read(withAppearance).settings["appAppearance"] == appearance)
        check(BackupSchema.read(withAppearance).settings["appAccent"] == "forest")
        check(LegacyBackupSchema.read(withAppearance).settings["appAccent"] == "forest")
    }
    check(runCatching { BackupSchema.read(backup(JSONObject().put("appAppearance", "unrecognized"))) }.isFailure)
    check(runCatching { BackupSchema.read(backup(JSONObject().put("appThemePreset", "bad"))) }.isFailure)
    println("Public 1.1.1 / Gradient QA / redesign backup schema checks passed.")
}
