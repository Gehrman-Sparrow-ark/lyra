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
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import org.json.JSONArray
import org.json.JSONObject

internal object SongPlayer {
    private val rexPackages = setOf("xyz.mpv.rex", "xyz.mpv.rex.preview")
    private enum class Route { RESUME, QUEUE, ID, URI, SEARCH }
    private data class Command(val route: Route, val send: () -> Unit)
    private var watch: (() -> Unit)? = null
    private var notice: Toast? = null
    private var warmup: Runnable? = null

    fun customPackage(key: String): String? = key.takeIf { it.startsWith("custom:") }
        ?.removePrefix("custom:")?.takeIf(::musicPackageName)

    private fun sessions(activity: Activity): List<MediaController> = runCatching {
        activity.getSystemService(MediaSessionManager::class.java)
            ?.getActiveSessions(ComponentName(activity, LyricsService::class.java)).orEmpty()
    }.getOrDefault(emptyList())

    @Suppress("DEPRECATION")
    fun availablePlayers(activity: Activity): List<String> {
        val audio = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://media/external/audio/media/1"), "audio/*")
        val handlers = activity.packageManager.queryIntentActivities(audio, 0).map { it.activityInfo.packageName }
        val browsers = activity.packageManager.queryIntentServices(Intent("android.media.browse.MediaBrowserService"), 0)
            .map { it.serviceInfo.packageName }
        val candidates = sessions(activity).map { it.packageName } + SongHistory.songs.map { it.player } +
            handlers + browsers + rexPackages.filter { isInstalled(activity, it) }
        return AndroidDomain.strings(AndroidDomain.array("availablePlayers", "self" to activity.packageName,
            "players" to JSONArray(candidates))).sortedBy { playerLabel(activity, it).lowercase(java.util.Locale.ROOT) }
    }

    @Suppress("DEPRECATION")
    fun playerLabel(activity: Activity, pkg: String): String = runCatching {
        activity.packageManager.getApplicationInfo(pkg, 0).loadLabel(activity.packageManager).toString()
    }.getOrDefault(pkg)

    fun cancelPending(keepWarmup: Boolean = false) {
        if (!keepWarmup) {
            warmup?.let(LibraryIo.main::removeCallbacks)
            warmup = null
        }
        watch?.invoke()
        watch = null
        notice?.cancel()
        notice = null
    }

    private fun preferredPackages(saved: SavedSong): List<String> =
        AndroidDomain.strings(AndroidDomain.array("preferredPackages",
            "preferred" to JSONArray(Prefs.preferredPlayers), "added" to JSONArray(Prefs.addedPlayers),
            "players" to JSONArray(saved.variants.map { it.player })))

    fun rexReplay(saved: SavedSong) = preferredPackages(saved).firstOrNull() in rexPackages

    fun play(activity: Activity, saved: SavedSong, allowLaunch: Boolean, rexUnavailable: () -> Unit) {
        cancelPending()
        val sessions = sessions(activity)
        val preferred = preferredPackages(saved)
        val variants = sessions.map { it.packageName }.distinct().filter { it in preferred }
            .associateWith { saved.forPlayer(it) ?: saved.display }
        val candidates = JSONArray()
        sessions.forEach { controller ->
            val pkg = controller.packageName
            val song = variants[pkg]
            val isUsable = song != null && usable(controller)
            candidates.put(JSONObject().put("pkg", pkg).put("usable", isUsable)
                .put("same", isUsable && song != null && sameSong(controller, song))
                .put("playing", isUsable && controller.playbackState?.state == PlaybackState.STATE_PLAYING))
        }
        val choice = AndroidDomain.value("sessionChoice", "preferred" to JSONArray(preferred),
            "installed" to JSONArray(preferred.filter { isInstalled(activity, it) }), "sessions" to candidates) as JSONObject
        val session = if (choice.isNull("session")) null else sessions[choice.getInt("session")]
        val target = if (choice.isNull("target")) null else choice.getString("target")
        if (session == null) {
            if (target in rexPackages) rexUnavailable()
            else if (allowLaunch && target != null) coldStart(activity, saved, target)
            else report(activity, if (target == null) "No music player was saved for this song." else "Tap the cover to open your player.")
            return
        }
        SessionRequest(activity, session, targetSong(saved, session.packageName), saved.display,
            fallback = { if (session.packageName in rexPackages) rexUnavailable()
                else if (allowLaunch) coldStart(activity, saved, session.packageName)
                else report(activity, "Tap the cover to open your player.") }).start()
    }

    private fun targetSong(saved: SavedSong, pkg: String): PlayedSong = saved.forPlayer(pkg)
        ?: saved.display.copy(player = pkg, mediaId = "", mediaUri = "")

    private fun usable(c: MediaController): Boolean = c.playbackState?.let {
        it.state != PlaybackState.STATE_ERROR && (it.actions != 0L || it.state == PlaybackState.STATE_PLAYING)
    } == true

    @Suppress("DEPRECATION")
    private fun isInstalled(activity: Activity, pkg: String): Boolean = runCatching {
        activity.packageManager.getApplicationInfo(pkg, 0).enabled
    }.getOrDefault(false)

    private class SessionRequest(
        val activity: Activity, val session: MediaController, val song: PlayedSong, val display: PlayedSong,
        val afterLaunch: Boolean = false, val fallback: () -> Unit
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
            val queueId = if (!sameAtStart && supports(PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM))
                runCatching {
                    session.queue?.filter {
                        val item = it.description
                        matchesReplayTrack(song, session.packageName, item.mediaId, item.title?.toString(), item.subtitle?.toString())
                    }?.singleOrNull()?.queueId
                }.getOrNull() else null
            val exactUri = if (supports(PlaybackState.ACTION_PLAY_FROM_URI)) mediaUri(song, session.packageName) else null
            val plan = AndroidDomain.value("routePlan", "pkg" to session.packageName, "same" to sameAtStart,
                "playing" to (session.playbackState?.state == PlaybackState.STATE_PLAYING),
                "canResume" to supports(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE),
                "hasQueue" to (queueId != null),
                "hasId" to (song.mediaId.isNotBlank() && supports(PlaybackState.ACTION_PLAY_FROM_MEDIA_ID)),
                "hasUri" to (exactUri != null), "canSearch" to supports(PlaybackState.ACTION_PLAY_FROM_SEARCH)) as JSONObject
            if (plan.getBoolean("alreadyPlaying")) return
            for (name in AndroidDomain.strings(plan.getJSONArray("routes"))) {
                val route = Route.valueOf(name)
                val send: () -> Unit = when (route) {
                    Route.RESUME -> ({ transport.play() })
                    Route.QUEUE -> ({ transport.skipToQueueItem(checkNotNull(queueId)) })
                    Route.ID -> ({ transport.playFromMediaId(song.mediaId, null) })
                    Route.URI -> ({ transport.playFromUri(checkNotNull(exactUri), null) })
                    Route.SEARCH -> ({ transport.playFromSearch(display.query, hints(display)) })
                }
                commands.add(Command(route, send))
            }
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
            (afterLaunch || (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false)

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
            val decision = AndroidDomain.value("playbackVerify", "pkg" to session.packageName, "same" to true,
                "route" to commands[index].route.name, "playing" to (state?.state == PlaybackState.STATE_PLAYING),
                "paused" to (state?.state == PlaybackState.STATE_PAUSED), "alreadyResumed" to resumedTarget,
                "canResume" to (((state?.actions ?: 0L) and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE)) != 0L),
                "graceSet" to grace) as JSONObject
            if (decision.optBoolean("complete")) {
                close()
                return true
            }
            if (decision.optBoolean("resume")) {
                resumedTarget = true
                runCatching { transport.play() }
            }
            val graceMs = decision.optLong("grace")
            if (graceMs > 0L) {
                grace = true
                timer(graceMs) {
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
            val notify = valid()
            close()
            if (notify) fallback()
        }
    }

    private fun coldStart(activity: Activity, saved: SavedSong, target: String) {
        val display = saved.display
        val raw = saved.forPlayer(target)
        fun start(intent: Intent) = runCatching { activity.startActivity(intent.setPackage(target)) }.isSuccess

        val searchPlay = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).putExtras(hints(display))
            .putExtra(SearchManager.QUERY, display.query)
        val plan = AndroidDomain.value("coldPlan", "target" to target, "query" to display.query,
            "song" to raw?.let(AndroidDomain::song), "variants" to AndroidDomain.songs(saved.variants)) as JSONObject
        for (route in AndroidDomain.strings(plan.getJSONArray("routes"))) {
            when (route) {
                "exact" -> {
                    val exact = Uri.parse(plan.getString("uri"))
                    val view = Intent(Intent.ACTION_VIEW, exact)
                    if (plan.getBoolean("audioType")) view.setDataAndType(exact, "audio/*")
                    if (start(view)) return
                }
                "play_search" -> if (start(searchPlay)) return
                "search" -> if (start(Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, display.query))) return
                "results" -> if (start(Intent(Intent.ACTION_VIEW, Uri.parse(plan.getString("searchUrl"))))) {
                    report(activity, "Choose the song in the player’s results.")
                    return
                }
                "launcher" -> if (openPlayer(activity, target)) {
                    waitForPlayer(activity, saved, target)
                    return
                }
            }
        }
        report(activity, "Couldn’t open ${playerLabel(activity, target)}.")
    }

    private fun openPlayer(activity: Activity, target: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && runCatching {
                val sender = activity.packageManager.getLaunchIntentSenderForPackage(target)
                activity.startIntentSender(sender, null, 0, 0, 0)
            }.isSuccess) return true
        // The launcher intent includes the actual exported activity or alias, not a guessed class.
        val launch = runCatching { activity.packageManager.getLaunchIntentForPackage(target) }.getOrNull()
        if (launch != null && runCatching { activity.startActivity(launch) }.isSuccess) return true
        return sessions(activity).filter { it.packageName == target }.any { session ->
            runCatching {
                val intent = session.sessionActivity
                if (intent?.creatorPackage != target || (Build.VERSION.SDK_INT >= 31 && !intent.isActivity)) false
                else { intent.send(); true }
            }.getOrDefault(false)
        }
    }

    private fun waitForPlayer(activity: Activity, saved: SavedSong, target: String) {
        val song = targetSong(saved, target)
        val until = android.os.SystemClock.elapsedRealtime() + 3_000
        val manual = {
            report(activity, "Player opened. Select ${saved.display.title} to play it.")
        }
        val check = object : Runnable {
            override fun run() {
                if (warmup !== this || activity.isDestroyed || activity.isFinishing) return
                val session = sessions(activity).firstOrNull { it.packageName == target && usable(it) }
                if (session != null) {
                    warmup = null
                    SessionRequest(activity, session, song, saved.display, afterLaunch = true, fallback = manual).start()
                } else if (android.os.SystemClock.elapsedRealtime() < until) {
                    LibraryIo.main.postDelayed(this, 240L)
                } else {
                    warmup = null
                    manual()
                }
            }
        }
        warmup = check
        LibraryIo.main.postDelayed(check, 240L)
    }

    private fun hints(song: PlayedSong) = Bundle().apply {
        putString(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/audio")
        putString(MediaStore.EXTRA_MEDIA_TITLE, song.title)
        putString(MediaStore.EXTRA_MEDIA_ARTIST, song.artist)
    }

    private fun mediaUri(song: PlayedSong, target: String): Uri? =
        (AndroidDomain.value("playerUri", "song" to AndroidDomain.song(song), "target" to target) as? String)?.let(Uri::parse)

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
