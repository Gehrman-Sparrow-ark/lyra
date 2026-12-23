package com.lyricswidget.app

import android.content.Context
import android.content.ContentResolver
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal object LibraryIo {
    val worker = Executors.newSingleThreadExecutor()
    val main = Handler(Looper.getMainLooper())
}

private fun PlayedSong.toJson() = JSONObject().put("title", title).put("artist", artist).put("album", album)
    .put("player", player).put("mediaId", mediaId).put("playedAt", playedAt).put("cover", cover).put("mediaUri", mediaUri)

private fun validatedSongFromJson(obj: JSONObject, checkCover: Boolean): PlayedSong {
    val cover = obj.getString("cover")
    require(!checkCover || cover.isEmpty() || decodeCover(cover) != null)
    return PlayedSong(obj.getString("title"), obj.getString("artist"), obj.getString("album"),
        obj.getString("player"), obj.getString("mediaId"), obj.getLong("playedAt"), cover, obj.getString("mediaUri"))
}

internal fun PlayedSong.coverBitmap(): Bitmap? = decodeCover(cover)

private fun decodeCover(encoded: String): Bitmap? {
    if (encoded.isEmpty() || encoded.length > 220_000) return null
    return try {
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        if (raw.size > 160_000) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth !in 1..256 || bounds.outHeight !in 1..256) null
        else BitmapFactory.decodeByteArray(raw, 0, raw.size)
    } catch (_: Exception) { null }
}

internal object SongHistory {
    private val historyWorker = Executors.newSingleThreadExecutor()
    private lateinit var resolver: ContentResolver
    private lateinit var file: AtomicFile
    val listeners = linkedSetOf<() -> Unit>()
    var songs: List<PlayedSong> = emptyList()
        private set
    private var last: PlayedSong? = null
    private var lastArt: Bitmap? = null
    private var lastUri: String? = null
    private var epoch = 0
    private var hiddenTrack: List<String>? = null
    private val pendingSaves = mutableMapOf<Any, String>()

    fun init(context: Context) {
        if (::file.isInitialized) return
        resolver = context.applicationContext.contentResolver
        file = AtomicFile(File(context.noBackupFilesDir, "song-history.json"))
        val initialEpoch = epoch
        historyWorker.execute {
            val saved = try { decode(JSONArray(file.readFully().toString(Charsets.UTF_8)), checkCover = false) }
                        catch (_: Exception) { emptyList() }
            LibraryIo.main.post {
                if (epoch == initialEpoch) {
                    songs = mergeSongs(songs, saved)
                    changed()
                }
            }
        }
    }

    fun endTrack() { last = null; lastArt = null; lastUri = null; hiddenTrack = null }

    fun observe(title: String, artist: String, album: String, player: String, mediaId: String, art: Bitmap?, artUri: String?, mediaUri: String?) {
        if (!::file.isInitialized || title.isBlank()) return
        val song = PlayedSong(title.take(512), artist.take(512), album.take(512),
            player.take(512), mediaId.take(512), System.currentTimeMillis(), mediaUri = mediaUri.orEmpty().take(512))
        val localUri = artUri?.takeIf { art == null && it.startsWith("content://") }
        val decision = AndroidDomain.value("observeHistory", "song" to AndroidDomain.song(song),
            "last" to last?.let(AndroidDomain::song), "hidden" to hiddenTrack?.let { JSONArray(it) },
            "artPresent" to (art != null), "sameArt" to (art === lastArt), "uri" to localUri, "lastUri" to lastUri)
            as JSONObject
        if (decision.getBoolean("hidden")) return
        hiddenTrack = null
        if (decision.getBoolean("unchanged")) return
        val same = decision.getBoolean("same")
        val artChanged = decision.getBoolean("artChanged")
        val uriChanged = decision.getBoolean("uriChanged")
        if (!same || art != null) lastArt = art
        if (!same || localUri != null) lastUri = localUri
        last = song
        val token = Any()
        pendingSaves[token] = decision.getString("catalogId")
        val thumbSource = art.takeIf { artChanged }
        historyWorker.execute {
            val cover = try {
                (thumbSource ?: localUri?.takeIf { uriChanged }?.let(::loadLocalCover))?.let {
                    val scale = 256.0 / maxOf(it.width, it.height)
                    val bitmap = if (scale >= 1) it else Bitmap.createScaledBitmap(it,
                        (it.width * scale).roundToInt().coerceAtLeast(1),
                        (it.height * scale).roundToInt().coerceAtLeast(1), true)
                    val out = ByteArrayOutputStream()
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 83, out) || out.size() > 160_000) ""
                    else Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                }.orEmpty()
            } catch (_: Exception) { "" }
            LibraryIo.main.post {
                if (pendingSaves.remove(token) != null && Prefs.saveHistory) {
                    songs = mergeSongs(listOf(song.copy(cover = cover)), songs)
                    persist()
                }
            }
        }
    }

    private fun loadLocalCover(value: String): Bitmap? {
        val uri = Uri.parse(value)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    fun clear() {
        epoch++
        pendingSaves.clear()
        endTrack()
        songs = emptyList()
        persist()
    }

    fun removeCatalogEntries(ids: Set<String>) {
        if (ids.isEmpty()) return
        // Invalidate only artwork/history writes for deleted tracks, not other songs.
        pendingSaves.values.removeAll(ids)
        val current = last
        if (current != null && current.catalogKeyId() in ids) hiddenTrack = songCatalogKey(current)
        songs = excludeCatalogEntries(songs, ids)
        persist()
    }

    fun restore(incoming: List<PlayedSong>) {
        songs = mergeSongs(incoming, songs)
        persist()
    }

    private fun changed() = listeners.toList().forEach { it() }

    private fun persist() {
        val snapshot = songs
        historyWorker.execute {
            try { atomicWrite(file, encode(snapshot).toString()) }
            catch (e: Exception) { Log.w("LyricsWidget", "Could not save song history", e) }
        }
        changed()
    }

    fun encode(songs: List<PlayedSong>) = JSONArray().apply { songs.forEach { put(it.toJson()) } }
    fun decode(array: JSONArray, checkCover: Boolean = true): List<PlayedSong> {
        val validated = AndroidDomain.array("historyRows", "songs" to array, "now" to System.currentTimeMillis())
        return (0 until validated.length()).map { validatedSongFromJson(validated.getJSONObject(it), checkCover) }
    }
}
