package com.lyricswidget.app

/** Three separable box passes give a soft blur without needing Android's window compositor. */
internal fun blurWallpaperPixels(pixels: IntArray, width: Int, height: Int, radius: Int): IntArray {
    require(width > 0 && height > 0 && width.toLong() * height == pixels.size.toLong() && radius in 1..128)
    val work = pixels.copyOf()
    val temp = IntArray(work.size)
    val span = 2 * radius + 1
    fun pass(input: IntArray, output: IntArray, horizontal: Boolean) {
        val lines = if (horizontal) height else width
        val length = if (horizontal) width else height
        val stride = if (horizontal) 1 else width
        for (line in 0 until lines) {
            val start = if (horizontal) line * width else line
            var r = 0; var g = 0; var b = 0
            for (i in -radius..radius) {
                val c = input[start + i.coerceIn(0, length - 1) * stride]
                r += (c ushr 16) and 255
                g += (c ushr 8) and 255
                b += c and 255
            }
            for (i in 0 until length) {
                output[start + i * stride] = (255 shl 24) or
                    ((r + span / 2) / span shl 16) or ((g + span / 2) / span shl 8) or ((b + span / 2) / span)
                val left = input[start + (i - radius).coerceIn(0, length - 1) * stride]
                val right = input[start + (i + radius + 1).coerceIn(0, length - 1) * stride]
                r += ((right ushr 16) and 255) - ((left ushr 16) and 255)
                g += ((right ushr 8) and 255) - ((left ushr 8) and 255)
                b += (right and 255) - (left and 255)
            }
        }
    }

    repeat(3) {
        pass(work, temp, true)
        pass(temp, work, false)
    }
    return work
}
