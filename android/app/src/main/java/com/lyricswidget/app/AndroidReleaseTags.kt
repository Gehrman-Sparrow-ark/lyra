package com.lyricswidget.app

internal object AndroidReleaseTags {
    private val tagFormat = Regex("""android-v(\d{1,5})\.(\d{1,5})\.(\d{1,5})""")
    private val entry = Regex("""<id>tag:github\.com,2008:Repository/\d+/(android-v\d{1,5}\.\d{1,5}\.\d{1,5})</id>""")

    fun version(tag: String): Long? = tagFormat.matchEntire(tag)?.groupValues?.drop(1)
        ?.map(String::toLong)?.fold(0L) { n, part -> n * 100_000 + part }

    fun feedTags(xml: String): List<String> {
        require(xml.contains("<feed") && xml.contains("</feed>")) { "GitHub release feed is unavailable." }
        return entry.findAll(xml).map { it.groupValues[1] }.distinct().toList()
    }

    fun newer(tags: List<String>, current: String): List<String> {
        val installed = checkNotNull(version("android-v" + current.substringBefore('-'))) { "Unknown app version." }
        return tags.mapNotNull { tag -> version(tag)?.takeIf { it > installed }?.let { it to tag } }
            .sortedByDescending { it.first }.map { it.second }.distinct()
    }
}
