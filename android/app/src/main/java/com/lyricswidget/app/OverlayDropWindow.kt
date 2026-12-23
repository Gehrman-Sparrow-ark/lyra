package com.lyricswidget.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** A transient sibling overlay, never a touch target or an input-focus owner. */
internal class OverlayDropWindow(private val context: Context, private val wm: WindowManager) {
    private var marker: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var placement: Pair<OverlayRect, OverlayRect>? = null
    private var hovered: Boolean? = null
    private val location = IntArray(2)

    data class DisplayArea(val display: OverlayRect, val safe: OverlayRect)

    @Suppress("DEPRECATION")
    fun displayArea(card: View): DisplayArea {
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            val metrics = wm.currentWindowMetrics
            val b = metrics.bounds
            val display = OverlayRect(b.left, b.top, b.right, b.bottom)
            if (display.width > 0 && display.height > 0) {
                val system = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or
                    WindowInsets.Type.mandatorySystemGestures()
                val margins = metrics.windowInsets.getInsetsIgnoringVisibility(system)
                val ime = WindowInsets.Type.ime()
                val imeBottom = maxOf(metrics.windowInsets.getInsets(ime).bottom,
                    card.rootWindowInsets?.getInsets(ime)?.bottom ?: 0)
                return DisplayArea(display, safeOverlayDisplay(display,
                    OverlayInsets(margins.left, margins.top, margins.right, margins.bottom), imeBottom))
            }
        }

        // Old Android and OEMs where a service-owned WindowManager cannot query
        // WindowMetrics. Never intersect with getWindowVisibleDisplayFrame():
        // some overlay implementations report the floating card's own small frame.
        val display = DisplayMetrics().let { m ->
            (card.display ?: wm.defaultDisplay).getRealMetrics(m)
            OverlayRect(0, 0, m.widthPixels, m.heightPixels)
        }
        val insets = card.rootWindowInsets
        val cutout = if (Build.VERSION.SDK_INT >= 28) insets?.displayCutout else null
        val navBottom = if (insets == null) runCatching {
            val id = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (id != 0) context.resources.getDimensionPixelSize(id) else context.dp(48)
        }.getOrDefault(context.dp(48)) else insets.stableInsetBottom
        val margins = OverlayInsets(
            maxOf(insets?.stableInsetLeft ?: 0, cutout?.safeInsetLeft ?: 0),
            maxOf(insets?.stableInsetTop ?: statusBarHeightPx(context), cutout?.safeInsetTop ?: 0),
            maxOf(insets?.stableInsetRight ?: 0, cutout?.safeInsetRight ?: 0),
            maxOf(navBottom, cutout?.safeInsetBottom ?: 0)
        )
        return DisplayArea(display, safeOverlayDisplay(display, margins, insets?.systemWindowInsetBottom ?: 0))
    }

    private fun buildMarker(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(themedIcon(context, R.drawable.ui_delete) ?: context.getDrawable(R.drawable.ui_delete))
            setColorFilter(Color.WHITE)
        }, LinearLayout.LayoutParams(context.dp(24), context.dp(24)))
        addView(TextView(context).apply {
            text = context.getString(R.string.overlay_drop_hide)
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(3)
        })
    }

    fun show(area: DisplayArea, onLaidOut: (() -> Unit)? = null) {
        val desired = overlayBinBounds(area.safe, context.dp(108), context.dp(66), context.dp(18),
            context.dp(72), context.dp(48))
        if (desired == null) {
            hide()
            return
        }
        val nextPlacement = desired to area.display
        if (nextPlacement == placement && marker?.isAttachedToWindow == true) return

        val p = params ?: WindowManager.LayoutParams(
            desired.width, desired.height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            if (Build.VERSION.SDK_INT >= 30) {
                // Insets have already been accounted for in DisplayArea. Avoid
                // WindowManager applying a second, different fit to this marker.
                setFitInsetsTypes(0)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            // Stay under the default Android pass-through obscuring limit. No
            // focus or input permission is requested by this marker.
            alpha = 0.75f
        }
        p.x = desired.left + desired.width / 2 - (area.display.left + area.display.width / 2)
        p.y = area.display.bottom - desired.bottom
        p.width = desired.width
        p.height = desired.height
        val existing = marker
        if (existing == null) {
            val view = buildMarker()
            view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (marker === v) onLaidOut?.invoke()
            }
            marker = view
            params = p
            highlight(false)
            if (runCatching { wm.addView(view, p) }.isFailure) { hide(); return }
        } else if (runCatching { wm.updateViewLayout(existing, p) }.isFailure) {
            hide()
            return
        }
        placement = nextPlacement
    }

    /** A drop must hit the part of the actually measured marker the user can see. */
    fun hitBounds(safe: OverlayRect): OverlayRect? {
        val view = marker?.takeIf { it.isAttachedToWindow && it.isLaidOut && it.isShown } ?: return null
        view.getLocationOnScreen(location)
        val r = OverlayRect(location[0], location[1], location[0] + view.width, location[1] + view.height)
        return r.intersection(safe)?.takeIf { it.width >= context.dp(48) && it.height >= context.dp(40) }
    }

    fun highlight(inside: Boolean) {
        if (hovered == inside) return
        hovered = inside
        marker?.apply {
            background = GradientDrawable().apply {
                cornerRadius = context.dp(25).toFloat()
                setColor(if (inside) 0xFF9C3548.toInt() else 0xFF252832.toInt())
                setStroke(context.dp(2), if (inside) 0xFFFDC9D1.toInt() else 0xA0FFFFFF.toInt())
            }
        }
    }

    fun hide() {
        val view = marker
        marker = null
        params = null
        placement = null
        hovered = null
        if (view != null) {
            view.visibility = View.GONE
            runCatching { wm.removeViewImmediate(view) }
        }
    }
}
