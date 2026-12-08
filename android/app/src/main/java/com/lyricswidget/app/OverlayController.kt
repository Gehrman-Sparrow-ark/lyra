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

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val nextLine = LyricsStore.tick()
            evaluate(nextLine || Prefs.showProgress)
            main.postDelayed(this, if ((card != null || LockLyricsActivity.visible != null) && LyricsStore.playing) 50 else 200)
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
    private fun screenH(): Int = ctx.resources.displayMetrics.heightPixels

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
        c.onClose = {
            visibility.reset()
            LyricsStore.dismiss()
        }
        c.onSync = { i -> LyricsStore.syncTo(i) }
        c.onPrev = { LyricsStore.prev() }
        c.onNext = { LyricsStore.next() }
        c.onToggle = { LyricsStore.toggle() }
        c.onSeek = { f -> if (LyricsStore.length > 0) LyricsStore.seekTo(LyricsStore.length * f) }
        c.onDragStart = {
            dragOx = lp?.x ?: 0
            dragOy = lp?.y ?: 0
        }
        c.onDrag = { dx, dy ->
            val p = lp
            val view = card
            if (p != null && view != null) {
                p.x = (dragOx + dx).roundToInt().coerceIn(-maxX(p.width), maxX(p.width))
                p.y = (dragOy + dy).roundToInt().coerceIn(0, (screenH() - view.height).coerceAtLeast(0))
                try { wm.updateViewLayout(view, p) } catch (e: Exception) { }
            }
        }
        c.onDragEnd = {
            val p = lp
            if (p != null) {
                val density = ctx.resources.displayMetrics.density
                Prefs.sp.edit()
                    .putInt("posX", (p.x / density).roundToInt())
                    .putInt("posY", (p.y / density).roundToInt())
                    .apply()
            }
        }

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

    private fun detach() {
        val c = card ?: return
        try { wm.removeView(c) } catch (e: Exception) { }
        card = null
        lp = null
    }

    /** Re-applies width and position (after rotation or a settings change). */
    fun relayout() {
        val c = card ?: return
        val p = lp ?: return
        place(p)
        try { wm.updateViewLayout(c, p) } catch (e: Exception) { }
    }

    private fun onPref(key: String?) {
        if (!running) return
        when (key) {
            "posX", "posY", "widthPct", "refreshRateHz" -> relayout()
            else -> {
                card?.rebuild()
                relayout()
                evaluate()
            }
        }
    }
}
