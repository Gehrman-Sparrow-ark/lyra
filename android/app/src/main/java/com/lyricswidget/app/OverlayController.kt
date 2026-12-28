package com.lyricswidget.app

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.core.view.ViewCompat
import kotlin.math.roundToInt

/** Shows the lyrics card as a floating window pinned near the top of the screen. */
class OverlayController(private val ctx: Context) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val themed: Context = ContextThemeWrapper(ctx, R.style.Theme_Lyrics)
    private val main = Handler(Looper.getMainLooper())
    private var card: LyricsCard? = null
    private var lp: WindowManager.LayoutParams? = null
    private var running = false
    private val visibility = OverlayVisibility()


    private var dragOx = 0
    private var dragOy = 0
    private var dragWindowTopOffset = 0
    private val drag = OverlayDropSession()
    private val dropWindow = OverlayDropWindow(themed, wm)
    private var dragArea: OverlayDropWindow.DisplayArea? = null
    private var dragFingerX = Float.NaN
    private var dragFingerY = Float.NaN

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val nextLine = LyricsStore.tick()
            evaluate(nextLine || (!Prefs.lyricsOnly && Prefs.showProgress))
            main.postDelayed(this, if ((card != null || LockLyricsActivity.visible != null) && LyricsStore.playing) 50 else 200)
        }
    }
    private var styleQueued = false
    private val applyStyle = Runnable {
        styleQueued = false
        if (running) {
            card?.rebuild()
            relayout()
            evaluate()
        }
    }
    private val storeListener: () -> Unit = { evaluate() }
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> onPref(key) }

    fun start() {
        if (running) return
        running = true
        ctx.getSystemService(android.app.NotificationManager::class.java)?.cancel(17)
        if (LyricsStore.title.isNotBlank()) visibility.showNow()
        Prefs.sp.registerOnSharedPreferenceChangeListener(prefListener)
        LyricsStore.addListener(storeListener)
        main.post(ticker)
    }

    fun stop() {
        running = false
        visibility.reset()
        LockLyricsActivity.visible?.finish()
        main.removeCallbacksAndMessages(null)
        styleQueued = false
        Prefs.sp.unregisterOnSharedPreferenceChangeListener(prefListener)
        LyricsStore.removeListener(storeListener)
        detach()
    }

    private fun canDraw(): Boolean = Settings.canDrawOverlays(ctx)

    fun showNow() {
        visibility.showNow()
        LyricsStore.undismiss()
    }

    fun evaluate(render: Boolean = true) {
        if (!running) return
        val s = LyricsStore
        val eligible = visibility.shouldShow(
            now = SystemClock.elapsedRealtime(),
            enabled = Prefs.enabled,
            canDraw = canDraw(),
            dismissed = s.dismissed,
            hasTrack = s.hasPlayer,
            playbackActive = s.playbackActive,
            hasLyricsOrLoading = s.lines.isNotEmpty() || s.busy,
            hideNoLyrics = Prefs.hideNoLyrics,
            hideWhenPaused = Prefs.hideWhenPaused
        )
        val locked = ctx.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
        val lockCard = LockLyricsActivity.visible
        if (!eligible || !locked || !Prefs.lockScreenWidget) lockCard?.finish()
        else if (render) lockCard?.renderLock(cardState())
        if (eligible && !locked && !s.pickerOpen) {
            val wasAttached = card != null
            attach()
            if (render || !wasAttached) card?.render(cardState())
        } else {
            detach()
        }
    }

    private fun cardState(): CardState {
        val s = LyricsStore
        return if (s.hasPlayer || (!s.playbackActive && s.title.isNotBlank())) {
            CardState(
                s.title, s.artist, s.art, s.lines, s.idx, s.status, s.playing, s.curPos(), s.length,
                canOpenPlayer = s.mediaController != null
            )
        } else {
            val status = when {
                s.starting -> "Playback is starting…"
                s.playing -> "Waiting for song info…"
                else -> "Press Play in your music app"
            }
            CardState(ctx.getString(R.string.app_name), "", null, emptyList(), -1, status, s.playing, 0.0, 0.0)
        }
    }

    private fun screenW(): Int = ctx.resources.displayMetrics.widthPixels

    private fun maxX(width: Int): Int = ((screenW() - width) / 2).coerceAtLeast(0)

    @Suppress("DEPRECATION")
    private fun place(p: WindowManager.LayoutParams) {
        DisplayRefreshRate.apply(p, card?.display ?: wm.defaultDisplay)
        p.width = (screenW() * Prefs.widthPct / 100f).roundToInt()
        p.x = ctx.dp(Prefs.posX).coerceIn(-maxX(p.width), maxX(p.width))
        p.y = if (Prefs.posY >= 0) ctx.dp(Prefs.posY) else statusBarHeightPx(ctx) + ctx.dp(12)
    }

    private fun attach() {
        if (card != null) return
        val c = LyricsCard(themed)
        c.onPicker = { launch(Intent(ctx, PickerActivity::class.java)) }
        c.onOpenApp = {
            launch(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        c.onOpenPlayer = { openPlayer() }
        c.onReload = { LyricsStore.reload() }
        ViewCompat.addAccessibilityAction(c, ctx.getString(R.string.hide_floating_lyrics)) { _, _ ->
            dismissWidget()
            true
        }
        c.onSync = { i -> LyricsStore.syncTo(i) }
        c.onPrev = { LyricsStore.prev() }
        c.onNext = { LyricsStore.next() }
        c.onToggle = { LyricsStore.toggle() }
        c.onSeek = { f -> if (LyricsStore.length > 0) LyricsStore.seekTo(LyricsStore.length * f) }
        c.onDragStart = { beginDrag(c) }
        c.onDrag = { dx, dy, x, y -> moveDrag(c, dx, dy, x, y) }
        c.onDragEnd = { x, y -> finishDrag(x, y) }
        c.onDragCancel = { cancelDrag(restore = true) }

        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        place(p)
        try {
            wm.addView(c, p)
            card = c
            lp = p
        } catch (e: Exception) {
            card = null
            lp = null
        }
    }

    private fun launch(intent: Intent): Boolean = runCatching {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    private fun openPlayer() {
        val controller = LyricsStore.mediaController ?: return
        val playerPackage = controller.packageName
        val options = if (Build.VERSION.SDK_INT >= 34) {
            // This only runs after a tap on the cover of our visible overlay.
            ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            ).toBundle()
        } else null
        val sessionActivity = runCatching { controller.sessionActivity }.getOrNull()
        if (sessionActivity != null && sessionActivity.creatorPackage == playerPackage &&
            (Build.VERSION.SDK_INT < 31 || sessionActivity.isActivity) &&
            runCatching { ctx.startIntentSender(sessionActivity.intentSender, null, 0, 0, 0, options) }.isSuccess) {
            return
        }
        // Some players don't publish a session activity. Android 13+ offers a launcher IntentSender
        // that doesn't require enumerating installed packages.
        if (Build.VERSION.SDK_INT >= 33 && runCatching {
                val sender = ctx.packageManager.getLaunchIntentSenderForPackage(playerPackage)
                ctx.startIntentSender(sender, null, 0, 0, 0, options)
            }.isSuccess
        ) return
        if (launch(Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(playerPackage)
            addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        })) return
        Toast.makeText(ctx, "Couldn't open this music player", Toast.LENGTH_SHORT).show()
    }

    private fun beginDrag(c: LyricsCard) {
        val p = lp ?: return
        if (Prefs.lockPos || card !== c) return
        val area = runCatching { dropWindow.displayArea(c) }.getOrElse {
            c.cancelGesture()
            return
        }
        val where = IntArray(2)
        c.getLocationOnScreen(where)
        dragOx = p.x
        dragOy = p.y
        dragWindowTopOffset = where[1] - p.y
        dragArea = area
        drag.start()
        // Show the independent bottom window as soon as the gesture crosses
        // the drag threshold; we don't have to wait for a second MOVE event.
        dropWindow.show(area) { updateDropHighlight() }
    }

    private fun moveDrag(c: LyricsCard, dx: Float, dy: Float, x: Float, y: Float) {
        val p = lp ?: return
        if (!drag.active || card !== c) return
        val area = dragArea ?: return
        if (Prefs.lockPos || !dx.isFinite() || !dy.isFinite() || !x.isFinite() || !y.isFinite()) {
            c.cancelGesture()
            return
        }
        val minY = (area.safe.top - dragWindowTopOffset).coerceAtLeast(0)
        val maxY = (area.safe.bottom - c.height - dragWindowTopOffset).coerceAtLeast(minY)
        val px = (dragOx + dx).roundToInt().coerceIn(-maxX(p.width), maxX(p.width))
        val py = (dragOy + dy).roundToInt().coerceIn(minY, maxY)
        if (p.x != px || p.y != py) {
            p.x = px
            p.y = py
            if (runCatching { wm.updateViewLayout(c, p) }.isFailure) {
                c.cancelGesture()
                return
            }
        }
        dragFingerX = x
        dragFingerY = y
        updateDropHighlight()
    }

    private fun updateDropHighlight() {
        val area = dragArea ?: return
        drag.update(dragFingerX, dragFingerY, dropWindow.hitBounds(area.safe))
        dropWindow.highlight(drag.hovered)
    }

    private fun finishDrag(x: Float, y: Float) {
        if (!drag.active) return
        val c = card
        val area = dragArea
        // Rotate, change display, or bring up a keyboard mid-gesture: don't
        // accept a hit on a marker drawn using the previous window geometry.
        val current = c?.let { runCatching { dropWindow.displayArea(it) }.getOrNull() }
        if (Prefs.lockPos || current == null || current != area || !x.isFinite() || !y.isFinite()) {
            cancelDrag(restore = true)
            return
        }
        val target = dropWindow.hitBounds(current.safe)
        val outcome = drag.release(x, y, target)
        dropWindow.hide()
        dragArea = null
        dragFingerX = Float.NaN
        dragFingerY = Float.NaN
        when (outcome) {
            OverlayDropResult.IGNORE -> Unit
            OverlayDropResult.DISMISS -> dismissWidget()
            OverlayDropResult.MOVE -> lp?.let { p ->
                val density = ctx.resources.displayMetrics.density
                Prefs.sp.edit().putInt("posX", (p.x / density).roundToInt())
                    .putInt("posY", (p.y / density).roundToInt()).apply()
            }
        }
    }

    private fun dismissWidget() {
        cancelDrag(restore = false)
        visibility.reset()
        LyricsStore.dismiss()
    }

    private fun cancelDrag(restore: Boolean) {
        val wasDragging = drag.cancel()
        dropWindow.hide()
        dragArea = null
        dragFingerX = Float.NaN
        dragFingerY = Float.NaN
        val c = card
        val p = lp
        if (restore && wasDragging && c != null && p != null) {
            p.x = dragOx
            p.y = dragOy
            runCatching { wm.updateViewLayout(c, p) }
        }
    }

    private fun detach() {
        cancelDrag(restore = false)
        val c = card ?: return
        card = null
        lp = null
        c.cancelGesture()
        runCatching { wm.removeView(c) }
    }

    /** Re-applies width and position (after rotation or a settings change). */
    fun relayout() {
        val c = card ?: return
        val p = lp ?: return
        c.cancelGesture()
        place(p)
        runCatching { wm.updateViewLayout(c, p) }
    }

    private fun onPref(key: String?) {
        if (!running) return
        when (key) {
            "posX", "posY", "widthPct", "refreshRateHz" -> relayout()
            "lockPos" -> {
                card?.cancelGesture()
                if (Prefs.lyricsOnly) card?.rebuild()
            }
            "preferredPlayers", "preferredPlayer", "addedPlayers", "historyView", "saveHistory",
            "autoUpdate", "appMode", "appAccent", "appBackdrop", "appGlassBackdrop", "whiteLogo" -> Unit
            else -> {
                if (!styleQueued) {
                    styleQueued = true
                    main.postDelayed(applyStyle, 16L)
                }
            }
        }
    }
}
