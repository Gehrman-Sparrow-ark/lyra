package com.lyricswidget.app

import org.json.JSONArray

internal object AndroidReleaseTags {
    fun version(tag: String): Long? = (AndroidDomain.value("releaseVersion", "value" to tag) as? Number)?.toLong()
    fun feedTags(xml: String): List<String> = AndroidDomain.strings(AndroidDomain.array("releaseTags", "value" to xml))
    fun newer(tags: List<String>, current: String): List<String> =
        AndroidDomain.strings(AndroidDomain.array("releaseNewer", "tags" to JSONArray(tags), "value" to current))
}
