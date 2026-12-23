package com.lyricswidget.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat

/** Everything the card needs to draw one frame. */
class CardState(
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val lines: List<Line>,
    val idx: Int,
    val status: String,
    val playing: Boolean,
    val pos: Double,
    val length: Double,
    val canOpenPlayer: Boolean = false
)

/** Thin seek bar, drawn by hand so it matches the card colours. */
class SeekBarView(ctx: Context) : View(ctx) {
    var fraction = 0f
        set(v) { field = v; invalidate() }
    var ink = Color.WHITE
    var onSeek: ((Float) -> Unit)? = null
    var dragging = false
        private set
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val h = context.dp(4).toFloat()
        val cy = height / 2f
        paint.color = ink.withAlpha(0.25f)
        c.drawRoundRect(0f, cy - h / 2, width.toFloat(), cy + h / 2, h / 2, h / 2, paint)
        val x = width * fraction.coerceIn(0f, 1f)
        paint.color = ink
        c.drawRoundRect(0f, cy - h / 2, x, cy + h / 2, h / 2, h / 2, paint)
        c.drawCircle(x, cy, context.dp(6).toFloat(), paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (onSeek == null || width == 0) return false
        val f = (e.x / width).coerceIn(0f, 1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                fraction = f
            }
            MotionEvent.ACTION_MOVE -> if (dragging) fraction = f
            MotionEvent.ACTION_UP -> {
                if (dragging) onSeek?.invoke(f)
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }
}

/**
 * The lyrics card: album art, title, a few lyric lines, optional progress and buttons.
 * Used both in the floating overlay and in the settings preview. Looks are read from [Prefs].
 */
class LyricsCard(ctx: Context, private val lockDisplay: Boolean = false) : LinearLayout(ctx) {
    var onPicker: (() -> Unit)? = null
    var onOpenApp: (() -> Unit)? = null
        set(value) {
            field = value
            if (value == null) {
                ViewCompat.removeAccessibilityAction(this, AccessibilityActionCompat.ACTION_CLICK.id)
            } else {
                ViewCompat.replaceAccessibilityAction(this, AccessibilityActionCompat.ACTION_CLICK, "Open Lyrics Widget") { _, _ ->
                    value()
                    true
                }
            }
        }
    var onOpenPlayer: (() -> Unit)? = null
    var onReload: (() -> Unit)? = null
    var onSync: ((Int) -> Unit)? = null
    var onPrev: (() -> Unit)? = null
    var onToggle: (() -> Unit)? = null
    var onNext: (() -> Unit)? = null
    var onSeek: ((Float) -> Unit)? = null
    var onDragStart: (() -> Unit)? = null
    var onDrag: ((Float, Float, Float, Float) -> Unit)? = null
    var onDragEnd: ((Float, Float) -> Unit)? = null
    var onDragCancel: (() -> Unit)? = null

    private var last: CardState? = null
    private var ink = Color.WHITE
    private var bgDrawable = GradientDrawable()
    private var gripDrawable: GradientDrawable? = null
    private val iconButtons = mutableListOf<ImageView>()
    private var lyricsBox: LyricsWaveView? = null
    private var artView: ImageView? = null
    private var titleView: TextView? = null
    private var artistView: TextView? = null
    private var seek: SeekBarView? = null
    private var timeLeft: TextView? = null
    private var timeRight: TextView? = null
    private var playBtn: ImageView? = null

    private var artShown: Bitmap? = null
    private var artDirty = true
    private var bgArt: Bitmap? = null
    private var downX = 0f
    private val seekHandler: (Float) -> Unit = { f -> onSeek?.invoke(f) }
    private var downY = 0f
    private var dragCandidate = false
    private var movingCard = false
    private val configuration = ViewConfiguration.get(context)
    private val touchSlop = configuration.scaledTouchSlop
    private val freeAreaTap = FreeAreaTap(ViewConfiguration.getDoubleTapTimeout(), configuration.scaledDoubleTapSlop)
    private var ownDown = false
    private var tapCandidate = false
    private var lastPlaying: Boolean? = null

    private fun d(v: Number): Int = context.dp(v)

    init {
        rebuild()
    }

    // ---- colours ----
    private fun recolor(colors: WidgetColors) {
        if (appAppearance == LyraAppearance.CLASSIC) {
            bgDrawable.setColor(colors.background.withAlpha(Prefs.bgOpacity / 100f))
        } else {
            bgDrawable = appAppearance.surface(context, colors.background, colors.ink, Prefs.radius, Prefs.bgOpacity / 100f)
            background = bgDrawable
        }
        if (ink == colors.ink) return
        ink = colors.ink
        gripDrawable?.setColor(ink.withAlpha(0.3f))
        titleView?.setTextColor(ink)
        artistView?.setTextColor(ink.withAlpha(0.65f))
        timeLeft?.setTextColor(ink.withAlpha(0.65f))
        timeRight?.setTextColor(ink.withAlpha(0.65f))
        (artView?.background as? GradientDrawable)?.setColor(ink.withAlpha(0.12f))
        if (artShown == null) artView?.setColorFilter(ink.withAlpha(0.6f))
        seek?.let { it.ink = ink; it.invalidate() }
        lyricsBox?.setInk(ink)
        for (button in iconButtons) {
            button.setColorFilter(ink.withAlpha(0.75f))
            (button.background as? RippleDrawable)?.setColor(ColorStateList.valueOf(ink.withAlpha(0.2f)))
        }
    }

    // ---- layout ----
    private fun iconButton(res: Int, size: Int, pad: Int, onClick: () -> Unit): ImageView =
        ImageView(context).apply {
            setImageDrawable(themedIcon(context, res))
            setColorFilter(ink.withAlpha(0.75f))
            setPadding(pad, pad, pad, pad)
            background = RippleDrawable(ColorStateList.valueOf(ink.withAlpha(0.2f)), null, null)
            layoutParams = LinearLayout.LayoutParams(size, size)
            setOnClickListener { onClick() }
            iconButtons.add(this)
        }

    fun rebuild() {
        cancelGesture()
        removeAllViews()
        iconButtons.clear()
        freeAreaTap.reset()
        lastPlaying = null
        orientation = VERTICAL
        val scale = Prefs.textScale / 100f
        val colors = widgetColors(last?.art)
        ink = colors.ink

        bgDrawable = if (appAppearance == LyraAppearance.CLASSIC) GradientDrawable().apply {
            cornerRadius = d(Prefs.radius).toFloat()
            setColor(colors.background.withAlpha(Prefs.bgOpacity / 100f))
        } else appAppearance.surface(context, colors.background, colors.ink, Prefs.radius, Prefs.bgOpacity / 100f)
        background = bgDrawable
        clipToOutline = true
        bgArt = last?.art
        artDirty = true

        // Dragging is handled by the card itself, including presses on lyric rows.
        // Compact modes therefore need no decorative grip or extra grab space.
        gripDrawable = null
        val zone = LinearLayout(context).apply { orientation = VERTICAL }
        if (!Prefs.lyricsOnly && Prefs.visibleLines != 1) {
            val gripWrap = FrameLayout(context)
            val grip = View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 100f
                    setColor(ink.withAlpha(0.3f))
                    gripDrawable = this
                }
            }
            gripWrap.addView(grip, FrameLayout.LayoutParams(d(36), d(4), Gravity.CENTER))
            zone.addView(gripWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, d(28)))
        }

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(12), 0, d(6), 0)
        }
        artView = null
        titleView = null
        artistView = null
        if (!Prefs.lyricsOnly && Prefs.showArt) {
            val iv = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, d(10).toFloat())
                    }
                }
                clipToOutline = true
                background = GradientDrawable().apply { setColor(ink.withAlpha(0.12f)) }
                setOnClickListener { onOpenPlayer?.invoke() }
                isClickable = false
            }
            header.addView(iv, LinearLayout.LayoutParams(d(40), d(40)).apply { marginEnd = d(10) })
            artView = iv
        }
        val texts = LinearLayout(context).apply { orientation = VERTICAL }
        if (!Prefs.lyricsOnly && Prefs.showTitle) {
            val t = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ink)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val a = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ink.withAlpha(0.65f))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            texts.addView(t)
            texts.addView(a)
            titleView = t
            artistView = a
        }
        header.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (!Prefs.lyricsOnly && !lockDisplay) {
            header.addView(iconButton(R.drawable.ic_list, d(34), d(7)) { onPicker?.invoke() })
            header.addView(iconButton(R.drawable.ic_refresh, d(34), d(7)) { onReload?.invoke() })
        }
        if (!Prefs.lyricsOnly) {
            if (artView != null || titleView != null || !lockDisplay)
                zone.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (zone.childCount > 0)
                addView(zone, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        lyricsBox = LyricsWaveView(context, ink, scale, Prefs.visibleLines, Prefs.alignLeft) {
            if (!Prefs.lyricsOnly) onSync?.invoke(it)
        }.also {
            addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, it.viewportHeight))
        }

        // Progress
        seek = null
        timeLeft = null
        timeRight = null
        if (!Prefs.lyricsOnly && Prefs.showProgress) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(d(16), d(2), d(16), 0)
            }
            val tl = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(ink.withAlpha(0.65f))
            }
            val tr = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(ink.withAlpha(0.65f))
            }
            val sb = SeekBarView(context).apply {
                ink = this@LyricsCard.ink
                onSeek = { f -> this@LyricsCard.onSeek?.invoke(f) }
            }
            row.addView(tl)
            row.addView(sb, LinearLayout.LayoutParams(0, d(20), 1f).apply { marginStart = d(8); marginEnd = d(8) })
            row.addView(tr)
            addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            seek = sb
            timeLeft = tl
            timeRight = tr
        }

        // Playback buttons
        playBtn = null
        if (!Prefs.lyricsOnly && Prefs.showControls) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, d(2), 0, 0)
            }
            val gap = d(18)
            row.addView(iconButton(R.drawable.ic_prev, d(46), d(10)) { onPrev?.invoke() },
                LinearLayout.LayoutParams(d(46), d(46)).apply { marginEnd = gap })
            val pb = iconButton(R.drawable.ic_pause, d(52), d(12)) { onToggle?.invoke() }
            row.addView(pb, LinearLayout.LayoutParams(d(52), d(52)))
            row.addView(iconButton(R.drawable.ic_next, d(46), d(10)) { onNext?.invoke() },
                LinearLayout.LayoutParams(d(46), d(46)).apply { marginStart = gap })
            addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            playBtn = pb
        }

        addView(View(context), LinearLayout.LayoutParams(1, d(8)))
        last?.let { render(it) }
    }

    // Buttons and seek keep their own gestures. Album art and lyrics still
    // handle taps, but the card takes those gestures if the finger drags.
    private fun onControl(v: View, x: Float, y: Float): Boolean {
        if (v.visibility != View.VISIBLE) return false
        if (v is SeekBarView || (v is ImageView && v !== artView && v.isClickable)) {
            val xy = IntArray(2)
            v.getLocationOnScreen(xy)
            return x >= xy[0] && x < xy[0] + v.width && y >= xy[1] && y < xy[1] + v.height
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) if (onControl(v.getChildAt(i), x, y)) return true
        }
        return false
    }

    private fun startGesture(e: MotionEvent) {
        if (movingCard) cancelGesture()
        downX = e.rawX
        downY = e.rawY
        dragCandidate = onDrag != null && !Prefs.lockPos && !onControl(this, downX, downY)
    }

    private fun moveGesture(e: MotionEvent): Boolean {
        if (!dragCandidate) return false
        if (e.pointerCount != 1 || Prefs.lockPos) {
            cancelGesture()
            return false
        }
        val dx = e.rawX - downX
        val dy = e.rawY - downY
        if (!movingCard && crossedOverlaySlop(dx, dy, touchSlop)) {
            movingCard = true
            tapCandidate = false
            freeAreaTap.reset()
            onDragStart?.invoke()
        }
        if (movingCard) onDrag?.invoke(dx, dy, e.rawX, e.rawY)
        return movingCard
    }

    internal fun cancelGesture() {
        val wasMoving = movingCard
        dragCandidate = false
        movingCard = false
        tapCandidate = false
        freeAreaTap.reset()
        if (wasMoving) onDragCancel?.invoke()
    }

    override fun onDetachedFromWindow() {
        cancelGesture()
        super.onDetachedFromWindow()
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> startGesture(e)
            MotionEvent.ACTION_MOVE -> return moveGesture(e)
            MotionEvent.ACTION_UP -> if (!movingCard) dragCandidate = false
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelGesture()
        }
        return false
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) ownDown = false
        if (e.actionMasked == MotionEvent.ACTION_CANCEL || e.actionMasked == MotionEvent.ACTION_POINTER_DOWN)
            cancelGesture()
        val handled = super.dispatchTouchEvent(e)
        // If a child (cover, action button, seek bar or lyric) owned this press, don't count it.
        if (e.actionMasked == MotionEvent.ACTION_DOWN && !ownDown) freeAreaTap.reset()
        return handled
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (onDrag == null && onOpenApp == null) return super.onTouchEvent(e) // settings preview
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                ownDown = true
                startGesture(e)
                tapCandidate = onOpenApp != null
                return dragCandidate || tapCandidate
            }
            MotionEvent.ACTION_MOVE -> {
                if (crossedOverlaySlop(e.rawX - downX, e.rawY - downY, touchSlop) || e.pointerCount != 1) {
                    tapCandidate = false
                    freeAreaTap.reset()
                }
                moveGesture(e)
            }
            MotionEvent.ACTION_UP -> {
                val wasMoving = movingCard
                if (wasMoving && (Prefs.lockPos || e.pointerCount != 1)) {
                    cancelGesture()
                    return true
                }
                val isTap = tapCandidate && !wasMoving && !crossedOverlaySlop(e.rawX - downX, e.rawY - downY, touchSlop)
                val open = isTap && freeAreaTap.onTap(e.downTime, e.eventTime, downX, downY)
                if (!isTap) freeAreaTap.reset()
                if (wasMoving) onDrag?.invoke(e.rawX - downX, e.rawY - downY, e.rawX, e.rawY)
                tapCandidate = false
                dragCandidate = false
                movingCard = false
                if (wasMoving) onDragEnd?.invoke(e.rawX, e.rawY)
                if (open) onOpenApp?.invoke()
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelGesture()
        }
        return true
    }

    // ---- drawing a frame ----
    fun render(s: CardState) {
        last = s

        if (s.art !== bgArt) {
            bgArt = s.art
            recolor(widgetColors(s.art))
        }

        val title = s.title.ifEmpty { "Nothing playing" }
        titleView?.let { if (it.text != title) it.text = title }
        artistView?.let { if (it.text != s.artist) it.text = s.artist }

        val iv = artView
        iv?.let {
            val clickable = onOpenPlayer != null && s.canOpenPlayer
            if (it.isClickable != clickable) it.isClickable = clickable
            if (it.isFocusable != clickable) it.isFocusable = clickable
            val label = if (clickable) "Open music player" else null
            if (it.contentDescription != label) it.contentDescription = label
        }
        if (iv != null && (artDirty || s.art !== artShown)) {
            artDirty = false
            artShown = s.art
            if (s.art != null) {
                iv.setPadding(0, 0, 0, 0)
                iv.clearColorFilter()
                iv.setImageBitmap(s.art)
            } else {
                iv.setPadding(d(10), d(10), d(10), d(10))
                iv.setImageDrawable(themedIcon(context, R.drawable.ic_note))
                iv.setColorFilter(ink.withAlpha(0.6f))
            }
        }

        lyricsBox?.render(s.lines, s.idx, if (Prefs.lyricsOnly) "" else s.status)

        val sb = seek
        if (sb != null) {
            if (!sb.dragging) sb.fraction = if (s.length > 0) (s.pos / s.length).toFloat() else 0f
            val currentTime = fmtTime(s.pos)
            val totalTime = if (s.length > 0) fmtTime(s.length) else "--:--"
            timeLeft?.let { if (it.text != currentTime) it.text = currentTime }
            timeRight?.let { if (it.text != totalTime) it.text = totalTime }
            sb.onSeek = if (s.length > 0) seekHandler else null
        }
        if (lastPlaying != s.playing) {
            lastPlaying = s.playing
            playBtn?.setImageDrawable(
                themedIcon(context, if (s.playing) R.drawable.ic_pause else R.drawable.ic_play)
            )
        }
    }
}
