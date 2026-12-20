package com.lyricswidget.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File

/**
 * Process-wide state: what is playing, which lyrics are loaded, and the search.
 * Everything here runs on the main thread; searches run on [Net.pool] and post back.
 */
object LyricsStore {
    const val LEAD = 0.15

    private lateinit var dir: File
    private lateinit var searcher: Searcher
    private lateinit var recent: RecentLyricsCache
    private lateinit var speedPrefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()

    // ---- what is playing ----
    var hasPlayer = false
    var title = ""
    var artist = ""
    var art: Bitmap? = null
    var playing = false
    var starting = false
        private set
    val playbackActive: Boolean get() = playing || starting
    var length = 0.0
    var positionKnown = false
    var mediaController: MediaController? = null
        internal set
    val transport: MediaController.TransportControls? get() = mediaController?.transportControls
    private var posRef = 0.0
    private var posAt = SystemClock.elapsedRealtime()
    private var speed = 1.0

    // ---- lyrics ----
    var lines: List<Line> = emptyList()
    var idx = -1
    var offset = 0.0
    var lyricSpeed = NORMAL_LYRIC_SPEED
        private set
    private var referenceDuration = 0.0
    private var lastLyricTime = 0.0
    private var speedPlayer = ""
    val speedEstimate: LyricSpeedEstimate? get() = if (hasPlayer) {
        makeLyricSpeedEstimate(referenceDuration, lastLyricTime, length)
    } else null
    var status = ""
    private var sourceName = ""
    val srcLabel: String get() = if (sourceName.isBlank()) "" else
        "$sourceName · " + durationMatchLabel(referenceDuration, length)
    var cands: List<Cand> = emptyList()
    var curIndex = -1
    var busy = false
    var customQuery = ""
    var pickerOpen = false
    val dismissed: Boolean get() = Prefs.dismissed

    private var lyrArtist = ""
    private var lyrTitle = ""
    private var loadedKey = ""
    private var rawLrc = ""
    private var gen = 0
    private var localRunning = false
    private var onlineRunning = false
    private var onlineFinished = false
    private var localCands: List<Cand> = emptyList()
    private var onlineCands: List<Cand> = emptyList()
    private var cachedCandidate: Cand? = null
    private var savePending = false
    private val saveRunnable = Runnable { saveCurrent() }

    fun init(ctx: Context) {
        if (::dir.isInitialized) return
        dir = File(ctx.applicationContext.filesDir, "lyrics").apply { mkdirs() }
        searcher = Searcher(dir)
        recent = RecentLyricsCache(ctx.applicationContext)
        speedPrefs = ctx.applicationContext.getSharedPreferences("lyric-speeds", Context.MODE_PRIVATE)
    }

    internal fun speedSettings() = speedPrefs
    internal fun flushPendingEdits() = flushSave()
    internal fun editorText(): String = Lrc.withOffset(withReferenceDuration(rawLrc), Math.round(offset * 1000).toInt())
    internal fun editorStamp(draft: String): String? =
        if (positionKnown && hasPlayer) Lrc.stamp(currentLyricTime() + Lrc.parse(draft).second / 1000.0) else null

    internal fun saveEditor(text: String, done: (Boolean) -> Unit) {
        if (!hasPlayer || lyrTitle.isBlank() || text.toByteArray(Charsets.UTF_8).size > PortableBackup.MAX_LRC ||
            Lrc.parse(text).first.none { it.text.isNotBlank() }) {
            done(false)
            return
        }
        flushSave()
        val track = key()
        val dest = File(dir, Lrc.editFileName(lyrArtist, lyrTitle))
        LibraryIo.worker.execute {
            val ok = runCatching { atomicWrite(android.util.AtomicFile(dest), text) }.isSuccess
            main.post {
                if (ok && hasPlayer && key() == track) {
                    gen++
                    localRunning = false
                    onlineRunning = false
                    onlineFinished = false
                    busy = false
                    localCands = listOf(Cand("local", lyrArtist, lyrTitle, "", 0.0, 2.0, text, dest.absolutePath))
                    onlineCands = emptyList()
                    rebuild()
                    applyCandidate(0, false)
                }
                done(ok)
            }
        }
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { for (l in listeners.toList()) l() }

    fun key(): String = "$artist|$title"
    fun dismiss() { Prefs.dismissed = true; changed() }
    fun undismiss() { Prefs.dismissed = false; changed() }

    // ---- timing ----
    fun curPos(): Double {
        val p = posRef + if (playing && positionKnown) (SystemClock.elapsedRealtime() - posAt) / 1000.0 * speed else 0.0
        return if (length > 0.0) minOf(p, length) else p
    }

    private fun currentLyricTime(): Double = lyricClock(curPos(), LEAD, lyricSpeed)

    // Keep YMusic's version of a title independent of the same recording in another player.
    // Length-prefix the strings so punctuation and delimiters can't collide.
    private fun speedKey(): String = "${speedPlayer.length}:$speedPlayer${lyrArtist.length}:$lyrArtist$lyrTitle"

    private fun readLyricSpeed() {
        lyricSpeed = speedPrefs.getInt(speedKey(), NORMAL_LYRIC_SPEED)
            .coerceIn(MIN_LYRIC_SPEED, MAX_LYRIC_SPEED)
    }

    fun setLyricSpeed(percent: Int) {
        if (!hasPlayer || lyrTitle.isEmpty()) return
        val selected = percent.coerceIn(MIN_LYRIC_SPEED, MAX_LYRIC_SPEED)
        if (lyricSpeed == selected) return
        lyricSpeed = selected
        speedPrefs.edit().apply {
            if (selected == NORMAL_LYRIC_SPEED) remove(speedKey()) else putInt(speedKey(), selected)
        }.apply()
        tick()
        changed()
    }

    fun useSpeedEstimate() {
        speedEstimate?.takeIf { it.canApply }?.let { setLyricSpeed(it.percent) }
    }

    /** Updates [idx] from the playback position. Returns true if the current line changed. */
    fun tick(): Boolean {
        if (lines.isEmpty() || !positionKnown) return false
        val p = currentLyricTime() + offset + 1e-8
        var lo = 0
        var hi = lines.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].t <= p) lo = mid + 1 else hi = mid
        }
        val n = lo - 1
        if (n != idx) { idx = n; return true }
        return false
    }

    // ---- media updates (from MediaTracker) ----
    fun noPlayer() {
        if (!hasPlayer && !playbackActive && !positionKnown) return
        posRef = curPos()
        posAt = SystemClock.elapsedRealtime()
        hasPlayer = false
        playing = false
        starting = false
        positionKnown = false
        changed()
    }

    fun onMedia(
        has: Boolean, t: String, a: String, bmp: Bitmap?, len: Double,
        pos: Double, known: Boolean, isPlaying: Boolean, spd: Double, isStarting: Boolean
    ) {
        val trackChanged = has && (t != title || a != artist)
        val player = mediaController?.packageName.orEmpty()
        val playerChanged = has && player != speedPlayer
        if (playerChanged) {
            speedPlayer = player
            if (!trackChanged) readLyricSpeed()
        }
        hasPlayer = has
        if (has) art = bmp
        val previousPosition = curPos()
        positionKnown = known
        if (known) posRef = pos else if (trackChanged) posRef = 0.0 else posRef = previousPosition
        posAt = SystemClock.elapsedRealtime()
        if (trackChanged || playerChanged || len > 0.0) length = len.coerceAtLeast(0.0)
        speed = spd
        playing = isPlaying
        starting = isStarting
        if (trackChanged) {
            title = t
            artist = a
            fetchLyrics(false, "")
        } else {
            tick()
            changed()
        }
    }

    // ---- searching ----
    fun fetchLyrics(force: Boolean, query: String) {
        if (title.isEmpty()) return
        val k = key()
        if (!force && k == loadedKey) return
        val keepLyrics = query.isNotEmpty() && k == loadedKey && lines.isNotEmpty()
        flushSave()
        customQuery = query
        lyrArtist = artist
        lyrTitle = title
        readLyricSpeed()
        loadedKey = k
        gen++
        val g = gen
        if (!keepLyrics) {
            lines = emptyList()
            idx = -1
        }
        localCands = emptyList()
        onlineCands = emptyList()
        cachedCandidate = null
        cands = emptyList()
        curIndex = -1
        if (!keepLyrics) {
            rawLrc = ""
            referenceDuration = 0.0
            lastLyricTime = 0.0
            sourceName = ""
            offset = 0.0
        }
        localRunning = true
        onlineFinished = false
        onlineRunning = false
        busy = true
        status = "checking saved lyrics…"
        val t = lyrTitle
        val a = lyrArtist
        LibraryIo.worker.execute {
            val res = try { searcher.local(t, a, query) } catch (e: Exception) { emptyList() }
            val cached = if (!force && query.isEmpty() && res.isEmpty()) recent.get(t, a) else null
            main.post { onLocal(g, res, cached) }
        }
        main.postDelayed({ watchdog(g) }, 30000)
        changed()
    }

    private fun watchdog(g: Int) {
        if (g != gen || !busy) return
        gen++
        localRunning = false
        onlineRunning = false
        busy = false
        if (lines.isEmpty()) status = "search timed out, tap ↻ to retry"
        changed()
    }

    fun runOnline() {
        if (localRunning || onlineRunning || onlineFinished || lyrTitle.isEmpty()) return
        onlineRunning = true
        busy = true
        if (lines.isEmpty()) status = "searching online…"
        val g = gen
        val t = lyrTitle
        val a = lyrArtist
        val len = length
        val q = customQuery
        Net.pool.execute {
            val res = try {
                searcher.online(t, a, len, q)
            } catch (e: Exception) {
                OnlineResult(emptyList(), 0, true)
            }
            main.post { onOnline(g, res) }
        }
        changed()
    }

    private fun rebuild() { cands = localCands + onlineCands }

    private fun onLocal(g: Int, res: List<Cand>, cached: Cand?) {
        if (g != gen) return
        localRunning = false
        localCands = res
        rebuild()
        if (localCands.isNotEmpty() && customQuery.isEmpty()) {
            applyCandidate(0, false)
            busy = onlineRunning
            if (pickerOpen) runOnline()
            changed()
            return
        }
        if (cached != null) {
            cachedCandidate = cached
            onlineCands = listOf(cached)
            rebuild()
            busy = false
            if (applyCandidate(0, false)) {
                if (pickerOpen) runOnline()
                return
            }
            cachedCandidate = null
            onlineCands = emptyList()
            rebuild()
        }
        runOnline()
    }

    private fun onOnline(g: Int, res: OnlineResult) {
        if (g != gen) return
        onlineRunning = false
        val cached = cachedCandidate
        onlineCands = if (cached == null) res.cands else listOf(cached) + res.cands.filterNot { it.lrc == cached.lrc }
        rebuild()
        onlineFinished = true
        busy = false
        if (lines.isEmpty()) {
            if (cands.isEmpty()) {
                status = when {
                    res.failed -> "search failed, tap ↻ to retry"
                    res.netErrors > 0 -> "couldn't reach the lyric sources, tap ↻ to retry"
                    else -> "no lyrics found, tap ↻ to retry"
                }
            } else if (customQuery.isEmpty() && cands[0].score >= 0.55) {
                if (applyCandidate(0, false)) {
                    val picked = cands[0]
                    recent.put(lyrTitle, lyrArtist, Cand(picked.source, picked.artist, picked.title,
                        picked.album, picked.duration, picked.score, withReferenceDuration(picked.lrc), picked.path))
                }
            } else {
                status = "${cands.size} possible matches, tap ☰ to choose"
            }
        }
        changed()
    }

    fun applyCandidate(i: Int, save: Boolean): Boolean {
        val cd = cands.getOrNull(i) ?: return false
        val (parsed, offMs) = Lrc.parse(cd.lrc)
        if (parsed.isEmpty()) {
            status = "that file has no timestamps"
            changed()
            return false
        }
        flushSave()
        curIndex = i
        lines = parsed
        rawLrc = cd.lrc
        referenceDuration = lyricDurationTag(rawLrc).takeIf { it > 0.0 } ?: positiveDuration(cd.duration)
        val timed = parsed.filter { it.text.isNotBlank() && it.t.isFinite() }
        lastLyricTime = if (timed.size > 1 && timed.last().t > timed.first().t) timed.last().t else 0.0
        offset = offMs / 1000.0
        sourceName = if (cd.source == "local") "Local" else cd.source
        status = ""
        idx = -1
        tick()
        if (save) saveCurrent()
        changed()
        return true
    }

    // ---- saving ----
    private fun scheduleSave() {
        savePending = true
        main.removeCallbacks(saveRunnable)
        main.postDelayed(saveRunnable, 700)
    }

    private fun flushSave() {
        if (savePending) {
            main.removeCallbacks(saveRunnable)
            saveCurrent()
        }
    }

    private fun withReferenceDuration(lrc: String): String {
        if (referenceDuration <= 0.0 || lyricDurationTag(lrc) > 0.0) return lrc
        // Seconds are valid LRC length metadata and don't round across a minute boundary.
        val seconds = "%.3f".format(java.util.Locale.ROOT, referenceDuration)
        return "[length:$seconds]\n$lrc"
    }

    private fun saveCurrent() {
        savePending = false
        if (rawLrc.isEmpty() || lyrTitle.isEmpty()) return
        val text = Lrc.withOffset(withReferenceDuration(rawLrc), Math.round(offset * 1000).toInt())
        val dest = File(dir, Lrc.editFileName(lyrArtist, lyrTitle))
        LibraryIo.worker.execute {
            try {
                dest.parentFile?.mkdirs()
                atomicWrite(android.util.AtomicFile(dest), text)
            } catch (e: Exception) {
                // Saving is best effort; lyrics keep working from memory.
            }
        }
    }

    // ---- actions from the UI ----
    fun reload() { if (hasPlayer) fetchLyrics(true, "") }
    fun autoSearch() = reload()

    fun search(q: String) {
        val t = q.trim()
        if (t.isEmpty()) {
            if (customQuery.isNotEmpty()) autoSearch()
            return
        }
        if (hasPlayer && title.isNotEmpty()) fetchLyrics(true, t)
    }

    fun pick(candidate: Cand): Boolean = applyCandidate(cands.indexOf(candidate), true)

    fun notifyPicker(open: Boolean) {
        pickerOpen = open
        if (open) runOnline()
    }

    fun syncTo(i: Int) {
        if (!positionKnown || i !in lines.indices) return
        offset = lines[i].t - currentLyricTime()
        idx = i
        scheduleSave()
        changed()
    }

    fun nudge(delta: Double) {
        if (lines.isEmpty()) return
        offset = Math.round((offset + delta) * 1000) / 1000.0
        scheduleSave()
        tick()
        changed()
    }

    fun importLrc(text: String): Boolean {
        if (!hasPlayer || !Lrc.synced(text) || lyrTitle.isEmpty()) return false
        val c = Cand("local", lyrArtist, lyrTitle, "", 0.0, 2.0, text, "")
        localCands = listOf(c) + localCands
        rebuild()
        return applyCandidate(0, true)
    }

    // ---- playback controls ----
    fun prev() { transport?.skipToPrevious() }
    fun next() { transport?.skipToNext() }
    fun toggle() { if (playing) transport?.pause() else transport?.play() }
    fun seekTo(sec: Double) { transport?.seekTo((sec * 1000).toLong()) }
}
