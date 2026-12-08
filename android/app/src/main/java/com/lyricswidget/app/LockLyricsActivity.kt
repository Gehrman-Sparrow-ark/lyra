package com.lyricswidget.app

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.content.ContextCompat

/** Opt-in lyrics card above keyguard; does not unlock or wake the phone. */
class LockLyricsActivity : Activity() {
    private val keyguard get() = getSystemService(KeyguardManager::class.java)
    private lateinit var card: LyricsCard
    private var receiving = false
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { finish() }
    }

    companion object {
        internal var visible: LockLyricsActivity? = null
            private set

        internal fun open(context: Context): Boolean {
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            if (keyguard?.isKeyguardLocked != true || visible != null) return false
            return runCatching {
                context.startActivity(Intent(context, LockLyricsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }.isSuccess
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setShowWhenLocked(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (!eligible()) { finish(); return }
        val layout = FrameLayout(this).apply { setBackgroundColor(0x63000000) }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), dp(26), dp(12), dp(12))
        }
        card = LyricsCard(this, lockDisplay = true).apply {
            onClose = { LyricsStore.dismiss(); finish() }
            onPrev = { LyricsStore.prev() }
            onNext = { LyricsStore.next() }
            onToggle = { LyricsStore.toggle() }
            onSeek = { f -> if (LyricsStore.length > 0) LyricsStore.seekTo(LyricsStore.length * f) }
        }
        panel.addView(card, LinearLayout.LayoutParams(-1, -2))
        panel.addView(Button(this).apply {
            text = "Back to lock screen"
            setOnClickListener { finish() }
        })
        layout.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        setContentView(layout)
        DisplayRefreshRate.apply(this)
        ContextCompat.registerReceiver(this, screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiving = true
    }

    override fun onResume() {
        super.onResume()
        if (!::card.isInitialized || !eligible()) { finish(); return }
        visible = this
        LyricsService.instance?.refresh()
    }

    override fun onPause() {
        if (visible === this) {
            visible = null
            LyricsService.instance?.refresh()
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (receiving) unregisterReceiver(screen)
        super.onDestroy()
    }

    private fun eligible() = Prefs.lockScreenWidget && Prefs.enabled && !LyricsStore.dismissed &&
        LyricsStore.hasPlayer && keyguard?.isKeyguardLocked == true &&
        LyricsService.instance?.isListening == true

    internal fun renderLock(state: CardState) {
        if (!eligible()) finish() else if (::card.isInitialized) card.render(state)
    }
}
