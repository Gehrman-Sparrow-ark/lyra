package com.lyricswidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.AtomicFile
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal object CoverRefresh {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var epoch = 0
    private class ServiceUnavailable : IOException()
    var running = false
        private set

    private fun directory(context: Context) = File(context.cacheDir, "refreshed-covers-v1")
    private fun entry(context: Context, song: PlayedSong, embedded: Boolean = false): File {
        val name = AndroidDomain.value("coverKey", "song" to AndroidDomain.song(song),
            "embedded" to embedded) as String
        return File(directory(context), name)
    }

    fun bitmap(context: Context, song: PlayedSong, small: Boolean): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inSampleSize = if (small) 4 else 1 }
        val embedded = entry(context, song, embedded = true)
        val online = entry(context, song)
        embedded.takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path, opts) }
            ?: online.takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path, opts) }
    }.getOrNull()

    fun clear(context: Context) {
        epoch++
        val app = context.applicationContext
        worker.execute { directory(app).deleteRecursively() }
    }

    fun useEmbedded(context: Context, song: PlayedSong, uri: Uri, changed: () -> Unit) {
        val app = context.applicationContext
        val snapshot = epoch
        worker.execute {
            val result = runCatching {
                val reader = MediaMetadataRetriever()
                val bytes = try { reader.setDataSource(app, uri); reader.embeddedPicture } finally { reader.release() }
                val jpeg = bytes?.takeIf { it.size <= 12 * 1024 * 1024 }?.let { jpeg(it, minimumSize = 1) }
                jpeg != null && snapshot == epoch && save(entry(app, song, embedded = true), jpeg)
            }.getOrDefault(false)
            if (result) {
                directory(app).listFiles()?.filter { it.name.startsWith("file-") }
                    ?.sortedByDescending { it.lastModified() }?.drop(50)?.forEach { it.delete() }
            }
            if (result) LibraryIo.main.post { if (snapshot == epoch) changed() }
        }
    }

    private fun save(file: File, jpeg: ByteArray): Boolean {
        val parent = file.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try { stream.write(jpeg); atomic.finishWrite(stream); return true }
        catch (e: Exception) { atomic.failWrite(stream); throw e }
    }

    fun refresh(context: Context, songs: List<PlayedSong>, done: (Int, Int, Boolean) -> Unit) {
        if (running || songs.isEmpty()) return
        running = true
        val app = context.applicationContext
        val snapshot = epoch
        worker.execute {
            var updated = 0
            var unavailable = false
            try {
                val dir = directory(app)
                if (dir.isDirectory || dir.mkdirs()) {
                    val entries = songs.take(50).associateWith { entry(app, it) }
                    val keep = entries.values.toSet()
                    dir.listFiles()?.filter { it.extension == "jpg" && !it.name.startsWith("file-") && it !in keep }?.forEach { it.delete() }
                    for ((song, file) in entries) {
                        if (snapshot != epoch) break
                        if (song.title.isBlank() || song.artist.isBlank() || entry(app, song, embedded = true).isFile) continue
                        try {
                            var safe = findReleases(song).firstNotNullOfOrNull(::releaseCover)
                            // When track metadata is incomplete, use the known album only if the
                            // artist and title identify exactly one MusicBrainz release group.
                            if (safe == null && song.album.isNotBlank() && snapshot == epoch) {
                                safe = findAlbumCover(song)
                            }
                            if (safe != null && snapshot == epoch && save(file, safe)) updated++
                        } catch (_: ServiceUnavailable) {
                            unavailable = true
                            break
                        } catch (_: IOException) { unavailable = true }
                        catch (_: Exception) { /* Keep the current cover for this song. */ }
                    }
                }
            } finally {
                LibraryIo.main.post {
                    running = false
                    if (snapshot == epoch) done(updated, songs.size, unavailable)
                }
            }
        }
    }

    private fun artwork(op: String, vararg fields: Pair<String, Any?>): Any? =
        try { AndroidDomain.value(op, *fields) }
        catch (e: IllegalArgumentException) {
            if (e.message == "The artwork metadata provider is unavailable.") throw ServiceUnavailable()
            throw IOException(e.message, e)
        }

    private fun findReleases(song: PlayedSong): List<String> =
        AndroidDomain.strings(artwork("coverReleases", "song" to AndroidDomain.song(song)) as org.json.JSONArray)

    private fun releaseCover(id: String): ByteArray? =
        (artwork("coverImage", "value" to id) as? String)?.let { jpeg(Base64.decode(it, Base64.NO_WRAP)) }

    private fun findAlbumCover(song: PlayedSong): ByteArray? =
        (artwork("coverAlbum", "song" to AndroidDomain.song(song)) as? String)?.let { jpeg(Base64.decode(it, Base64.NO_WRAP)) }

    private fun jpeg(bytes: ByteArray, minimumSize: Int = 320): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) return null
        if (maxOf(bounds.outWidth, bounds.outHeight) < minimumSize) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1050) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = 640.0 / maxOf(bitmap.width, bitmap.height)
        val fitted = if (scale < 1) Bitmap.createScaledBitmap(bitmap,
            (bitmap.width * scale).roundToInt().coerceAtLeast(1), (bitmap.height * scale).roundToInt().coerceAtLeast(1), true) else bitmap
        return try {
            val out = ByteArrayOutputStream()
            if (!fitted.compress(Bitmap.CompressFormat.JPEG, 88, out) || out.size() > 650 * 1024) null else out.toByteArray()
        } finally {
            if (fitted !== bitmap) fitted.recycle()
            bitmap.recycle()
        }
    }
}
