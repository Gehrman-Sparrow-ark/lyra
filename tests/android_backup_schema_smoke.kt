package com.lyricswidget.app

import org.json.JSONArray
import org.json.JSONObject

fun main() {
    fun sample() = JSONObject()
        .put("format", BackupSchema.FORMAT).put("version", BackupSchema.VERSION)
        .put("settings", JSONObject().put("appMode", "dark").put("historyView", 2)
            .put("showArt", false).put("bg", "#000000").put("line", "").put("refreshRateHz", 120))
        .put("speeds", JSONObject().put("player/title", 125))
        .put("songs", JSONArray())
        .put("lyrics", JSONObject().put("A - B.lrc", "[00:03.500]a first line"))
    fun rejects(json: JSONObject) = check(runCatching { BackupSchema.read(json) }.isFailure)

    val restored = BackupSchema.read(JSONObject(sample().toString()))
    check(restored.settings["appMode"] == "dark" && restored.settings["showArt"] == false)
    check(restored.settings["refreshRateHz"] == 120)
    val look = BackupSchema.validatePrefs(JSONObject().put("appBackdrop", "photo").put("whiteLogo", true))
    check(look["appBackdrop"] == "photo" && look["whiteLogo"] == true)
    rejects(sample().put("settings", JSONObject().put("whiteLogo", "yes")))
    check(BackupSchema.validatePrefs(JSONObject().put("preferredPlayer", "ymusic"))["preferredPlayer"] == "ymusic")
    rejects(sample().put("settings", JSONObject().put("refreshRateHz", 75)))
    check(restored.speeds["player/title"] == 125)
    check(restored.lyrics["A - B.lrc"] == "[00:03.500]a first line")
    check(restored.songs.length() == 0)
    check(BackupSchema.safeName("শিল্পী - গান.lrc"))
    rejects(sample().put("version", 2))
    rejects(sample().put("format", "unsupported"))
    rejects(sample().put("lyrics", JSONObject().put("../outside.lrc", "text")))
    rejects(sample().put("lyrics", JSONObject().put("dir\\evil.lrc", "text")))
    rejects(sample().put("lyrics", JSONObject().put("audio.mp3", "text")))
    rejects(sample().put("speeds", JSONObject().put("title", 900)))
    rejects(sample().put("songs", JSONArray(List(51) { JSONObject() })))
    rejects(sample().put("settings", JSONObject().put("historyView", 3)))
    rejects(sample().put("settings", JSONObject().put("enabled", "false")))
    rejects(sample().put("settings", JSONObject().put("bg", "#invalid")))
    rejects(sample().put("lyrics", JSONObject().put("long.lrc", "x".repeat(BackupSchema.MAX_LRC + 1))))
    check(readBounded("ab".byteInputStream(), 2) == "ab")
    check(runCatching { readBounded("abc".byteInputStream(), 2) }.isFailure)
    println("20 backup format, validation and limits checks passed.")
}
