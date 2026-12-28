package com.lyricswidget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.min

/** The drawn square is exactly the rectangle that will be saved. */
internal class CoverCropView(
    context: Context,
    private val image: Bitmap,
    borderColor: Int
) : View(context) {
    private val geometry = CoverCropGeometry(image.width, image.height)
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = borderColor
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density
    }
    private val span get() = min(width, height).toFloat()
    private val leftEdge get() = (width - span) * 0.5f
    private val topEdge get() = (height - span) * 0.5f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private val panActions = listOf(
        Triple(View.generateViewId(), "Pan image left", -0.12f to 0f),
        Triple(View.generateViewId(), "Pan image right", 0.12f to 0f),
        Triple(View.generateViewId(), "Pan image up", 0f to -0.12f),
        Triple(View.generateViewId(), "Pan image down", 0f to 0.12f)
    )
    var onZoomChanged: ((Float) -> Unit)? = null

    init {
        contentDescription = "Square cover preview. Drag to reposition or use the pan actions."
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
    }

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (span <= 0f) return false
            geometry.setZoom(geometry.zoom * detector.scaleFactor,
                (detector.focusX - leftEdge) / span, (detector.focusY - topEdge) / span)
            onZoomChanged?.invoke(geometry.zoom)
            invalidate()
            return true
        }
    })

    fun setZoom(value: Float) {
        geometry.setZoom(value)
        invalidate()
    }

    fun resetCrop() {
        geometry.reset()
        onZoomChanged?.invoke(geometry.zoom)
        invalidate()
    }

    fun bounds() = geometry.bounds()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (span <= 0f || image.isRecycled) return
        val r = geometry.bounds()
        val scale = span / r.edge
        val saved = canvas.save()
        canvas.clipRect(leftEdge, topEdge, leftEdge + span, topEdge + span)
        canvas.drawColor(Color.BLACK)
        canvas.translate(leftEdge, topEdge)
        canvas.scale(scale, scale)
        canvas.translate(-r.left, -r.top)
        canvas.drawBitmap(image, 0f, 0f, imagePaint)
        canvas.restoreToCount(saved)
        val inset = border.strokeWidth * 0.5f
        canvas.drawRect(leftEdge + inset, topEdge + inset,
            leftEdge + span - inset, topEdge + span - inset, border)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (span <= 0f) return false
        pinch.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.x < leftEdge || event.x > leftEdge + span ||
                    event.y < topEdge || event.y > topEdge + span) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                lastX = event.x
                lastY = event.y
                moved = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 1 && !pinch.isInProgress) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    geometry.panBy(dx / span, dy / span)
                    if (dx != 0f || dy != 0f) moved = true
                    lastX = event.x
                    lastY = event.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> moved = true
            MotionEvent.ACTION_POINTER_UP -> {
                val remaining = if (event.actionIndex == 0) 1 else 0
                if (remaining < event.pointerCount) {
                    lastX = event.getX(remaining)
                    lastY = event.getY(remaining)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP && !moved) performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        for ((id, name, _) in panActions) info.addAction(AccessibilityNodeInfo.AccessibilityAction(id, name))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val offset = panActions.firstOrNull { it.first == action }?.third
            ?: return super.performAccessibilityAction(action, arguments)
        geometry.panBy(offset.first, offset.second)
        invalidate()
        return true
    }
}
