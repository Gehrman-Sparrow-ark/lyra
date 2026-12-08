package com.lyricswidget.app

import android.content.Context
import android.widget.FrameLayout
import kotlin.math.roundToInt

/** Sizes the preview against its actual host, not the entire display. */
internal class WidgetPreviewFrame(context: Context) : FrameLayout(context) {
    var widthPercent: Int = 94
        set(value) {
            val next = value.coerceIn(60, 100)
            if (field != next) {
                field = next
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val innerWidth = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        if (innerWidth > 0 && childCount > 0) {
            getChildAt(0).layoutParams.width = (innerWidth * widthPercent / 100f).roundToInt()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
