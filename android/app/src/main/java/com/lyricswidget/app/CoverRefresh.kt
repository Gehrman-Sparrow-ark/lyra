package com.lyricswidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Offline artwork only: explicit user imports and locally linked audio's embedded image. */
internal object SongCovers {
    private val worker = Executors.newSingleThreadExecutor()
    private val writes = Any()
    private var generation = 0L
    private val processId = UUID.randomUUID().toString()
    private const val MAX_INPUT = 12 * 1024 * 1024

    data class Target(val songId: String, val generation: Long, val processId: String)

    fun capture(songId: String): Target = synchronized(writes) { Target(songId, generation, processId) }

    private fun isValid(target: Target) =
        target.processId == processId && target.generation == generation && target.songId.isNotBlank()

    fun stillValid(target: Target) = synchronized(writes) { isValid(target) }

    private fun customDirectory(context: Context) = File(context.noBackupFilesDir, "custom-song-covers-v1")
    private fun embeddedDirectory(context: Context) = File(context.cacheDir, "refreshed-covers-v1")

    private fun custom(context: Context, songId: String): AtomicFile {
        val key = MessageDigest.getInstance("SHA-256").digest(songId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return AtomicFile(File(customDirectory(context), "$key.jpg"))
    }

    private fun embedded(context: Context, song: PlayedSong): File {
        val name = AndroidDomain.value("coverKey", "song" to AndroidDomain.song(song), "embedded" to true) as String
        return File(embeddedDirectory(context), name)
    }

    fun hasCustom(context: Context, songId: String) =
        custom(context, songId).baseFile.isFile

    fun bitmap(context: Context, song: PlayedSong, small: Boolean): Bitmap? {
        val opts = BitmapFactory.Options().apply { inSampleSize = if (small) 4 else 1 }
        val chosen = runCatching {
            synchronized(writes) {
                custom(context, song.catalogId).openRead().use { BitmapFactory.decodeStream(it, null, opts) }
            }
        }.getOrNull()
        return chosen ?: runCatching {
            embedded(context, song).takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path, opts) }
        }.getOrNull()
    }

    fun loadCustomPreview(context: Context, target: Target, uri: Uri, finished: (Bitmap?) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val preview = runCatching {
                if (uri.scheme != "content" || !stillValid(target)) return@runCatching null
                app.contentResolver.openInputStream(uri)?.use { readBounded(it) }?.let(::decodePreview)
            }.getOrNull()
            LibraryIo.main.post {
                if (!stillValid(target)) {
                    preview?.recycle()
                    finished(null)
                } else finished(preview)
            }
        }
    }

    /** Save a private copy only after the user has accepted the square crop. */
    fun setCustomCrop(context: Context, target: Target, preview: Bitmap, bounds: CoverCropBounds, finished: (Boolean) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val saved = runCatching {
                if (!stillValid(target)) return@runCatching false
                val bytes = croppedJpeg(preview, bounds) ?: return@runCatching false
                synchronized(writes) { isValid(target) && save(custom(app, target.songId), bytes) }
            }.getOrDefault(false)
            LibraryIo.main.post { finished(saved && stillValid(target)) }
        }
    }

    private fun decodePreview(bytes: ByteArray): Bitmap? {
        val limit = 1280
        if (Build.VERSION.SDK_INT >= 28) {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val size = info.size
                require(size.width in 1..16000 && size.height in 1..16000)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                var sample = 1
                while ((maxOf(size.width, size.height) + sample - 1) / sample > limit) sample *= 2
                decoder.setTargetSampleSize(sample)
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..16000 || bounds.outHeight !in 1..16000) return null
        var sample = 1
        while ((maxOf(bounds.outWidth, bounds.outHeight) + sample - 1) / sample > limit) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun croppedJpeg(preview: Bitmap, crop: CoverCropBounds): ByteArray? {
        if (!crop.left.isFinite() || !crop.top.isFinite() || !crop.edge.isFinite() || crop.edge < 0.15f ||
            crop.left < -0.01f || crop.top < -0.01f ||
            crop.left + crop.edge > preview.width + 0.01f || crop.top + crop.edge > preview.height + 0.01f) return null
        val size = crop.edge.roundToInt().coerceIn(1, 640)
        val square = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        return try {
            Canvas(square).apply {
                drawColor(Color.BLACK)
                val factor = size / crop.edge
                scale(factor, factor)
                translate(-crop.left, -crop.top)
                drawBitmap(preview, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            }
            val out = ByteArrayOutputStream()
            if (!square.compress(Bitmap.CompressFormat.JPEG, 90, out) || out.size() > 650 * 1024) null
            else out.toByteArray()
        } finally {
            square.recycle()
        }
    }

    fun removeCustom(context: Context, target: Target, finished: (Boolean) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val removed = runCatching {
                synchronized(writes) {
                    if (!isValid(target)) return@synchronized false
                    val file = custom(app, target.songId)
                    file.delete()
                    !file.baseFile.exists()
                }
            }.getOrDefault(false)
            LibraryIo.main.post { finished(removed && stillValid(target)) }
        }
    }

    fun removeSongs(context: Context, ids: Set<String>) {
        if (ids.isEmpty()) return
        val app = context.applicationContext
        synchronized(writes) { generation++ }
        worker.execute { synchronized(writes) { ids.forEach { custom(app, it).delete() } } }
    }

    fun clear(context: Context) {
        val app = context.applicationContext
        synchronized(writes) { generation++ }
        worker.execute {
            synchronized(writes) { customDirectory(app).deleteRecursively() }
            embeddedDirectory(app).deleteRecursively()
        }
    }

    fun useEmbedded(context: Context, song: PlayedSong, uri: Uri, changed: () -> Unit) {
        val app = context.applicationContext
        val target = capture(song.catalogId)
        worker.execute {
            val saved = runCatching {
                val reader = MediaMetadataRetriever()
                val bytes = try { reader.setDataSource(app, uri); reader.embeddedPicture } finally { reader.release() }
                val image = bytes?.takeIf { it.size <= MAX_INPUT }?.let(::jpeg) ?: return@runCatching false
                synchronized(writes) {
                    isValid(target) && save(AtomicFile(embedded(app, song)), image)
                }
            }.getOrDefault(false)
            if (saved) {
                embeddedDirectory(app).listFiles()?.filter { it.name.startsWith("file-") }
                    ?.sortedByDescending { it.lastModified() }?.drop(50)?.forEach { it.delete() }
                LibraryIo.main.post { if (stillValid(target)) changed() }
            }
        }
    }

    private fun save(file: AtomicFile, jpeg: ByteArray): Boolean {
        val parent = file.baseFile.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        val stream = file.startWrite()
        try { stream.write(jpeg); file.finishWrite(stream); return file.baseFile.isFile }
        catch (e: Exception) { file.failWrite(stream); throw e }
    }

    private fun readBounded(incoming: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = incoming.read(buffer)
            if (count < 0) return out.toByteArray()
            if (out.size() + count > MAX_INPUT || count == 0) return null
            out.write(buffer, 0, count)
        }
    }

    private fun jpeg(bytes: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..16000 || bounds.outHeight !in 1..16000) return null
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
