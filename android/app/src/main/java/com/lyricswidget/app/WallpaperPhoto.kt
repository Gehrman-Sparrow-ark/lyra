package com.lyricswidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import java.io.File
import kotlin.math.roundToInt

/** Keep separate, resized app-only copies of explicitly selected photos. */
internal object WallpaperPhoto {
    private fun file(ctx: Context, blur: Boolean) = File(ctx.noBackupFilesDir,
        if (blur) "wallpaper-blur.jpg" else "wallpaper-photo.jpg")
    fun exists(ctx: Context, blur: Boolean) = file(ctx, blur).isFile
    fun clear(ctx: Context, blur: Boolean) { AtomicFile(file(ctx, blur)).delete() }

    fun read(ctx: Context, blur: Boolean): Bitmap? = try {
        val f = AtomicFile(file(ctx, blur))
        f.openRead().use { BitmapFactory.decodeStream(it) }
    } catch (_: Exception) { null }

    fun import(ctx: Context, uri: Uri, blur: Boolean): Bitmap {
        val edge = if (blur) 420 else 1600
        val resolver = ctx.contentResolver
        val original = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val size = info.size
                require(size.width > 0 && size.height > 0)
                val ratio = (edge.toDouble() / maxOf(size.width, size.height)).coerceAtMost(1.0)
                decoder.setTargetSize((size.width * ratio).roundToInt().coerceAtLeast(1),
                    (size.height * ratio).roundToInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setOnPartialImageListener { false }
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Choose an image file." }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > edge) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            checkNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }) {
                "This image couldn’t be opened."
            }
        }

        val w = original.width
        val h = original.height
        require(w in 1..(edge + 1) && h in 1..(edge + 1)) { "This image couldn’t be resized." }
        val bitmap = if (blur) {
            val pixels = IntArray(w * h)
            original.getPixels(pixels, 0, w, 0, 0, w, h)
            Bitmap.createBitmap(blurWallpaperPixels(pixels, w, h, (maxOf(w, h) / 30).coerceAtLeast(1)),
                w, h, Bitmap.Config.ARGB_8888)
        } else original
        val target = AtomicFile(file(ctx, blur))
        val out = target.startWrite()
        try {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out))
            target.finishWrite(out)
        } catch (e: Exception) {
            target.failWrite(out)
            throw e
        }
        return bitmap
    }
}
