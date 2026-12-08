package com.lyricswidget.app

import android.app.Activity
import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

internal object SongPlayer {
    private const val SPOTIFY = "com.spotify.music"
    private const val YOUTUBE_MUSIC = "com.google.android.apps.youtube.music"
    private val yMusicPackages = listOf("io.ymusic.android", "com.kapp.youtube.final", "io.ymusic.android.debug")
    private enum class Route { RESUME, QUEUE, ID, URI, SEARCH }
    private data class Command(val route: Route, val send: () -> Unit)
    private val successfulRoute = mutableMapOf<String, Route>()
    private var watch: (() -> Unit)? = null
    private var notice: Toast? = null

    fun cancelPending() {
        watch?.invoke()
        watch = null
        notice?.cancel()
        notice = null
    }

    fun play(activity: Activity, saved: SavedSong, allowLaunch: Boolean) {
        cancelPending()
        val manager = activity.getSystemService(MediaSessionManager::class.java)
        val sessions = runCatching {
            manager?.getActiveSessions(ComponentName(activity, LyricsService::class.java)).orEmpty()
        }.getOrDefault(emptyList())
        val preferred = when (Prefs.preferredPlayer) {
            "spotify" -> listOf(SPOTIFY)
            "youtube" -> listOf(YOUTUBE_MUSIC)
            "ymusic" -> yMusicPackages
            else -> saved.variants.map { it.player }.filter { it.isNotBlank() }.distinct()
        }
        val session = sessions.firstOrNull { it.packageName in preferred && usable(it.playbackState?.state) }
        if (session == null) {
            if (allowLaunch) {
                val target = preferred.firstOrNull { isInstalled(activity, it) }
                    ?: preferred.firstOrNull().takeIf { Prefs.preferredPlayer == "original" }
                if (target == null) report(activity, "Your preferred music player isn’t installed.")
                else coldStart(activity, saved, target)
            } else report(activity, "Tap the cover to open your preferred player.")
            return
        }
        val raw = saved.forPlayer(session.packageName)
        val song = raw ?: saved.display.copy(player = session.packageName, mediaId = "", mediaUri = "")
        SessionRequest(activity, session, song, saved.display).start()
    }

    private fun usable(state: Int?) = state != null && state != PlaybackState.STATE_NONE &&
        state != PlaybackState.STATE_STOPPED && state != PlaybackState.STATE_ERROR

    @Suppress("DEPRECATION")
    private fun isInstalled(activity: Activity, pkg: String): Boolean = runCatching {
        activity.packageManager.getApplicationInfo(pkg, 0).enabled
    }.getOrDefault(false) || runCatching {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
        launcher.resolveActivity(activity.packageManager) != null
    }.getOrDefault(false)

    private class SessionRequest(
        val activity: Activity, val session: MediaController, val song: PlayedSong, val display: PlayedSong
    ) {
        val transport = session.transportControls
        val actions = session.playbackState?.actions ?: 0L
        val sameAtStart = sameSong(session, song)
        val commands = ArrayList<Command>()
        var index = -1
        var active = true
        var registered = false
        var grace = false
        var resumedTarget = false
        var pending: Runnable? = null
        val controllerCallback = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) { verify() }
            override fun onPlaybackStateChanged(state: PlaybackState?) { verify() }
            override fun onSessionDestroyed() { fail() }
        }

        fun supports(action: Long) = actions and action != 0L
        fun start() {
            if (sameAtStart && session.playbackState?.state == PlaybackState.STATE_PLAYING) return
            if (sameAtStart && supports(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE))
                commands.add(Command(Route.RESUME) { transport.play() })
            val queueId = if (!sameAtStart && supports(PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM))
                runCatching {
                    session.queue?.filter {
                        val item = it.description
                        matchesReplayTrack(song, session.packageName, item.mediaId, item.title?.toString(), item.subtitle?.toString())
                    }?.singleOrNull()?.queueId
                }.getOrNull() else null
            if (queueId != null) commands.add(Command(Route.QUEUE) { transport.skipToQueueItem(queueId) })
            if (song.mediaId.isNotBlank() && supports(PlaybackState.ACTION_PLAY_FROM_MEDIA_ID))
                commands.add(Command(Route.ID) { transport.playFromMediaId(song.mediaId, null) })
            val exactUri = if (supports(PlaybackState.ACTION_PLAY_FROM_URI)) mediaUri(song, session.packageName) else null
            if (exactUri != null) commands.add(Command(Route.URI) { transport.playFromUri(exactUri, null) })
            if (!sameAtStart && supports(PlaybackState.ACTION_PLAY_FROM_SEARCH))
                commands.add(Command(Route.SEARCH) { transport.playFromSearch(display.query, hints(display)) })
            // The last confirmed route for this player goes first, after exact queue/resume actions.
            commands.sortBy { if (it.route in setOf(Route.RESUME, Route.QUEUE)) 0
                else if (it.route == successfulRoute[session.packageName]) 1 else 2 }
            if (commands.isEmpty()) { fail(); return }
            watch = ::close
            registered = runCatching { session.registerCallback(controllerCallback, LibraryIo.main) }.isSuccess
            advance()
        }

        private fun timer(ms: Long, job: () -> Unit) {
            pending?.let(LibraryIo.main::removeCallbacks)
            val task = Runnable { if (valid()) job() else close() }
            pending = task
            LibraryIo.main.postDelayed(task, ms)
        }

        private fun valid() = active && !activity.isFinishing && !activity.isDestroyed &&
            (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false

        private fun advance() {
            if (!valid()) { close(); return }
            index++
            if (index !in commands.indices) { fail(); return }
            grace = false
            resumedTarget = false
            if (runCatching(commands[index].send).isFailure) { advance(); return }
            timer(900) {
                if (!verify()) advance()
            }
            verify()
        }

        /** Move on quickly if the command was ignored, but don't restart the stream if the requested song is buffering. */
        private fun verify(): Boolean {
            if (!valid() || index !in commands.indices) return false
            if (!sameSong(session, song)) return false
            val state = session.playbackState
            when (state?.state) {
                PlaybackState.STATE_PLAYING -> {
                    val route = commands[index].route
                    if (route !in setOf(Route.RESUME, Route.QUEUE)) successfulRoute[session.packageName] = route
                    close()
                    return true
                }
                PlaybackState.STATE_PAUSED -> {
                    if (!resumedTarget && commands[index].route == Route.QUEUE &&
                        state.actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE) != 0L) {
                        resumedTarget = true
                        runCatching { transport.play() }
                    }
                }
            }
            if (!grace) {
                grace = true
                timer(4_000) {
                    if (sameSong(session, song) && session.playbackState?.state == PlaybackState.STATE_PLAYING) verify()
                    else if (sameSong(session, song)) fail()
                    else advance()
                }
            }
            return true
        }

        private fun close() {
            if (!active) return
            active = false
            pending?.let(LibraryIo.main::removeCallbacks)
            pending = null
            if (registered) runCatching { session.unregisterCallback(controllerCallback) }
            watch = null
        }

        private fun fail() {
            if (valid()) report(activity, "This player didn’t start the song in the background.")
            close()
        }
    }

    private fun coldStart(activity: Activity, saved: SavedSong, target: String) {
        val display = saved.display
        val raw = saved.forPlayer(target)
        fun start(intent: Intent) = runCatching { activity.startActivity(intent.setPackage(target)) }.isSuccess

        val searchPlay = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).putExtras(hints(display))
            .putExtra(SearchManager.QUERY, display.query)
        if (start(searchPlay)) return

        val exact = raw?.let { mediaUri(it, target) } ?: if (target == YOUTUBE_MUSIC || isYMusicPackage(target)) {
            saved.variants.firstNotNullOfOrNull {
                if (it.player == YOUTUBE_MUSIC || isYMusicPackage(it.player)) mediaUri(it, target) else null
            }
        } else null
        if (exact != null && start(Intent(Intent.ACTION_VIEW, exact))) return
        if (start(Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, display.query))) return

        val query = Uri.encode(display.query)
        val searchUrl = when {
            target == SPOTIFY -> "https://open.spotify.com/search/$query"
            target == YOUTUBE_MUSIC -> "https://music.youtube.com/search?q=$query"
            isYMusicPackage(target) -> "https://www.youtube.com/results?search_query=$query"
            else -> null
        }
        if (searchUrl != null && start(Intent(Intent.ACTION_VIEW, Uri.parse(searchUrl)))) {
            report(activity, "Choose the song in the player’s results.")
            return
        }
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        if (start(launch)) report(activity, "Search in the player for ${display.title}.")
        else report(activity, "Couldn’t open the preferred player.")
    }

    private fun hints(song: PlayedSong) = Bundle().apply {
        putString(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/audio")
        putString(MediaStore.EXTRA_MEDIA_TITLE, song.title)
        putString(MediaStore.EXTRA_MEDIA_ARTIST, song.artist)
    }

    private fun mediaUri(song: PlayedSong, target: String): Uri? = when {
        target == SPOTIFY -> (spotifyReplayId(song.mediaUri) ?: spotifyReplayId(song.mediaId))?.let {
            Uri.parse("spotify:track:$it")
        }
        target == YOUTUBE_MUSIC || isYMusicPackage(target) ->
            (youtubeReplayId(song.mediaUri) ?: youtubeReplayId(song.mediaId))?.let {
                Uri.parse("https://www.youtube.com/watch?v=$it")
            }
        else -> null
    }

    private fun sameSong(session: MediaController, song: PlayedSong): Boolean {
        val m = session.metadata ?: return false
        val title = m.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        return matchesReplayTrack(song, session.packageName, m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID), title, artist)
    }

    private fun report(activity: Activity, message: String) {
        notice?.cancel()
        notice = Toast.makeText(activity.applicationContext, message, Toast.LENGTH_SHORT).also { it.show() }
    }
}
