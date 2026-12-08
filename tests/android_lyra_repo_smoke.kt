package com.lyricswidget.app

fun main() {
    val tag = "android-v1.1.0"
    val owner = "Gehrman-Sparrow-ark"
    val before = "https://github.com/$owner/lyrics-widget/releases/tag/$tag"
    val after = "https://github.com/$owner/lyra/releases/tag/$tag"
    check(LyraRepository.validatedReleaseUrl(tag, before) == before)
    check(LyraRepository.validatedReleaseUrl(tag, after) == after)
    check(LyraRepository.validatedReleaseUrl(tag, after + "?unexpected=true") == null)
    check(LyraRepository.validatedReleaseUrl(tag, after.replace("https://github.com/", "https://elsewhere.example/")) == null)
    check(LyraRepository.validatedReleaseUrl(tag, after.replace("/$owner/", "/different-owner/")) == null)
    check(LyraRepository.validatedReleaseUrl(tag, after.replace("1.1.0", "1.2.0")) == null)
    check(AndroidReleaseTags.newer(listOf(tag), "1.0.5") == listOf(tag))
    check(AndroidReleaseTags.newer(listOf(tag), "1.1.0-test9").isEmpty())
    println("8 release-link and version checks passed.")
}
