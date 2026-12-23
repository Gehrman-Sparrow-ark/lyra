package com.lyricswidget.app

import android.app.Notification
import android.service.notification.StatusBarNotification
import android.content.ComponentName
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import android.content.res.Configuration
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat

/**
 * Notification access is what lets the app read the active media session.
 * The system keeps this service alive, and it hosts the overlay and the media tracker.
 */
class LyricsService : NotificationListenerService() {
    private var tracker: MediaTracker? = null
    private var overlay: OverlayController? = null
    private val main = Handler(Looper.getMainLooper())
    private var screenRegistered = false
    private var mediaRefreshQueued = false
    private val mediaRefresh = Runnable {
        mediaRefreshQueued = false
        tracker?.refresh()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (tracker == null || sbn == null || sbn.packageName == packageName || mediaRefreshQueued) return
        // React to media-session notifications only, without reading message or notification text.
        if (sbn.notification.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true) {
            mediaRefreshQueued = true
            main.postDelayed(mediaRefresh, 50L)
        }
    }
    private val showLock = Runnable {
        if (Prefs.lockScreenWidget && Prefs.enabled && !LyricsStore.dismissed &&
            LyricsStore.hasPlayer && LyricsStore.playbackActive && Settings.canDrawOverlays(this) &&
            getSystemService(PowerManager::class.java)?.isInteractive == true) {
            LockLyricsActivity.open(this)
        }
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            main.removeCallbacks(showLock)
            refresh()
            if (intent.action == Intent.ACTION_SCREEN_ON) main.postDelayed(showLock, 220L)
        }
    }

    companion object {
        @Volatile
        var instance: LyricsService? = null

        fun reconnect(context: Context) {
            if (!Prefs.enabled || instance?.isListening == true ||
                context.packageName !in NotificationManagerCompat.getEnabledListenerPackages(context)) return
            try {
                requestRebind(ComponentName(context, LyricsService::class.java))
            } catch (_: IllegalStateException) {
                // The notification service is not ready.
            } catch (_: SecurityException) {
                // The user may have just revoked access.
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        LyricsStore.init(this)
        instance = this
    }

    override fun onListenerConnected() {
        startAll()
    }

    override fun onListenerDisconnected() {
        stopAll()
        reconnect(this)
    }

    override fun onDestroy() {
        stopAll()
        instance = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.relayout()
    }

    val isListening: Boolean get() = tracker != null

    fun refresh(rescan: Boolean = false) {
        if (rescan) tracker?.refresh()
        overlay?.evaluate()
    }

    internal fun localPlayback(controller: android.media.session.MediaController?) {
        tracker?.localPlayback(controller)
        overlay?.evaluate()
    }

    fun showWidgetNow(): Boolean {
        val controller = overlay ?: return false
        Prefs.enabled = true
        controller.showNow()
        return true
    }

    private fun startAll() {
        if (tracker != null) return
        tracker = MediaTracker(this).also { it.start() }
        overlay = OverlayController(this).also { it.start() }
        ContextCompat.registerReceiver(this, screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        screenRegistered = true
    }

    private fun stopAll() {
        main.removeCallbacks(showLock)
        main.removeCallbacks(mediaRefresh)
        mediaRefreshQueued = false
        if (screenRegistered) {
            unregisterReceiver(screen)
            screenRegistered = false
        }
        overlay?.stop()
        tracker?.stop()
        overlay = null
        tracker = null
    }
}
