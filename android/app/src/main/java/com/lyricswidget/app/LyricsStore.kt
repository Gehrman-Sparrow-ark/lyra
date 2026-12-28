package com.lyricswidget.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.io.File

/**
 * A projection for Kotlin views and Android framework services. All current
 * lyrics, search generations, transitions, clock corrections and edits are
 * owned by Rust. Handler/Executor and SharedPreferences remain OS adapters.
 */
object LyricsStore {
    const val LEAD = 0.15
    private lateinit var speedPrefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()
    @Volatile private var generation = 0L
    private var revision = -1L
    private var pendingLocal: Runnable? = null
    private var pendingWatchdog: Runnable? = null
    private var pendingRetry: Runnable? = null
    private val pendingSave = Runnable { event("savePending", notify = false) }

    var hasPlayer = false
        private set
    var title = ""
        private set
    var artist = ""
        private set
    var art: Bitmap? = null
        private set
    var playing = false
        private set
    var starting = false
        private set
    val playbackActive get() = playing || starting
    var length = 0.0
        private set
    var positionKnown = false
        private set
    var mediaController: MediaController? = null
        internal set
    val transport: MediaController.TransportControls? get() = mediaController?.transportControls

    var lines: List<Line> = emptyList()
        private set
    var idx = -1
        private set
    var offset = 0.0
        private set
    var lyricSpeed = NORMAL_LYRIC_SPEED
        private set
    var speedEstimate: LyricSpeedEstimate? = null
        private set
    var status = ""
        private set
    var srcLabel = ""
        private set
    var cands: List<Cand> = emptyList()
        private set
    var curIndex = -1
        private set
    var busy = false
        private set
    var customQuery = ""
        private set
    var pickerOpen = false
        private set
    val dismissed get() = Prefs.dismissed

    fun init(ctx: Context) {
        if (::speedPrefs.isInitialized) return
        val app = ctx.applicationContext
        speedPrefs = app.getSharedPreferences("lyric-speeds", Context.MODE_PRIVATE)
        event("init", "dir" to File(app.filesDir, "lyrics").apply { mkdirs() }.absolutePath,
            "cache" to File(app.noBackupFilesDir, "rust-lyrics").absolutePath, notify = false)
    }

    internal fun speedSettings() = speedPrefs
    internal fun flushPendingEdits() { event("flush", notify = false) }
    internal fun editorText(): String = NativeLyrics.call("editorText") as? String ?: ""
    internal fun editorStamp(draft: String): String? =
        NativeLyrics.call("editorStamp", "text" to draft, "now" to now()) as? String

    internal fun saveEditor(text: String, done: (Boolean) -> Unit) {
        saveLyrics(text, null, done)
    }

    internal fun importTarget(): String? = NativeLyrics.call("importTarget") as? String

    internal fun importLrc(text: String, target: String, done: (Boolean) -> Unit) {
        saveLyrics(text, target, done)
    }

    private fun saveLyrics(text: String, target: String?, done: (Boolean) -> Unit) {
        val g = generation
        val op = if (target == null) "editorPrepare" else "importPrepare"
        val disposition = event(op, "text" to text, "target" to target, notify = false) as? JSONObject
        if (disposition == null) { done(false); return }
        LibraryIo.worker.execute {
            val ok = write(disposition)
            main.post {
                if (ok) event("editorDone", "g" to g, "text" to text, "target" to target)
                done(ok)
            }
        }
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { for (l in listeners.toList()) l() }
    private fun now() = SystemClock.elapsedRealtime() / 1000.0
    private fun speeds() = JSONObject(speedPrefs.all)

    fun key(): String = "${artist.length}:$artist$title"
    fun dismiss() { Prefs.dismissed = true; changed() }
    fun undismiss() { Prefs.dismissed = false; changed() }

    fun curPos(): Double = NativeLyrics.position(now())
    fun tick(): Boolean {
        val next = NativeLyrics.tick(now())
        if (next == idx) return false
        idx = next
        return true
    }

    fun noPlayer() {
        if (hasPlayer || playbackActive || positionKnown) event("noPlayer")
    }

    fun onMedia(
        has: Boolean, t: String, a: String, bmp: Bitmap?, len: Double,
        pos: Double, known: Boolean, isPlaying: Boolean, spd: Double, isStarting: Boolean,
        album: String? = null, mediaId: String? = null
    ) {
        if (has) art = bmp
        val metadata = if (album == null || mediaId == null) mediaController?.metadata else null
        event("media", "has" to has, "title" to t, "artist" to a,
            "album" to (album ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM)),
            "player" to mediaController?.packageName.orEmpty(),
            "mediaId" to (mediaId ?: metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)),
            "duration" to len.takeIf { it.isFinite() }, "position" to pos.takeIf { it.isFinite() },
            "known" to known, "playing" to isPlaying, "rate" to spd.takeIf { it.isFinite() },
            "starting" to isStarting, "speeds" to speeds())
    }

    fun setLyricSpeed(percent: Int) { event("speed", "value" to percent) }
    fun useSpeedEstimate() { event("useSpeed") }
    fun reload() { event("reload", "speeds" to speeds()) }
    fun autoSearch() = reload()
    fun search(q: String) { event("search", "query" to q, "speeds" to speeds()) }
    fun pick(candidate: Cand): Boolean {
        val i = cands.indexOf(candidate)
        return i >= 0 && event("pick", "i" to i) == true
    }
    fun notifyPicker(open: Boolean) { event("picker", "open" to open) }
    fun syncTo(i: Int) { event("sync", "i" to i) }
    fun nudge(delta: Double) { event("nudge", "delta" to delta.takeIf { it.isFinite() }) }

    fun prev() { event("transport", "action" to "prev", notify = false) }
    fun next() { event("transport", "action" to "next", notify = false) }
    fun toggle() { event("transport", "action" to "toggle", notify = false) }
    fun seekTo(sec: Double) {
        event("transport", "action" to "seek", "seconds" to sec.takeIf { it.isFinite() }, notify = false)
    }

    private fun event(op: String, vararg args: Pair<String, Any?>, notify: Boolean = true): Any? {
        val snapshot = NativeLyrics.call(op, "now" to now(), "rev" to revision, *args) as? JSONObject ?: return null
        if (snapshot.has("nativeError")) return null
        generation = snapshot.getLong("g")
        revision = snapshot.getLong("rev")
        hasPlayer = snapshot.getBoolean("has")
        title = snapshot.getString("title")
        artist = snapshot.getString("artist")
        playing = snapshot.getBoolean("playing")
        starting = snapshot.getBoolean("starting")
        length = snapshot.getDouble("duration")
        positionKnown = snapshot.getBoolean("known")
        idx = snapshot.getInt("idx")
        offset = snapshot.getDouble("offset")
        lyricSpeed = snapshot.getInt("speed")
        speedEstimate = snapshot.optJSONObject("speedEstimate")?.let {
            LyricSpeedEstimate(it.getInt("percent"), it.getDouble("lyric"), it.getDouble("song"), it.getBoolean("approximate"))
        }
        status = snapshot.getString("status")
        srcLabel = snapshot.getString("source")
        curIndex = snapshot.getInt("curIndex")
        busy = snapshot.getBoolean("busy")
        customQuery = snapshot.getString("query")
        pickerOpen = snapshot.getBoolean("picker")
        snapshot.optJSONArray("lines")?.let { rows ->
            lines = rows.items {
                val row = rows.getJSONArray(it)
                Line(row.getDouble(0), row.getString(1))
            }
        }
        snapshot.optJSONArray("candidates")?.let { rows -> cands = rows.items { Cand.decode(rows.getJSONObject(it)) } }
        val effects = snapshot.getJSONArray("effects")
        for (i in 0 until effects.length()) effects.optJSONObject(i)?.let(::effect)
        if (notify) changed()
        return snapshot.opt("outcome").takeUnless { it == JSONObject.NULL }
    }

    private fun effect(e: JSONObject) {
        when (val type = e.getString("type")) {
            "local", "online" -> {
                val g = e.getLong("g")
                val worker = if (type == "local") LibraryIo.worker else Net.pool
                val task = Runnable {
                    worker.execute {
                        if (g != generation) return@execute
                        e.put("op", type)
                        val result = runCatching { NativeLyrics.call(e) as? JSONObject }.getOrNull()
                        val failed = result == null || result.has("nativeError")
                        main.post { if (g == generation)
                            event(type + "Result", "g" to g, "result" to result, "failed" to failed)
                        }
                    }
                }
                if (type == "local") {
                    pendingLocal?.let { main.removeCallbacks(it) }
                    val delay = e.getLong("delayMs")
                    if (delay == 0L) task.run()
                    else { pendingLocal = task; main.postDelayed(task, delay) }
                } else task.run()
            }
            "retryOnline" -> {
                pendingRetry?.let { main.removeCallbacks(it) }
                val g = e.getLong("g")
                pendingRetry = Runnable {
                    if (g == generation) event("retryOnline", "g" to g)
                }.also { main.postDelayed(it, e.getLong("delayMs")) }
            }
            "watchdog" -> {
                pendingWatchdog?.let { main.removeCallbacks(it) }
                pendingWatchdog = Runnable { event("watchdog", "g" to e.getLong("g")) }.also { main.postDelayed(it, e.getLong("delayMs")) }
            }
            "saveLater" -> { main.removeCallbacks(pendingSave); main.postDelayed(pendingSave, e.getLong("delayMs")) }
            "write" -> LibraryIo.worker.execute { write(e) }
            "transport" -> when (e.getString("action")) {
                "prev" -> transport?.skipToPrevious()
                "next" -> transport?.skipToNext()
                "pause" -> transport?.pause()
                "play" -> transport?.play()
                "seek" -> transport?.seekTo(e.getLong("positionMs"))
                else -> Unit
            }
            "speed" -> speedPrefs.edit().apply {
                val key = e.getString("key")
                val value = e.getInt("value")
                if (value == NORMAL_LYRIC_SPEED) remove(key) else putInt(key, value)
            }.apply()
        }
    }

    private fun write(e: JSONObject): Boolean =
        runCatching { NativeLyrics.call("writeEdit", "path" to e.getString("path"), "text" to e.getString("text")) == true }
            .getOrDefault(false)
}
