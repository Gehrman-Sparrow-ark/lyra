package com.lyricswidget.app

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/** Follows the active media session (Spotify, YouTube Music, browsers...) and feeds [LyricsStore]. */
class MediaTracker(ctx: Context) {
    private val ownPackage = ctx.packageName
    private var localAudio: MediaController? = null
    private val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val listener = ComponentName(ctx, LyricsService::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var attached: MediaController? = null
    private var meta: MediaMetadata? = null
    private var state: PlaybackState? = null
    private val yMusicClock = YMusicClock()
    private val transition = TrackTransition()
    private val settlePosition = Runnable { if (!refreshPending) publish() }
    private var yMusicTrack: Triple<String?, String, String>? = null
    // Some players briefly clear metadata between callbacks. Don't cancel a
    // usable session (or its pending lookup) until the gap has settled.
    private var hadTitle = false
    private var waitingForTitle = false
    private val missingTitle = Runnable {
        waitingForTitle = false
        val controller = attached ?: return@Runnable
        meta = controller.metadata
        state = controller.playbackState
        publish(allowTitleGrace = false)
    }
    private var refreshPending = false
    private var artworkChanged = false
    private val refreshSnapshot = Runnable {
        refreshPending = false
        val controller = attached ?: return@Runnable
        val force = artworkChanged
        artworkChanged = false
        updateFrom(controller, readMetadata = true, force = force)
    }
    private val yMusicTick = object : Runnable {
        override fun run() {
            val controller = attached ?: return
            if (!running || !isYMusicPackage(controller.packageName)) return
            // Playback and in-player seeks can be updated while Lyrics Widget is in the
            // background. Refresh timing faster without polling artwork or the session list.
            if (!refreshPending) updateFrom(controller, readMetadata = false)
            handler.postDelayed(this, 500L)
        }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        repick(list)
    }

    private var callback: MediaController.Callback? = null

    private fun callbackFor(controller: MediaController) = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            if (attached !== controller) return
            artworkChanged = true
            queueSnapshot()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            if (attached === controller) queueSnapshot()
        }

        override fun onSessionDestroyed() {
            if (attached === controller) poll(false)
        }
    }

    private fun queueSnapshot() {
        // Read the current state, not queued callback payloads from a previous track.
        if (refreshPending) return
        refreshPending = true
        handler.postDelayed(refreshSnapshot, 60L)
    }

    fun start() {
        if (running) return
        running = true
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, listener, handler)
        } catch (e: SecurityException) {
            // Notification access not granted yet.
        }
        poll(true)
    }

    fun stop() {
        running = false
        handler.removeCallbacksAndMessages(null)
        try { msm.removeOnActiveSessionsChangedListener(sessionsListener) } catch (e: Exception) { }
        detach()
        LyricsStore.noPlayer()
    }

    private fun poll(loop: Boolean) {
        if (!running) return
        val list = try {
            msm.getActiveSessions(listener)
        } catch (e: SecurityException) {
            emptyList<MediaController>()
        }
        repick(list)
        if (loop) handler.postDelayed({ poll(true) }, 1500)
    }

    fun refresh() = poll(false)

    internal fun localPlayback(controller: MediaController?) {
        localAudio = controller
        refresh()
    }

    private fun isStarting(state: Int?): Boolean =
        state == PlaybackState.STATE_BUFFERING || state == PlaybackState.STATE_CONNECTING

    private fun MediaMetadata?.usableTitle(): String =
        this?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?: this?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.takeIf { it.isNotBlank() }.orEmpty()

    private fun repick(list: List<MediaController>?) {
        if (!running) return
        val choices = listOfNotNull(localAudio) + list.orEmpty().filterNot { it.packageName == ownPackage }
        val candidates = JSONArray()
        choices.forEach { c ->
            val status = c.playbackState?.state
            candidates.put(JSONObject().put("local", c === localAudio)
                .put("playing", status == PlaybackState.STATE_PLAYING).put("starting", isStarting(status))
                .put("titled", c.metadata.usableTitle().isNotEmpty())
                .put("attached", c.sessionToken == attached?.sessionToken))
        }
        val best = (NativeLyrics.call("pickSession", "choices" to candidates) as? Number)?.toInt()
            ?.let(choices::getOrNull)
        if (best == null) {
            detach()
            LyricsStore.noPlayer()
            return
        }
        if (attached?.sessionToken != best.sessionToken) {
            attach(best)
        } else {
            if (!refreshPending) attached?.let { updateFrom(it, readMetadata = true) }
        }
    }

    private fun updateFrom(controller: MediaController, readMetadata: Boolean, force: Boolean = false) {
        // Recover playback and title updates if a controller callback is missed.
        val freshMeta = if (readMetadata) controller.metadata else meta
        val fresh = controller.playbackState
        val old = state
        if (force || freshMeta != meta || fresh?.state != old?.state || fresh?.position != old?.position ||
            fresh?.lastPositionUpdateTime != old?.lastPositionUpdateTime ||
            fresh?.playbackSpeed != old?.playbackSpeed) {
            meta = freshMeta
            state = fresh
            publish()
        }
    }

    private fun attach(c: MediaController) {
        detach()
        attached = c
        callback = callbackFor(c).also { c.registerCallback(it, handler) }
        meta = c.metadata
        state = c.playbackState
        LyricsStore.mediaController = c
        publish()
        if (isYMusicPackage(c.packageName)) handler.postDelayed(yMusicTick, 500L)
    }

    private fun detach() {
        handler.removeCallbacks(missingTitle)
        waitingForTitle = false
        hadTitle = false
        handler.removeCallbacks(refreshSnapshot)
        handler.removeCallbacks(settlePosition)
        transition.reset()
        handler.removeCallbacks(yMusicTick)
        refreshPending = false
        artworkChanged = false
        yMusicTrack = null
        yMusicClock.reset()
        callback?.let { cb ->
            try { attached?.unregisterCallback(cb) } catch (_: Exception) { }
        }
        callback = null
        SongHistory.endTrack()
        attached = null
        meta = null
        state = null
        LyricsStore.mediaController = null
    }

    private fun publish(allowTitleGrace: Boolean = true) {
        val controller = attached ?: return
        val m = meta
        val title = m.usableTitle()
        if (title.isEmpty() && allowTitleGrace && LyricsStore.hasPlayer &&
            LyricsStore.mediaController === controller && hadTitle) {
            if (!waitingForTitle) {
                waitingForTitle = true
                handler.postDelayed(missingTitle, 450L)
            }
            return
        }
        handler.removeCallbacks(missingTitle)
        waitingForTitle = false
        hadTitle = title.isNotEmpty()
        val artist = m?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
            ?: m?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }
            ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)?.takeIf { it.isNotBlank() }.orEmpty()
        val art = m?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: m?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val dur = (m?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L) / 1000.0

        val s = state
        val playing = s?.state == PlaybackState.STATE_PLAYING
        if (playing && controller.packageName != ownPackage && Prefs.saveHistory) SongHistory.observe(title, artist,
            m?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(), controller.packageName,
            m?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty(), art,
            m?.getString(MediaMetadata.METADATA_KEY_ART_URI)
                ?: m?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI),
            m?.getString(MediaMetadata.METADATA_KEY_MEDIA_URI))
        val usingYMusic = isYMusicPackage(controller.packageName)
        if (usingYMusic) {
            val key = Triple(m?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID), title, artist)
            if (title.isNotEmpty() && key != yMusicTrack) {
                yMusicTrack = key
                yMusicClock.reset()
            }
        }
        val speed = s?.playbackSpeed?.takeIf { it.isFinite() && it > 0f }?.toDouble()
            ?: if (usingYMusic) yMusicClock.lastRate else 1.0
        val now = SystemClock.elapsedRealtime()
        val track = listOf(m?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty(), title, artist)
        val sample = s?.let { TrackTransition.Sample(it.lastPositionUpdateTime, it.position, it.state) }
        val fresh = transition.usable(track, sample, now)
        if (!fresh && sample != null && title.isNotEmpty()) {
            handler.removeCallbacks(settlePosition)
            handler.postDelayed(settlePosition, 350L)
        } else {
            handler.removeCallbacks(settlePosition)
        }
        val estimated = if (!fresh) null else if (usingYMusic) {
            yMusicClock.observe(s?.position ?: -1L, s?.lastPositionUpdateTime ?: 0L, now,
                playing, isStarting(s?.state), speed)
        } else if (s != null && s.position >= 0) {
            estimatePosition(s.position, s.lastPositionUpdateTime, now, playing, speed)
        } else null
        val known = estimated != null
        val pos = (estimated ?: 0.0).coerceIn(0.0, if (dur > 0.0) dur else Double.POSITIVE_INFINITY)
        LyricsStore.onMedia(title.isNotEmpty(), title, artist, art, dur, pos, known, playing, speed,
            isStarting(s?.state), m?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(),
            m?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty())
    }
}
