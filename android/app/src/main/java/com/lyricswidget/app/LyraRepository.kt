package com.lyricswidget.app

/** The GitHub ID does not change when the owner renames the repository. */
internal object LyraRepository {
    const val OWNER = "Gehrman-Sparrow-ark"
    const val ID = "1466455542"
    const val PREVIOUS_SLUG = "lyrics-widget"
    const val LYRA_SLUG = "lyra"
    const val API = "https://api.github.com/repositories/$ID/releases?per_page=30"
    const val RELEASES = "https://github.com/$OWNER/$PREVIOUS_SLUG/releases"
    val slugs = listOf(PREVIOUS_SLUG, LYRA_SLUG)

    fun releaseIndex(slug: String) = "https://github.com/$OWNER/$slug/releases"
    fun validatedReleaseUrl(tag: String, url: String): String? =
        url.takeIf { link -> slugs.any { link == "${releaseIndex(it)}/tag/$tag" } }
}
