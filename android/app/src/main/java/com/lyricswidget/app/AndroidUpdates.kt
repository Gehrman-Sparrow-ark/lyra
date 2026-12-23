package com.lyricswidget.app

import org.json.JSONArray

internal object AndroidUpdates {
    const val RELEASES = LyraRepository.RELEASES
    private var callback: ((Result<Pair<String, String>?>) -> Unit)? = null

    fun check(current: String, manual: Boolean, done: (Result<Pair<String, String>?>) -> Unit) {
        val now = System.currentTimeMillis()
        val lastCheck = Prefs.sp.getLong("lastUpdateCheck", 0L)
        if (!(AndroidDomain.value("shouldCheckRelease", "now" to now, "last" to lastCheck,
                "manual" to manual) as Boolean)) return
        if (callback != null) {
            if (manual) callback = done
            return
        }
        callback = done
        Prefs.sp.edit().putLong("lastUpdateCheck", now).apply()
        Net.pool.execute {
            val result = runCatching {
                (AndroidDomain.value("releaseCheck", "value" to current) as? JSONArray)?.let {
                    it.getString(0) to it.getString(1)
                }
            }
            LibraryIo.main.post {
                val finished = callback
                callback = null
                finished?.invoke(result)
            }
        }
    }
}
