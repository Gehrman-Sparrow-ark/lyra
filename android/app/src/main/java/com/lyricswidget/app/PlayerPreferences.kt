package com.lyricswidget.app

import org.json.JSONArray

internal fun validAddedPlayer(value: String): Boolean = AndroidDomain.value("addedPlayer", "value" to value) as Boolean

internal fun validPlayerChoice(key: String): Boolean = AndroidDomain.value("playerChoice", "value" to key) as Boolean

internal fun parsePlayerChoices(raw: String): List<String> =
    AndroidDomain.strings(AndroidDomain.array("parsePlayers", "value" to raw))

internal fun togglePlayerChoice(current: List<String>, key: String): List<String> =
    AndroidDomain.strings(AndroidDomain.array("togglePlayer", "current" to JSONArray(current), "key" to key))
