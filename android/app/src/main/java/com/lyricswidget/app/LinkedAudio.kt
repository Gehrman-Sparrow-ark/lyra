package com.lyricswidget.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper

/** Activity-owned playback of one user-chosen file. Never launches an external player. */
internal class LinkedAudio(context: Context, private val changed: () -> Unit) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attrs).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ if (it < 0) pause() }, main).build()
    private var ownsFocus = false
    private var player: MediaPlayer? = null
    private var session: MediaSession? = null
    private var ready = false
    var song: PlayedSong? = null
        private set
    val playing: Boolean get() = ready && runCatching { player?.isPlaying == true }.getOrDefault(false)
    val controller: MediaController? get() = session?.controller
    val prepared get() = ready

    fun start(track: PlayedSong, uri: Uri, failed: () -> Unit) {
        when (AndroidDomain.value("linkedStart", "requested" to track.catalogId,
            "current" to song?.catalogId, "hasPlayer" to (player != null), "ready" to ready,
            "playing" to playing) as String) {
            "resume" -> { resume(); return }
            "unchanged" -> return
        }
        stop()
        val mp = MediaPlayer()
        player = mp
        song = track
        mp.setAudioAttributes(attrs)
        mp.setOnPreparedListener {
            if (player !== mp) return@setOnPreparedListener
            ready = true
            session = MediaSession(app, "LyraLinkedAudio").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() { resume() }
                    override fun onPause() { pause() }
                    override fun onStop() { stop() }
                    override fun onSeekTo(pos: Long) {
                        if (ready && player === mp) runCatching {
                            val target = AndroidDomain.value("linkedSeek", "position" to pos,
                                "duration" to mp.duration) as Number
                            mp.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST)
                            publish()
                        }
                    }
                }, main)
                setMetadata(MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, track.catalogId)
                    .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, track.artist)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, mp.duration.toLong()).build())
                isActive = true
            }
            if (!resume()) { stop(); failed() }
        }
        mp.setOnSeekCompleteListener { if (player === mp) publish() }
        mp.setOnCompletionListener { if (player === mp) stop() }
        mp.setOnErrorListener { _, _, _ ->
            if (player === mp) { stop(); failed() }
            true
        }
        if (runCatching { mp.setDataSource(app, uri); mp.prepareAsync() }.isFailure) {
            stop()
            failed()
        } else changed()
    }

    fun toggle() { if (playing) pause() else resume() }

    private fun resume(): Boolean {
        val mp = player ?: return false
        if (!ready) return false
        if (!ownsFocus) {
            ownsFocus = audio?.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!ownsFocus) return false
        }
        val started = runCatching { mp.start() }.isSuccess
        publish()
        return started
    }

    private fun pause() {
        if (!ready) return
        runCatching { if (playing) player?.pause() }
        if (ownsFocus) audio?.abandonAudioFocusRequest(focus)
        ownsFocus = false
        publish()
    }

    private fun publish() {
        val position = runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
        val active = playing
        session?.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP)
            .setState(if (active) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, position, if (active) 1f else 0f)
            .build())
        changed()
    }

    fun stop() {
        if (song == null && player == null) return
        val old = player
        player = null
        song = null
        ready = false
        runCatching { old?.release() }
        session?.release()
        session = null
        if (ownsFocus) audio?.abandonAudioFocusRequest(focus)
        ownsFocus = false
        changed()
    }
}
