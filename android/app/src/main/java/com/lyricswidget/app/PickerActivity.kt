package com.lyricswidget.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.core.graphics.ColorUtils

/** Windows-style search panel for choosing synced lyrics for the current song. */
class PickerActivity : AppCompatActivity() {
    private lateinit var panel: LinearLayout
    private lateinit var input: EditText
    private lateinit var autoBtn: AppCompatButton
    private lateinit var submitBtn: AppCompatButton
    private lateinit var closeBtn: AppCompatButton
    private lateinit var heading: TextView
    private lateinit var track: TextView
    private lateinit var info: TextView
    private lateinit var list: ListView
    private var displayedQuery = ""
    private var displayedTrack = ""
    private var panelColor = Color.BLACK
    private var ink = Color.WHITE
    private var primary = Color.WHITE
    private var lastArt: Bitmap? = null
    private data class PanelStyle(val background: String, val line: String, val radius: Int, val cover: Boolean, val appearance: LyraAppearance)
    private var lastStyle: PanelStyle? = null
    private val listener: () -> Unit = { refresh() }

    private val adapter = object : BaseAdapter() {
        private var rows: List<Cand> = emptyList()
        private var selected = -1
        private var songLength = 0.0

        fun update(items: List<Cand>, current: Int, recolor: Boolean, length: Double) {
            if (rows === items && selected == current && !recolor && songLength == length) return
            songLength = length
            rows = items
            selected = current
            notifyDataSetChanged()
        }

        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val candidate = getItem(position)
            return ((convertView as? ResultRow) ?: ResultRow()).apply { bind(candidate, position == selected) }
        }
    }

    private inner class ResultRow : LinearLayout(this@PickerActivity) {
        var boundCandidate: Cand? = null
            private set
        private val source = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        private val title = label(14f, bold = true).apply { maxLines = 2 }
        private val artist = label(12f).apply { maxLines = 1 }
        private val metadata = label(11f).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 2
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            minimumHeight = dp(54)
            addView(source, LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            })
            val song = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(title)
                addView(artist)
            }
            addView(song, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(metadata, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            })
        }

        fun bind(candidate: Cand, selected: Boolean) {
            boundCandidate = candidate
            isActivated = selected
            val surface = tint(if (selected) primary else ink, if (selected) 0.22f else 0.07f)
            val badge = ColorUtils.blendARGB(surface, primary, 0.12f)
            background = ripple(shape(surface, 10))
            source.text = if (candidate.source == "local") "Local" else candidate.source
            source.setTextColor(textOn(primary, badge))
            source.background = shape(badge, 10)
            title.text = candidate.title
            title.setTextColor(textOn(ink, surface))
            artist.text = candidate.artist
            artist.setTextColor(textOn(tint(ink, 0.75f), surface))
            artist.visibility = if (candidate.artist.isBlank()) View.GONE else View.VISIBLE
            metadata.text = listOfNotNull(
                candidate.duration.takeIf { it > 0 && it.isFinite() }?.let(::fmtTime),
                durationMatchLabel(lyricDurationTag(candidate.lrc).takeIf { it > 0 } ?: candidate.duration, LyricsStore.length)
            ).joinToString("\n")
            metadata.visibility = if (metadata.text.isEmpty()) View.GONE else View.VISIBLE
            metadata.setTextColor(textOn(tint(ink, 0.76f), surface))
            contentDescription = listOfNotNull(
                candidate.title, candidate.artist.takeIf { it.isNotBlank() }, source.text,
                metadata.text.takeIf { it.isNotBlank() }?.toString()?.replace('\n', ' '),
                "Selected".takeIf { selected }
            ).joinToString(", ")
        }
    }

    private fun label(size: Float, bold: Boolean = false) = TextView(this).apply {
        textSize = size
        ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        cornerRadius = dp(appAppearance.radius(radius)).toFloat()
        setColor(color)
        stroke?.let { setStroke(dp(1), it) }
    }

    private fun tint(color: Int, amount: Float): Int = ColorUtils.blendARGB(panelColor, color, amount)

    private fun textOn(color: Int, surface: Int): Int =
        if (ColorUtils.calculateContrast(color, surface) >= 4.5) color
        else if (ColorUtils.calculateLuminance(surface) > 0.179) Color.BLACK else Color.WHITE

    private fun ripple(surface: GradientDrawable): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(ink.withAlpha(0.20f)), surface, null)

    private fun button(text: String, action: () -> Unit) = AppCompatButton(this).apply {
        this.text = text
        textSize = 13f
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        minimumHeight = dp(48)
        setPadding(dp(12), 0, dp(12), 0)
        backgroundTintList = null
        setOnClickListener { action() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.init(this)
        val palette = lyraColor(Prefs.appAccent).style
        if (palette != 0) theme.applyStyle(palette, true)
        super.onCreate(savedInstanceState)
        DisplayRefreshRate.apply(this)
        LyricsStore.init(this)

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(12))
            isFocusableInTouchMode = true // Do not open the keyboard before the user wants it.
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val headerText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heading = label(17f, bold = true).apply {
            text = "Choose lyrics"
            maxLines = 1
        }
        track = label(12f).apply { maxLines = 1 }
        headerText.addView(heading)
        headerText.addView(track)
        header.addView(headerText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        closeBtn = button("✕") { finish() }.apply { contentDescription = "Close lyric search" }
        header.addView(closeBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        panel.addView(header)
        panel.addView(View(this).apply {
            background = lyraAccentRule(this@PickerActivity, Prefs.appAccent, dp(2).toFloat())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, dp(2)).apply { bottomMargin = dp(8) })

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        displayedQuery = LyricsStore.customQuery
        displayedTrack = LyricsStore.key()
        val restoredQuery = savedInstanceState?.takeIf { it.getString("track") == displayedTrack }
            ?.getString("query") ?: displayedQuery
        input = EditText(this).apply {
            hint = "Artist and song title"
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setText(restoredQuery)
            setSelection(length())
            setOnFocusChangeListener { _, _ -> updateFieldBackground() }
            setOnEditorActionListener { _, action, key ->
                when {
                    action != EditorInfo.IME_ACTION_SEARCH && key?.keyCode != KeyEvent.KEYCODE_ENTER -> false
                    key == null || (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) -> {
                        submit()
                        true
                    }
                    else -> true // Do not start a second search on hardware Enter key-up.
                }
            }
        }
        searchRow.addView(input, LinearLayout.LayoutParams(0, dp(48), 1f))
        autoBtn = button("Auto") {
            input.setText("")
            hideKeyboard()
            LyricsStore.autoSearch()
        }.apply { contentDescription = "Reset to automatic lyric search" }
        searchRow.addView(autoBtn, actionParams())
        submitBtn = button("Search") { submit() }
        searchRow.addView(submitBtn, actionParams())
        panel.addView(searchRow)

        info = label(12f).apply {
            setPadding(dp(2), dp(6), dp(2), dp(4))
            maxLines = 2
        }
        panel.addView(info)

        list = ListView(this).apply {
            adapter = this@PickerActivity.adapter
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = dp(4)
            setDrawSelectorOnTop(true)
            setOnItemClickListener { _, view, _, _ ->
                val candidate = (view as? ResultRow)?.boundCandidate
                if (candidate == null) return@setOnItemClickListener
                val trackKey = LyricsStore.key()
                fun choose() {
                    if (LyricsStore.hasPlayer && LyricsStore.key() == trackKey && LyricsStore.pick(candidate)) finish()
                }
                if (candidate.source == "local" && NativeLyrics.call("localConflict",
                        "duration" to LyricsStore.length, "speed" to LyricsStore.lyricSpeed,
                        "length" to (lyricDurationTag(candidate.lrc).takeIf { it > 0 } ?: candidate.duration)) == true) {
                    androidx.appcompat.app.AlertDialog.Builder(this@PickerActivity)
                        .setTitle("Different recording length")
                        .setMessage("These saved lyrics may be out of sync with this version. Use them anyway?")
                        .setPositiveButton("Use lyrics") { _, _ -> choose() }
                        .setNegativeButton("Cancel", null).show()
                } else choose()
            }
        }
        panel.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(panel)
        panel.requestFocus()

        val dm = resources.displayMetrics
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setLayout(minOf((dm.widthPixels * 0.94f).toInt(), dp(580)), minOf((dm.heightPixels * 0.82f).toInt(), dp(480)))
    }

    private fun actionParams() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply {
        marginStart = dp(6)
    }

    private fun updateFieldBackground() {
        input.background = shape(
            tint(ink, 0.08f), 24,
            tint(primary, if (input.hasFocus()) 0.90f else 0.33f)
        )
    }

    private fun updatePalette(): Boolean {
        val gradient = Prefs.appAccent !in legacyAccentIds
        val art = LyricsStore.art
        val style = PanelStyle(Prefs.bg, Prefs.line, Prefs.radius, Prefs.coverColors, appAppearance)
        if (art === lastArt && style == lastStyle) return false
        lastArt = art
        lastStyle = style
        val colors = if (gradient && (!Prefs.coverColors || art == null)) WidgetColors(
            com.google.android.material.color.MaterialColors.getColor(panel, com.google.android.material.R.attr.colorSurfaceContainer),
            com.google.android.material.color.MaterialColors.getColor(panel, com.google.android.material.R.attr.colorOnSurface)
        ) else widgetColors(art)
        val base = colors.background.withAlpha(1f)
        val preferredText = colors.ink.withAlpha(1f)
        val safeText = textOn(preferredText, base)
        val themeAccent = if (gradient)
            com.google.android.material.color.MaterialColors.getColor(panel, androidx.appcompat.R.attr.colorPrimary)
        else 0xFFE9D5BF.toInt()
        val nextPrimary = preferredText.takeIf { Prefs.line.isNotEmpty() && ColorUtils.calculateContrast(it, base) >= 4.5 }
            ?: themeAccent.takeIf { ColorUtils.calculateContrast(it, base) >= 4.5 }
            ?: safeText
        panelColor = base
        ink = safeText
        primary = nextPrimary
        val panelRadius = Prefs.radius.coerceIn(12, 32)
        panel.background = if (appAppearance == LyraAppearance.CLASSIC) shape(panelColor, panelRadius)
            else appAppearance.surface(this, panelColor, primary, panelRadius)
        heading.typeface = appAppearance.heading()
        closeBtn.text = when (appAppearance) {
            LyraAppearance.GLASS -> "×"
            LyraAppearance.FUTURE -> "⊗"
            else -> "✕"
        }
        heading.setTextColor(ink)
        track.setTextColor(tint(ink, 0.76f))
        info.setTextColor(tint(ink, 0.8f))
        input.setTextColor(textOn(ink, tint(ink, 0.08f)))
        input.setHintTextColor(textOn(tint(ink, 0.70f), tint(ink, 0.08f)))
        input.highlightColor = tint(primary, 0.30f)
        updateFieldBackground()
        val submitSurface = tint(primary, 0.23f)
        submitBtn.setTextColor(textOn(ink, submitSurface))
        submitBtn.background = ripple(shape(submitSurface, 24))
        val autoSurface = tint(ink, 0.12f)
        autoBtn.setTextColor(textOn(ink, autoSurface))
        autoBtn.background = ripple(shape(autoSurface, 24))
        closeBtn.setTextColor(ink)
        closeBtn.background = ripple(shape(Color.TRANSPARENT, 24))
        list.setSelector(StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(Color.TRANSPARENT, 10, primary))
            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        })
        return true
    }

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)
        panel.requestFocus()
    }

    private fun submit() {
        hideKeyboard()
        LyricsStore.search(input.text.toString())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("query", input.text.toString())
        outState.putString("track", displayedTrack)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        LyricsStore.addListener(listener)
        LyricsStore.notifyPicker(true)
        refresh()
    }

    override fun onStop() {
        LyricsStore.removeListener(listener)
        LyricsStore.notifyPicker(false)
        super.onStop()
    }

    private fun refresh() {
        val store = LyricsStore
        val currentTrack = store.key()
        if (displayedTrack != currentTrack || displayedQuery != store.customQuery) {
            displayedTrack = currentTrack
            displayedQuery = store.customQuery
            if (input.text.toString() != displayedQuery) {
                input.setText(displayedQuery)
                input.setSelection(input.length())
            }
            list.setSelection(0)
        }
        val trackLabel = listOf(store.title, store.artist).filter { it.isNotBlank() }.joinToString(" · ")
        track.text = trackLabel.ifBlank { "Play a song to choose its lyrics" }
        autoBtn.visibility = if (store.customQuery.isNotEmpty()) View.VISIBLE else View.GONE
        submitBtn.isEnabled = store.hasPlayer && store.title.isNotBlank()
        info.text = when {
            !submitBtn.isEnabled -> "No song detected."
            store.cands.isEmpty() && store.busy -> "Searching…"
            store.status.contains("retrying") -> "Some sources didn’t respond. Retrying automatically…"
            store.cands.isEmpty() && (store.status.contains("requests failed") || store.status.startsWith("search failed")) ->
                "Couldn’t reach the lyric sources. Tap Search to retry."
            store.cands.isEmpty() && store.status.contains("timed out") -> "Search timed out. Try again."
            store.cands.isEmpty() -> "Nothing found. Tap Search to retry or enter a different title."
            store.busy -> "Searching for more…"
            else -> "Tap a result to use it. Your choice is saved on this phone."
        }
        adapter.update(store.cands, store.curIndex, updatePalette(), store.length)
    }
}
