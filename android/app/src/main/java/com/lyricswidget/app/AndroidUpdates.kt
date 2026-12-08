package com.lyricswidget.app

import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal object AndroidUpdates {
    const val RELEASES = LyraRepository.RELEASES
    private var callback: ((Result<Pair<String, String>?>) -> Unit)? = null

    private fun fetch(url: String, accept: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 9000
            conn.readTimeout = 9000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "Lyra-Android")
            conn.setRequestProperty("Accept", accept)
            val status = conn.responseCode
            if (status != 200) throw IOException("GitHub returned HTTP $status.")
            return conn.inputStream.use { readBounded(it, 2 * 1024 * 1024) }
        } finally { conn.disconnect() }
    }

    private fun apiTags(): Map<String, String> {
        val releases = JSONArray(fetch(LyraRepository.API, "application/vnd.github+json"))
        return (0 until releases.length()).map { releases.getJSONObject(it) }
            .filter { !it.optBoolean("draft") && !it.optBoolean("prerelease") }
            .filter { release ->
                val assets = release.optJSONArray("assets")
                assets != null && (0 until assets.length()).any {
                    assets.getJSONObject(it).optString("name").endsWith(".apk", true)
                }
            }.mapNotNull {
                val tag = it.optString("tag_name")
                LyraRepository.validatedReleaseUrl(tag, it.optString("html_url"))?.let { link -> tag to link }
            }.toMap()
    }

    private fun fallbackRelease(current: String): Pair<String, String>? {
        var error: Exception? = null
        for (slug in LyraRepository.slugs) {
            val releases = LyraRepository.releaseIndex(slug)
            try {
                val feed = fetch("$releases.atom", "application/atom+xml")
                val tags = AndroidReleaseTags.newer(AndroidReleaseTags.feedTags(feed), current)
                val tag = tags.take(4).firstOrNull { candidate ->
                    val html = fetch("$releases/expanded_assets/$candidate", "text/html")
                    val prefix = Regex.escape("/${LyraRepository.OWNER}/$slug/releases/download/$candidate/")
                    Regex("""href=["']$prefix[^"']+\.apk["']""", RegexOption.IGNORE_CASE).containsMatchIn(html)
                } ?: return null
                return tag to "$releases/tag/$tag"
            } catch (e: Exception) { error = e }
        }
        throw error ?: IOException("Couldn’t check GitHub releases.")
    }

    fun check(current: String, manual: Boolean, done: (Result<Pair<String, String>?>) -> Unit) {
        val now = System.currentTimeMillis()
        val lastCheck = Prefs.sp.getLong("lastUpdateCheck", 0L)
        if (!manual && now - lastCheck in 0 until 86_400_000L) return
        if (callback != null) {
            if (manual) callback = done
            return
        }
        callback = done
        Prefs.sp.edit().putLong("lastUpdateCheck", now).apply()
        Net.pool.execute {
            val result = runCatching {
                val release = try {
                    val links = apiTags()
                    AndroidReleaseTags.newer(links.keys.toList(), current).firstOrNull()?.let { it to links.getValue(it) }
                } catch (apiError: Exception) {
                    try { fallbackRelease(current) }
                    catch (feedError: Exception) {
                        android.util.Log.w("LyricsWidget", "Both Android release checks failed.", apiError)
                        throw feedError
                    }
                }
                release?.let { (tag, url) -> tag.removePrefix("android-v") to url }
            }
            LibraryIo.main.post {
                val finished = callback
                callback = null
                finished?.invoke(result)
            }
        }
    }
}
