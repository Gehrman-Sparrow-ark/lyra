package com.lyricswidget.app

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

internal fun atomicWrite(file: AtomicFile, text: String) {
    val stream = file.startWrite()
    try {
        stream.write(text.toByteArray(Charsets.UTF_8))
        file.finishWrite(stream)
    } catch (e: Exception) {
        file.failWrite(stream)
        throw e
    }
}

internal object PortableBackup {
    const val MAX_LRC = BackupSchema.MAX_LRC
    private const val MAX_BACKUP = BackupSchema.MAX_BACKUP
    private const val MAX_FILES = BackupSchema.MAX_FILES

    private fun storePrefs(pref: SharedPreferences, values: Map<String, Any>) {
        val edit = pref.edit()
        for ((key, value) in values) when (value) {
            is Int -> edit.putInt(key, value)
            is Boolean -> edit.putBoolean(key, value)
            is String -> edit.putString(key, value)
        }
        edit.apply()
    }

    fun export(context: Context, uri: Uri, done: (Result<Int>) -> Unit) {
        LyricsStore.flushPendingEdits()
        val settings = mapOf(
            "enabled" to Prefs.enabled, "coverColors" to Prefs.coverColors,
            "alignLeft" to Prefs.alignLeft, "showArt" to Prefs.showArt, "showTitle" to Prefs.showTitle,
            "showProgress" to Prefs.showProgress, "showControls" to Prefs.showControls,
            "hideWhenPaused" to Prefs.hideWhenPaused, "hideNoLyrics" to Prefs.hideNoLyrics, "lockPos" to Prefs.lockPos,
            "saveHistory" to Prefs.saveHistory, "autoUpdate" to Prefs.autoUpdate, "bgOpacity" to Prefs.bgOpacity,
            "textScale" to Prefs.textScale, "visibleLines" to Prefs.visibleLines, "radius" to Prefs.radius,
            "widthPct" to Prefs.widthPct, "posX" to Prefs.posX, "posY" to Prefs.posY, "historyView" to Prefs.historyView,
            "appAppearance" to Prefs.appAppearance, "whiteLogo" to Prefs.whiteLogo, "appAccent" to legacyAccent(Prefs.appAccent),
            "appThemePreset" to lyraColor(Prefs.appAccent).id, "appMode" to Prefs.appMode, "appBackdrop" to Prefs.appBackdrop,
            "appGlassBackdrop" to Prefs.appGlassBackdrop,
            "preferredPlayer" to legacyPlayer(Prefs.preferredPlayers.firstOrNull()),
            "preferredPlayers" to Prefs.preferredPlayers.joinToString("|"), "lyricsOnly" to Prefs.lyricsOnly,
            "addedPlayerPackages" to Prefs.addedPlayers.filter(::validAddedPlayer).sorted().joinToString("|"),
            "bg" to Prefs.bg, "line" to Prefs.line,
            "refreshRateHz" to Prefs.refreshRateHz
        )
        val speeds = JSONObject(LyricsStore.speedSettings().all)
        val songs = SongHistory.songs
        val app = context.applicationContext
        LibraryIo.worker.execute {
            val result = runCatching {
                val lyrics = JSONObject()
                val files = File(app.filesDir, "lyrics").listFiles { f -> f.isFile && BackupSchema.safeName(f.name) }.orEmpty()
                require(files.size <= MAX_FILES) { "Too many saved lyric files for one backup." }
                var bytes = 0L
                for (file in files) {
                    bytes += file.length()
                    require(bytes <= MAX_BACKUP) { "The backup is too large." }
                    lyrics.put(file.name, file.inputStream().use { readBounded(it, MAX_LRC) })
                }
                val payload = (AndroidDomain.value("backupEncode", "settings" to JSONObject(settings),
                    "speeds" to speeds, "songs" to SongHistory.encode(songs), "lyrics" to lyrics) as String)
                    .toByteArray(Charsets.UTF_8)
                checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(payload) }
                files.size
            }
            LibraryIo.main.post { done(result) }
        }
    }

    fun restore(context: Context, uri: Uri, done: (Result<Int>) -> Unit) {
        LyricsStore.flushPendingEdits()
        val app = context.applicationContext
        LibraryIo.worker.execute {
            val result = runCatching {
                val text = checkNotNull(app.contentResolver.openInputStream(uri)).use { readBounded(it, MAX_BACKUP) }
                val payload = BackupSchema.read(text)
                val songs = SongHistory.decode(payload.songs)
                val entries = payload.lyrics

                // No app data is changed until the entire document has been validated.
                // Each replacement is atomic. An I/O failure is surfaced instead of success.
                val dir = File(app.filesDir, "lyrics").apply { mkdirs() }
                var restored = 0
                try {
                    for ((name, text) in entries) {
                        atomicWrite(AtomicFile(File(dir, name)), text)
                        restored++
                    }
                } catch (e: Exception) {
                    throw java.io.IOException("Storage error after writing " + restored +
                        " lyric files. Settings were not changed. You can retry.", e)
                }
                Restored(payload.settings, payload.speeds, songs, entries.size)
            }
            LibraryIo.main.post {
                done(result.mapCatching {
                    storePrefs(Prefs.sp, it.settings - "addedPlayerPackages")
                    (it.settings["addedPlayerPackages"] as? String)?.let { packages ->
                        Prefs.addedPlayers = packages.split('|').filter(::validAddedPlayer).toSet()
                    }
                    if ("preferredPlayers" !in it.settings) {
                        (it.settings["preferredPlayer"] as? String)?.let { key ->
                            Prefs.preferredPlayers = listOf(key)
                        }
                    }
                    storePrefs(LyricsStore.speedSettings(), it.speeds)
                    SongHistory.restore(it.songs)
                    if (LyricsStore.hasPlayer) LyricsStore.reload()
                    it.count
                })
            }
        }
    }

    private data class Restored(val settings: Map<String, Any>, val speeds: Map<String, Any>,
        val songs: List<PlayedSong>, val count: Int)
}
