package com.lyricswidget.app

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.widget.PopupMenu
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.TooltipCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import android.graphics.Color
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import androidx.core.widget.doAfterTextChanged
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import java.util.Locale
import kotlin.math.roundToInt

/** Songs library, style controls, lyric tools, and system preferences. */
class MainActivity : AppCompatActivity() {
    private lateinit var wallpaper: WallpaperBackdrop
    private lateinit var wallpaperLayer: FrameLayout
    private lateinit var wallpaperImage: ImageView
    private var fallbackPhotoSaved = false
    private val chooseBlurredWallpaper = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { uri -> importWallpaper(uri, blur = true) }
    }
    private val chooseClearWallpaper = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { uri -> importWallpaper(uri, blur = false) }
    }

    private fun importWallpaper(uri: Uri, blur: Boolean) {
        val app = applicationContext
        LibraryIo.worker.execute {
            val chosen = runCatching { WallpaperPhoto.import(app, uri, blur) }
            LibraryIo.main.post {
                val expectedMode = if (blur) "blur" else "photo"
                if (!isFinishing && !isDestroyed && Prefs.appBackdrop == expectedMode) {
                    chosen.onSuccess {
                        applyWallpaperPhoto(it)
                        rebuildAtSameScroll()
                    }.onFailure { toast("Couldn’t open that photo. Choose a JPG or PNG.") }
                }
            }
        }
    }
    private lateinit var topTitle: TextView
    private lateinit var songActions: LinearLayout
    private lateinit var searchBox: FrameLayout
    private lateinit var searchInput: EditText
    private lateinit var searchButton: AppCompatImageButton
    private lateinit var searchBack: OnBackPressedCallback
    private lateinit var nav: BottomNavigationView
    private lateinit var timestampBackButton: View
    private var editingTimestamps = false
    private var editDraft = ""
    private var editOriginal = ""
    private var editCursor = 0
    private var editTrack = ""
    private var editPlayer: String? = null
    private var editTitle = ""
    private var editSaving = false
    private var editor: EditText? = null
    private var timestampStatus: TextView? = null
    private val pages = listOf("Songs", "Style", "Lyrics", "System")
    private val pageIcons = listOf(R.drawable.ui_songs, R.drawable.ui_style, R.drawable.ui_lyrics, R.drawable.ui_system)
    private var searchOpen = false
    private val glass get() = Prefs.appBackdrop != "solid"
    private var currentPage = 0
    private var songQuery = ""
    private var swipeIndex = 0
    private var songsById: Map<String, SavedSong> = emptyMap()
    private var swipeOrder: List<List<String>> = emptyList()
    private var lastSwipeMatches: List<PlayedSong> = emptyList()
    private var songShelf: LinearLayout? = null
    private var emptySongs: TextView? = null
    private val historyListener: () -> Unit = { renderSongs() }
    private val exportBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) PortableBackup.export(this, uri) { result ->
            toast(result.fold({ "Backup saved: $it lyric files, settings, speeds and song history." },
                { "Backup failed: ${it.message ?: "storage error"}" }))
        }
    }
    private val importBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) MaterialAlertDialogBuilder(this)
            .setTitle("Restore backup?")
            .setMessage("Restores saved settings and replaces lyric files and timing settings with matching names. Other saved lyrics stay on this device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Restore") { _, _ ->
                PortableBackup.restore(this, uri) { result ->
                    result.onSuccess {
                        toast("Restored $it lyric files. Android permissions must be granted separately.")
                        if (!isDestroyed && !isFinishing) {
                            LauncherIcon.apply(this, Prefs.whiteLogo)
                            applyAppMode()
                            recreate()
                        }
                    }.onFailure { toast("Restore failed: ${it.message ?: "invalid backup"}") }
                }
            }.show()
    }

    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var previewHost: WidgetPreviewFrame
    private lateinit var preview: LyricsCard
    private var nowText: TextView? = null
    private var offsetText: TextView? = null
    private var speedButton: MaterialButton? = null
    private var previewArt: Bitmap? = null
    private var initialScrollY: Int? = null
    private var speedDialog: androidx.appcompat.app.AlertDialog? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshPreview() }
    private val storeListener: () -> Unit = { updateNow() }
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importLrc(uri)
    }

    private val bgSwatches = listOf("#000000", "#0B0B10", "#1B1410", "#16213E", "#1F2A1F", "#2B1B2E", "#3B1F1F", "#2B2B2B", "#FFFFFF")
    private val lineSwatches = listOf("", "#FFFFFF", "#E9D5BF", "#FFD166", "#FF8FA3", "#B39DDB", "#80DEEA", "#A5D6A7", "#FFAB91", "#1B1410")

    private fun themeColor(attr: Int): Int = MaterialColors.getColor(this, attr, 0xFF888888.toInt())
    private val cOnSurface get() = themeColor(com.google.android.material.R.attr.colorOnSurface)
    private val cPrimary get() = themeColor(androidx.appcompat.R.attr.colorPrimary)
    private val cSurface get() = themeColor(com.google.android.material.R.attr.colorSurface)
    private val cCard get() = themeColor(com.google.android.material.R.attr.colorSurfaceContainer)

    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.init(this)
        if (glass) theme.applyStyle(R.style.Theme_Lyrics_Wallpaper, true)
        val palette = when (Prefs.appAccent) {
            "ocean" -> R.style.AppAccent_Ocean
            "forest" -> R.style.AppAccent_Forest
            "lavender" -> R.style.AppAccent_Lavender
            else -> 0
        }
        if (palette != 0) theme.applyStyle(palette, true)
        super.onCreate(savedInstanceState)
        LyricsStore.init(this)

        currentPage = savedInstanceState?.getInt("page", 0)?.coerceIn(0, 3) ?: 0
        songQuery = savedInstanceState?.getString("songQuery").orEmpty()
        swipeIndex = savedInstanceState?.getInt("swipeIndex", 0) ?: 0
        searchOpen = savedInstanceState?.getBoolean("searchOpen") == true
        if (savedInstanceState?.getBoolean("editingTimestamps") == true) {
            editingTimestamps = true
            editDraft = savedInstanceState.getString("editDraft").orEmpty()
            editOriginal = savedInstanceState.getString("editOriginal").orEmpty()
            editTrack = savedInstanceState.getString("editTrack").orEmpty()
            editPlayer = savedInstanceState.getString("editPlayer")
            editTitle = savedInstanceState.getString("editTitle").orEmpty()
            editCursor = savedInstanceState.getInt("editCursor")
        }

        val backdropMode = Prefs.appBackdrop
        wallpaper = WallpaperBackdrop(this, cSurface, backdropMode) { shown ->
            wallpaperLayer.visibility = if (shown) View.VISIBLE else View.GONE
        }
        // Keep the Test 2 window setup for Transparent: set the wallpaper flags
        // before installing the normal root, with no photo surface in the view tree.
        val photoLayer = backdropMode == "blur" || backdropMode == "photo"
        if (!photoLayer) wallpaper.attach()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            if (!glass) setBackgroundColor(cSurface)
        }
        root.addView(buildToolbar(), LinearLayout.LayoutParams(-1, -2))
        searchBox = buildSearchBox()
        root.addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(16), dp(2), dp(16), dp(8))
        })
        searchBack = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() { if (editingTimestamps) closeTimestampEditor() else toggleSearch(false) }
        }
        onBackPressedDispatcher.addCallback(this, searchBack)
        previewHost = WidgetPreviewFrame(this).apply {
            setPadding(dp(8), dp(16), dp(8), dp(16))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF2A3350.toInt(), 0xFF8C8196.toInt(), 0xFFC9B79C.toInt())
            ).apply { cornerRadius = dp(18).toFloat() }
        }
        preview = LyricsCard(this)
        previewHost.addView(preview, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL))

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(18))
        }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content, FrameLayout.LayoutParams(-1, -2))
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(View(this).apply { setBackgroundColor(cOnSurface.withAlpha(0.14f)) },
            LinearLayout.LayoutParams(-1, dp(1)))
        nav = BottomNavigationView(this).apply {
            labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
            setItemHorizontalTranslationEnabled(false)
            setBackgroundColor(if (glass) cCard.withAlpha(0.66f) else cCard)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            val colors = ColorStateList(states, intArrayOf(cOnSurface, cOnSurface.withAlpha(0.72f)))
            itemIconTintList = colors
            itemTextColor = colors
            itemActiveIndicatorColor = ColorStateList.valueOf(cPrimary.withAlpha(0.23f))
            itemIconSize = dp(20)
            pages.forEachIndexed { index, title ->
                menu.add(0, 100 + index, index, title).setIcon(pageIcons[index])
            }
            selectedItemId = currentPage + 100
            setOnItemSelectedListener { item ->
                if (currentPage == 0 && item.itemId != 100 && searchOpen) toggleSearch(false)
                currentPage = item.itemId - 100
                buildContent()
                scroll.scrollTo(0, 0)
                true
            }
        }
        root.addView(nav, LinearLayout.LayoutParams(-1, -2))
        if (photoLayer) {
            val blur = backdropMode == "blur"
            wallpaperImage = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            wallpaperLayer = FrameLayout(this).apply {
                visibility = View.GONE
                addView(wallpaperImage, FrameLayout.LayoutParams(-1, -1))
                addView(View(this@MainActivity).apply {
                    setBackgroundColor(cSurface.withAlpha(if (blur) 0.46f else 0.32f))
                },
                    FrameLayout.LayoutParams(-1, -1))
            }
            val canvas = FrameLayout(this).apply {
                addView(wallpaperLayer, FrameLayout.LayoutParams(-1, -1))
                addView(root, FrameLayout.LayoutParams(-1, -1))
            }
            setContentView(canvas)
            wallpaper.attach()
            if (WallpaperPhoto.exists(this, blur)) {
                fallbackPhotoSaved = true
                val app = applicationContext
                LibraryIo.worker.execute {
                    val photo = WallpaperPhoto.read(app, blur)
                    LibraryIo.main.post { if (!isFinishing && !isDestroyed) applyWallpaperPhoto(photo) }
                }
            }
        } else {
            setContentView(root)
        }
        root.requestFocus()
        buildContent()
        refreshPreview()
        initialScrollY = savedInstanceState?.getInt("settingsScroll")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("settingsScroll", scroll.scrollY)
        outState.putInt("page", currentPage)
        outState.putString("songQuery", songQuery)
        outState.putBoolean("searchOpen", searchOpen)
        outState.putInt("swipeIndex", swipeIndex)
        if (editingTimestamps && editDraft.length + editOriginal.length <= 90_000) {
            outState.putBoolean("editingTimestamps", true)
            outState.putString("editDraft", editDraft)
            outState.putString("editOriginal", editOriginal)
            outState.putString("editTrack", editTrack)
            outState.putString("editPlayer", editPlayer)
            outState.putString("editTitle", editTitle)
            outState.putInt("editCursor", editor?.selectionStart ?: editCursor)
        }
    }

    override fun onResume() {
        super.onResume()
        DisplayRefreshRate.apply(this)
        Prefs.sp.registerOnSharedPreferenceChangeListener(prefListener)
        LyricsStore.addListener(storeListener)
        SongHistory.listeners.add(historyListener)
        if (Prefs.autoUpdate) checkUpdates(false)
        LyricsService.reconnect(this)
        LyricsService.instance?.refresh()
        val y = initialScrollY ?: scroll.scrollY
        initialScrollY = null
        buildContent()
        scroll.post { scroll.scrollTo(0, y) }
        refreshPreview()
    }

    override fun onPause() {
        speedDialog?.dismiss()
        SongPlayer.cancelPending()
        Prefs.sp.unregisterOnSharedPreferenceChangeListener(prefListener)
        LyricsStore.removeListener(storeListener)
        SongHistory.listeners.remove(historyListener)
        LyricsService.instance?.refresh(rescan = true)
        super.onPause()
    }

    private fun showWidgetNow() {
        val message = when {
            !notifAccess() -> "Allow Notification access in Setup first."
            !overlayOk() -> "Allow Display over other apps in Setup first."
            LyricsService.instance?.showWidgetNow() != true -> {
                Prefs.enabled = true
                LyricsService.reconnect(this)
                "Connecting to Android media. Try Show widget now again in a moment."
            }
            else -> return
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    // ---- preview ----
    private fun demo() = CardState(
        "Song title", "Artist name", previewArt,
        listOf(
            Line(0.0, "Your lyrics will look like this"),
            Line(5.0, "Lines before the one being sung"),
            Line(10.0, "The line being sung stands out"),
            Line(15.0, "Tap a line in the widget to fix timing"),
            Line(20.0, "Drag the top bar to move it"),
            Line(25.0, "Next lines wait below")
        ),
        2, "", true, 95.0, 230.0
    )

    private fun refreshPreview() {
        previewArt = LyricsStore.art.takeIf { Prefs.coverColors }
        preview.rebuild()
        previewHost.widthPercent = Prefs.widthPct
        preview.render(demo())
    }

    // ---- small view helpers ----
    private fun label(text: String, size: Float = 14f, alpha: Float = 1f, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(cOnSurface.withAlpha(alpha))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun panelBackground(rounding: Int, color: Int, alpha: Float = 0.55f) =
        GradientDrawable().apply {
            cornerRadius = dp(rounding).toFloat()
            setColor(if (glass) color.withAlpha(alpha) else color)
            setStroke(dp(1), cOnSurface.withAlpha(if (glass) 0.24f else 0.08f))
        }

    private fun section(title: String, build: LinearLayout.() -> Unit) {
        content.addView(label(title, 14f, 0.88f, true).apply { setPadding(dp(3), dp(15), 0, dp(7)) })
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = panelBackground(16, cCard)
        }
        card.build()
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    private fun LinearLayout.gap(h: Int = 8) = addView(View(context), LinearLayout.LayoutParams(1, dp(h)))

    private fun LinearLayout.switchRow(title: String, sub: String?, get: () -> Boolean, set: (Boolean) -> Unit) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), dp(12), dp(4)) }
        col.addView(label(title))
        if (sub != null) col.addView(label(sub, 12f, 0.6f))
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(MaterialSwitch(context).apply {
            isChecked = get()
            setOnCheckedChangeListener { _, v -> set(v) }
        })
        addView(row)
    }

    private fun LinearLayout.sliderRow(title: String, from: Int, to: Int, initial: Int, unit: String, step: Int = 1, onChange: (Int) -> Unit) {
        val snapped = (from + ((initial.coerceIn(from, to) - from).toFloat() / step).roundToInt() * step).coerceIn(from, to)
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val valueView = label("$snapped$unit", 13f, 0.7f)
        head.addView(label(title), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(valueView)
        addView(head)
        addView(Slider(context).apply {
            valueFrom = from.toFloat()
            valueTo = to.toFloat()
            stepSize = step.toFloat()
            this.value = snapped.toFloat()
            addOnChangeListener { _, v, fromUser ->
                if (fromUser) {
                    valueView.text = "${v.toInt()}$unit"
                    onChange(v.toInt())
                }
            }
        })
    }

    private fun LinearLayout.segmented(title: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
        addView(label(title))
        val group = MaterialButtonToggleGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        val ids = ArrayList<Int>()
        for (o in options) {
            val b = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = o
                textSize = 12f
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                setPaddingRelative(dp(4), paddingTop, dp(4), paddingBottom)
                id = View.generateViewId()
            }
            ids.add(b.id)
            group.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        group.check(ids[selected.coerceIn(0, ids.size - 1)])
        group.addOnButtonCheckedListener { _, id, checked -> if (checked) onSelect(ids.indexOf(id)) }
        addView(group)
        gap()
    }

    private fun LinearLayout.swatches(title: String, values: List<String>, current: String, glyphs: Map<String, String>, onPick: (String) -> Unit) {
        addView(label(title))
        val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(6)) }
        val all = values + "custom"
        for (v in all) {
            val isCustom = v == "custom"
            val selected = !isCustom && v == current || isCustom && current !in values
            val fill = when {
                isCustom -> if (current !in values && current.startsWith("#")) parseColorOr(current, Color.GRAY) else Color.TRANSPARENT
                v == "" -> cPrimary
                else -> parseColorOr(v, Color.GRAY)
            }
            val dot = TextView(context).apply {
                gravity = Gravity.CENTER
                text = if (isCustom) "#" else glyphs[v] ?: ""
                textSize = 14f
                setTextColor(if (luminance(fill) > 0.6 && fill != Color.TRANSPARENT) Color.BLACK else Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(fill)
                    setStroke(dp(if (selected) 3 else 1), if (selected) cPrimary else cOnSurface.withAlpha(0.35f))
                }
                setOnClickListener { if (isCustom) askHex(onPick) else onPick(v) }
            }
            strip.addView(dot, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })
        }
        addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(strip) })
        gap()
    }

    private fun askHex(onPick: (String) -> Unit) {
        val et = EditText(this).apply {
            hint = "#RRGGBB"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setSingleLine()
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Custom colour")
            .setView(FrameLayout(this).apply { setPadding(dp(24), dp(8), dp(24), 0); addView(et) })
            .setPositiveButton("Use") { _, _ ->
                var t = et.text.toString().trim()
                if (!t.startsWith("#")) t = "#$t"
                try {
                    Color.parseColor(t)
                    onPick(t.uppercase())
                    buildContent()
                } catch (e: Exception) {
                    Toast.makeText(this, "Not a valid colour", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun actionButton(title: String, action: () -> Unit) =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = title
            isAllCaps = false
            minimumHeight = dp(52)
            minWidth = 0
            minimumWidth = 0
            setPaddingRelative(dp(10), paddingTop, dp(10), paddingBottom)
            setOnClickListener { action() }
        }

    private fun LinearLayout.action(title: String, onClick: () -> Unit): MaterialButton =
        actionButton(title, onClick).also {
            addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        }

    private fun LinearLayout.buttons(vararg items: Pair<String, () -> Unit>) {
        if (items.size == 1) {
            action(items[0].first, items[0].second)
            return
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBaselineAligned(false)
        }
        for ((index, item) in items.withIndex()) {
            row.addView(actionButton(item.first, item.second),
                LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (index > 0) marginStart = dp(5)
                    if (index < items.lastIndex) marginEnd = dp(5)
                })
        }
        addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    // ---- permissions ----
    private fun notifAccess() = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
    private fun overlayOk() = Settings.canDrawOverlays(this)

    private fun LinearLayout.setupRow(title: String, ok: Boolean, action: () -> Unit) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(title))
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (ok) {
            row.addView(label("✓ On", 13f, 0.8f, true).apply { setTextColor(cPrimary) })
        } else {
            row.addView(MaterialButton(context).apply { text = "Allow"; setOnClickListener { action() } })
        }
        addView(row)
        gap()
    }

    // ---- lyrics actions ----
    private fun updateNow() {
        val s = LyricsStore
        nowText?.text = if (s.hasPlayer) "${s.title}${if (s.artist.isNotEmpty()) " - " + s.artist else ""}\n" +
            (if (s.lines.isNotEmpty()) "Lyrics: ${s.srcLabel}" else s.status.ifEmpty { "No lyrics yet" })
        else "No music playing"
        offsetText?.text = "Timing: ${if (s.offset > 0) "+" else ""}${"%.1f".format(s.offset)}s"
        speedButton?.let {
            val title = "Lyric speed: ${s.lyricSpeed}%"
            if (it.text.toString() != title) it.text = title
            it.isEnabled = s.hasPlayer
        }
        timestampStatus?.let {
            val status = if (!sameEditTrack()) "Song changed. Switch back to stamp or save."
                else if (s.positionKnown) "Player position: " + Lrc.stamp(s.curPos()).removeSurrounding("[", "]")
                else "Player position unavailable"
            if (it.text.toString() != status) it.text = status
        }
        val art = s.art.takeIf { Prefs.coverColors }
        if (art !== previewArt) {
            previewArt = art
            preview.render(demo())
        }
    }

    private fun showLyricSpeed() {
        val store = LyricsStore
        if (!store.hasPlayer || speedDialog?.isShowing == true) return
        val track = store.key()
        val player = store.mediaController?.packageName
        fun sameTrack() = store.hasPlayer && store.key() == track && store.mediaController?.packageName == player
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(12))
        }
        val value = label("", 17f, 1f, true)
        panel.addView(label("Changes lyric timing only. It does not change the player’s speed.", 13f))
        panel.gap(12)
        panel.addView(value)
        val slider = Slider(this).apply {
            valueFrom = 50f
            valueTo = 200f
            stepSize = 1f
            this.value = store.lyricSpeed.toFloat()
            contentDescription = "Lyric speed percentage"
        }
        panel.addView(slider)
        val exact = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(3))
            contentDescription = "Set exact percentage"
            hint = "50–200%"
            maxLines = 1
            setText(store.lyricSpeed.toString())
        }
        panel.addView(exact)
        panel.buttons("−1%" to { if (sameTrack()) store.setLyricSpeed(store.lyricSpeed - 1) },
            "+1%" to { if (sameTrack()) store.setLyricSpeed(store.lyricSpeed + 1) },
            "Apply %" to {
                val percent = exact.text.toString().toIntOrNull()
                if (percent == null || percent !in 50..200) exact.error = "Enter 50–200"
                else if (sameTrack()) store.setLyricSpeed(percent)
            })
        val estimateLabel = label("", 13f, 0.8f)
        val applyEstimate = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        panel.addView(estimateLabel)
        panel.addView(applyEstimate)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Lyric speed")
            .setView(ScrollView(this).apply { addView(panel) })
            .setNeutralButton("Reset to 100%") { _, _ ->
                if (sameTrack()) store.setLyricSpeed(100)
            }
            .setPositiveButton("Done", null)
            .create()
        val sync: () -> Unit = {
            if (!sameTrack()) {
                dialog.dismiss()
            } else {
                val speed = store.lyricSpeed
                if (slider.value != speed.toFloat()) slider.value = speed.toFloat()
                if (value.text.toString() != "$speed%") {
                    value.text = "$speed%"
                    exact.setText(speed.toString())
                }
                val e = store.speedEstimate
                val summary = if (e == null) "No estimate yet. The player and lyrics need usable durations."
                else "${if (e.approximate) "Rough estimate" else "Estimated speed"}: ${formatDuration(e.lyric)} ÷ ${formatDuration(e.song)} = ${e.percent}%" +
                    "\n${if (e.approximate) "Approx. time match" else "Time match"}: ${durationMatchPercent(e.lyric, e.song)}% (durations only)" +
                    if (e.approximate) "\nUses the last timed lyric; an outro can skew it." else ""
                if (estimateLabel.text.toString() != summary) estimateLabel.text = summary
                applyEstimate.visibility = if (e?.canApply == true) View.VISIBLE else View.GONE
                if (e != null) {
                    val action = "Use ${e.percent}%"
                    if (applyEstimate.text.toString() != action) applyEstimate.text = action
                }
            }
        }
        slider.addOnChangeListener { _, number, fromUser ->
            if (fromUser && sameTrack()) {
                store.setLyricSpeed(number.toInt())
            }
        }
        applyEstimate.setOnClickListener {
            if (sameTrack()) store.useSpeedEstimate()
        }
        dialog.setOnDismissListener {
            store.removeListener(sync)
            if (speedDialog === dialog) speedDialog = null
        }
        speedDialog = dialog
        store.addListener(sync)
        dialog.show()
        sync()
    }

    private fun formatDuration(seconds: Double): String {
        val n = seconds.roundToInt()
        return String.format(Locale.ROOT, "%d:%02d", n / 60, n % 60)
    }

    private fun importLrc(uri: Uri) {
        val text = try {
            contentResolver.openInputStream(uri)?.use { readBounded(it, PortableBackup.MAX_LRC) }
        } catch (e: Exception) { null }
        val ok = text != null && LyricsStore.importLrc(text.removePrefix("\uFEFF"))
        Toast.makeText(this, if (ok) "Lyrics imported" else "That file has no timed lyrics (or nothing is playing)", Toast.LENGTH_LONG).show()
    }

    // ---- the screen ----
    private fun buildContent() {
        editor?.let { editCursor = it.selectionStart.coerceAtLeast(0) }
        content.removeAllViews()
        editor = null
        timestampStatus = null
        nowText = null
        offsetText = null
        speedButton = null
        songShelf = null
        emptySongs = null
        topTitle.text = if (editingTimestamps) "Timestamps" else pages[currentPage]
        nav.visibility = if (editingTimestamps) View.GONE else View.VISIBLE
        timestampBackButton.visibility = if (editingTimestamps) View.VISIBLE else View.GONE
        updateSearchChrome()
        if (editingTimestamps) buildTimestampPage()
        else when (currentPage) {
            0 -> buildSongs()
            1 -> buildStyle()
            2 -> buildLyricPage()
            3 -> buildSystem()
        }
        updateNow()
    }

    private fun buildStyle() {
        content.addView(previewHost, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(4) })
        val dm = resources.displayMetrics
        val screenDp = (dm.heightPixels / dm.density).toInt()

        section("Widget") {
            switchRow("Show lyrics widget", null, { Prefs.enabled }) {
                Prefs.enabled = it
                if (it) LyricsStore.undismiss()
            }
            buttons("Show widget now" to { showWidgetNow() })
            gap()
            switchRow("Hide when paused", null, { Prefs.hideWhenPaused }) { Prefs.hideWhenPaused = it }
            switchRow("Hide when no lyrics found", null, { Prefs.hideNoLyrics }) { Prefs.hideNoLyrics = it }
        }

        section("App appearance") {
            val accentKeys = listOf("wallpaper", "classic", "ocean", "forest", "lavender")
            val accentLabels = listOf("System colours (Android 12+)", "Classic", "Ocean", "Forest", "Lavender")
            val active = accentKeys.indexOf(Prefs.appAccent).coerceAtLeast(0)
            buttons("App colour: ${accentLabels[active]}" to {
                val picker = MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("App colour")
                    .setSingleChoiceItems(accentLabels.toTypedArray(), active) { dialog, i ->
                        dialog.dismiss()
                        if (accentKeys[i] != Prefs.appAccent) {
                            Prefs.appAccent = accentKeys[i]
                            recreate()
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .create()
                picker.show()
            })
        }

        section("Widget look") {
            addView(label("Presets"))
            gap(4)
            buttons(
                "Lyrics only" to { Prefs.applyPreset("lyrics"); buildContent() },
                "Default" to { Prefs.applyPreset("default"); buildContent() },
                "Player" to { Prefs.applyPreset("player"); buildContent() }
            )
            gap(12)
            switchRow("Match song cover colours", null, { Prefs.coverColors }) {
                Prefs.coverColors = it
            }
            swatches("Manual background", bgSwatches, Prefs.bg, emptyMap()) { Prefs.bg = it; buildContent() }
            swatches("Lyrics colour", lineSwatches, Prefs.line, mapOf("" to "A")) { Prefs.line = it; buildContent() }
            sliderRow("Transparency", 0, 80, 100 - Prefs.bgOpacity, "%") { Prefs.bgOpacity = 100 - it }
            sliderRow("Text size", 70, 140, Prefs.textScale, "%", 5) { Prefs.textScale = it }
            sliderRow("Corner roundness", 0, 40, Prefs.radius, "dp") { Prefs.radius = it }
            sliderRow("Width", 60, 100, Prefs.widthPct, "%") { Prefs.widthPct = it }
            gap()
            segmented("Lyric lines shown", listOf("1", "3", "5"), when (Prefs.visibleLines) { 1 -> 0; 5 -> 2; else -> 1 }) {
                Prefs.visibleLines = intArrayOf(1, 3, 5)[it]
            }
            segmented("Alignment", listOf("Centre", "Left"), if (Prefs.alignLeft) 1 else 0) { Prefs.alignLeft = it == 1 }
        }

        section("Card contents") {
            switchRow("Album art", null, { Prefs.showArt }) { Prefs.showArt = it }
            switchRow("Song title and artist", null, { Prefs.showTitle }) { Prefs.showTitle = it }
            switchRow("Progress bar", null, { Prefs.showProgress }) { Prefs.showProgress = it }
            switchRow("Previous / play / next buttons", null, { Prefs.showControls }) { Prefs.showControls = it }
        }

        section("Position") {
            switchRow("Lock position", null, { Prefs.lockPos }) { Prefs.lockPos = it }
            sliderRow("Distance from top", 0, (screenDp - 120).coerceAtLeast(100), if (Prefs.posY >= 0) Prefs.posY else defaultTopDp(this@MainActivity), "dp") { Prefs.posY = it }
            sliderRow("Left / right", -200, 200, Prefs.posX, "dp") { Prefs.posX = it }
            gap()
            buttons("Reset position" to { Prefs.posY = -1; Prefs.posX = 0; buildContent() })
        }

    }

    private fun buildLyricPage() {
        section("Now playing") {
            nowText = label("", 15f, 0.95f, true)
            addView(nowText)
        }
        section("Lyrics source") {
            action("Choose lyrics") { startActivity(Intent(this@MainActivity, PickerActivity::class.java)) }
            action("Reload lyrics") { LyricsStore.reload() }
        }
        section("Timing") {
            offsetText = label("", 14f, 0.8f)
            addView(offsetText)
            gap(6)
            buttons(
                "Earlier 0.5s" to { LyricsStore.nudge(0.5) },
                "Later 0.5s" to { LyricsStore.nudge(-0.5) }
            )
            gap(4)
            speedButton = action("Lyric speed") { showLyricSpeed() }
        }
        section("Edit & import") {
            action("Edit lines & timestamps", ::showTimestampEditor)
            action("Import .lrc") { importLauncher.launch(arrayOf("*/*")) }
        }
    }

    private fun rebuildAtSameScroll() {
        val y = scroll.scrollY
        buildContent()
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun applyWallpaperPhoto(photo: Bitmap?) {
        wallpaperImage.setImageBitmap(photo)
        fallbackPhotoSaved = photo != null
        wallpaper.setPhotoAvailable(fallbackPhotoSaved)
    }

    private fun forgetWallpaperPhoto() {
        val app = applicationContext
        val blur = Prefs.appBackdrop == "blur"
        LibraryIo.worker.execute { WallpaperPhoto.clear(app, blur) }
        applyWallpaperPhoto(null)
        rebuildAtSameScroll()
    }

    private fun chooseRefreshRate() {
        val choices = RefreshRateSelection.choices
        val rates = DisplayRefreshRate.supportedRates(DisplayRefreshRate.display(this))
        val available = choices.map { it == 0 || RefreshRateSelection.preferredRate(it, rates) > 0f }
        val names = choices.mapIndexed { i, hz ->
            when {
                hz == 0 -> "Phone default"
                available[i] -> "$hz Hz"
                else -> "$hz Hz (unavailable)"
            }
        }
        val adapter = object : android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_single_choice, names) {
            override fun areAllItemsEnabled(): Boolean = false
            override fun isEnabled(position: Int): Boolean = available[position]
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                super.getView(position, convertView, parent).apply { isEnabled = available[position] }
        }
        val checked = choices.indexOf(Prefs.refreshRateHz).takeIf { it >= 0 && available[it] } ?: 0
        MaterialAlertDialogBuilder(this)
            .setTitle("Refresh rate")
            .setSingleChoiceItems(adapter, checked) { dialog, which ->
                if (available[which]) {
                    Prefs.refreshRateHz = choices[which]
                    DisplayRefreshRate.apply(this)
                    dialog.dismiss()
                    rebuildAtSameScroll()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun buildSystem() {
        val white = Prefs.whiteLogo
        val logo = ImageView(this).apply {
            setImageResource(if (white) R.drawable.lyra_white else R.drawable.lyra_black)
            contentDescription = "Lyra logo. Switch logo and theme."
            isFocusable = true
            val gesture = android.view.GestureDetector(this@MainActivity,
                object : android.view.GestureDetector.SimpleOnGestureListener() {
                    override fun onDown(e: MotionEvent) = true
                    override fun onDoubleTap(e: MotionEvent): Boolean = performClick()
                })
            setOnTouchListener { _, event -> gesture.onTouchEvent(event) }
            setOnClickListener {
                val useWhite = !Prefs.whiteLogo
                if (!LauncherIcon.apply(this@MainActivity, useWhite)) {
                    toast("Couldn’t update the launcher icon.")
                    return@setOnClickListener
                }
                Prefs.whiteLogo = useWhite
                Prefs.appMode = if (useWhite) "light" else "dark"
                setImageResource(if (useWhite) R.drawable.lyra_white else R.drawable.lyra_black)
                applyAppMode()
                rebuildAtSameScroll()
            }
            androidx.appcompat.widget.TooltipCompat.setTooltipText(this, "Double-tap to switch logo and theme")
        }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(12), dp(4), dp(14))
            addView(logo, LinearLayout.LayoutParams(dp(84), dp(84)).apply { marginEnd = dp(16) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(label("LYRA", 24f, 1f, true).apply { letterSpacing = 0.19f })
                addView(label("LYRICS WIDGET", 11f, 0.75f).apply { letterSpacing = 0.17f })
            })
        }, LinearLayout.LayoutParams(-1, -2))
        section("App theme") {
            val modes = listOf("system", "light", "dark")
            segmented("Appearance", listOf("System", "White", "Dark"), modes.indexOf(Prefs.appMode)) { i ->
                if (Prefs.appMode != modes[i]) { Prefs.appMode = modes[i]; applyAppMode() }
            }
        }
        section("Phone wallpaper") {
            val types = listOf("solid", "transparent", "blur", "photo")
            val labels = arrayOf("Off", "Transparent", "Blurred", "Custom photo")
            action("Backdrop: ${labels[types.indexOf(Prefs.appBackdrop).coerceAtLeast(0)]}") {
                MaterialAlertDialogBuilder(this@MainActivity).setTitle("Backdrop")
                    .setSingleChoiceItems(labels, types.indexOf(Prefs.appBackdrop)) { dialog, i ->
                        dialog.dismiss()
                        if (Prefs.appBackdrop != types[i]) {
                            Prefs.appBackdrop = types[i]
                            if (types[i] != "solid") Prefs.appAccent = "wallpaper"
                            recreate()
                        }
                    }.setNegativeButton("Cancel", null).show()
            }
            if (Prefs.appBackdrop == "blur" || Prefs.appBackdrop == "photo") {
                action(if (fallbackPhotoSaved) "Change wallpaper photo" else "Choose wallpaper photo") {
                    if (Prefs.appBackdrop == "blur") chooseBlurredWallpaper.launch(arrayOf("image/*"))
                    else chooseClearWallpaper.launch(arrayOf("image/*"))
                }
                if (fallbackPhotoSaved) action("Remove wallpaper photo", ::forgetWallpaperPhoto)
            }
        }
        section("Display") {
            val hz = Prefs.refreshRateHz
            val rates = DisplayRefreshRate.supportedRates(DisplayRefreshRate.display(this@MainActivity))
            val choice = when {
                hz == 0 -> "Phone default"
                RefreshRateSelection.preferredRate(hz, rates) == 0f -> "Phone default"
                else -> "$hz Hz"
            }
            action("Refresh rate: $choice", ::chooseRefreshRate)
        }
        section("Lock screen") {
            switchRow("Show lyrics widget", "Shows lyrics over the lock screen during playback. Anyone can see them.",
                { Prefs.lockScreenWidget }) { Prefs.lockScreenWidget = it }
        }
        section("Backup & restore") {
            action("Export backup") { exportBackup.launch("lyrics-widget-backup.json") }
            action("Import backup") { importBackup.launch(arrayOf("*/*")) }
        }
        section("Updates") {
            addView(label("Version ${installedVersion()}", 16f, 1f, true))
            switchRow("Automatically check for updates", null, { Prefs.autoUpdate }) {
                Prefs.autoUpdate = it
                if (it) checkUpdates(false)
            }
            buttons("Check for updates" to { checkUpdates(true) })
        }
        section("Setup") {
            setupRow("Notification access", notifAccess()) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            setupRow("Display over other apps", overlayOk()) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            buttons(
                "Battery settings" to { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
                "App info" to { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            )

        }

        section("Privacy") {
            buttons("Lyric search & data" to {
                MaterialAlertDialogBuilder(this@MainActivity).setTitle("Lyric search & data")
                    .setMessage("Song titles and artists are sent to lyric providers to find lyrics. History and saved lyric files stay on your device unless you export them.")
                    .setPositiveButton("Done", null).show()
            })
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    @Suppress("DEPRECATION")
    private fun installedVersion() = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()

    private fun checkUpdates(manual: Boolean) {
        AndroidUpdates.check(installedVersion(), manual) { result ->
            if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@check
            result.onSuccess { available ->
                if (available != null) {
                    MaterialAlertDialogBuilder(this).setTitle("Android ${available.first} is available")
                        .setMessage("Open the official GitHub release for its APK and installation instructions.")
                        .setNegativeButton("Later", null)
                        .setPositiveButton("Open release") { _, _ ->
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(available.second))) }
                                .onFailure { toast("No browser is available.") }
                        }.show()
                } else if (manual) toast("No newer Android release found.")
            }.onFailure {
                if (manual) MaterialAlertDialogBuilder(this).setTitle("Couldn’t check for updates")
                    .setMessage("You can still check the Android releases in your browser.")
                    .setNegativeButton("Close", null)
                    .setPositiveButton("Open releases") { _, _ ->
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AndroidUpdates.RELEASES))) }
                            .onFailure { toast("No browser is available.") }
                    }.show()
            }
        }
    }

    private fun sameEditTrack(): Boolean = LyricsStore.hasPlayer && LyricsStore.key() == editTrack &&
        LyricsStore.mediaController?.packageName == editPlayer

    private fun showTimestampEditor() {
        val store = LyricsStore
        if (!store.hasPlayer) { toast("Play a song first."); return }
        editTrack = store.key()
        editPlayer = store.mediaController?.packageName
        editTitle = store.title
        editDraft = store.editorText()
        editOriginal = editDraft
        editCursor = 0
        editingTimestamps = true
        buildContent()
        scroll.scrollTo(0, 0)
    }

    private fun leaveTimestampEditor() {
        editor?.let { getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0) }
        editingTimestamps = false
        buildContent()
        scroll.scrollTo(0, 0)
    }

    private fun closeTimestampEditor() {
        if (editSaving) return
        if (editDraft == editOriginal) { leaveTimestampEditor(); return }
        MaterialAlertDialogBuilder(this).setTitle("Discard unsaved edits?")
            .setNegativeButton("Keep editing", null)
            .setPositiveButton("Discard") { _, _ -> leaveTimestampEditor() }.show()
    }

    private fun buildTimestampPage() {
        val store = LyricsStore
        val file = EditText(this).apply {
            gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            textSize = 14f
            minLines = 8
            maxLines = 13
            typeface = Typeface.MONOSPACE
            hint = "[00:12.500] First line"
            setText(editDraft)
            setSelection(editCursor.coerceIn(0, text.length))
            doAfterTextChanged { editDraft = it?.toString().orEmpty() }
            setOnTouchListener { v, event ->
                if (v.canScrollVertically(1) || v.canScrollVertically(-1)) {
                    v.parent.requestDisallowInterceptTouchEvent(event.actionMasked != MotionEvent.ACTION_UP &&
                        event.actionMasked != MotionEvent.ACTION_CANCEL)
                }
                false
            }
        }
        editor = file
        fun change(stamp: String? = null, by: Int = 0) {
            val edit = timestampEdit(file.text.toString(), file.selectionStart, stamp, by)
            if (edit == null) toast("Select a timed line first.")
            else {
                file.text.replace(edit.start, edit.end, edit.replacement)
                file.setSelection(edit.start + edit.replacement.length)
            }
        }
        section(editTitle.ifBlank { "Current song" }) {
            timestampStatus = label("", 13f)
            addView(timestampStatus)
            gap(8)
            buttons("Stamp current time" to {
                val stamp = if (sameEditTrack()) store.editorStamp(file.text.toString()) else null
                if (stamp == null) toast("Current song position is unavailable.") else change(stamp)
            })
            buttons("−0.10 s" to { change(by = -100) }, "+0.10 s" to { change(by = 100) },
                "New line" to {
                    val at = file.selectionEnd.coerceIn(0, file.length())
                    val end = file.text.indexOf('\n', at).let { if (it < 0) file.length() else it }
                    file.text.insert(end, "\n")
                    file.setSelection(end + 1)
                })
        }
        section("Lyrics & timestamps") {
            addView(file, LinearLayout.LayoutParams(-1, -2))
            action("Save lyrics") {
                if (editSaving) return@action
                if (!sameEditTrack()) toast("Switch back to this song before saving.")
                else {
                    val text = file.text.toString()
                    if (text.toByteArray(Charsets.UTF_8).size > PortableBackup.MAX_LRC ||
                        Lrc.parse(text).first.none { it.text.isNotBlank() }) {
                        file.error = "Add a timed lyric line. Maximum file size: 512 KB."
                    } else {
                        editSaving = true
                        store.saveEditor(text) { ok ->
                            editSaving = false
                            if (!isFinishing && !isDestroyed) {
                                if (ok) { leaveTimestampEditor(); toast("Lyrics saved for this song.") }
                                else toast("Couldn’t save lyrics.")
                            }
                        }
                    }
                }
            }
        }
        section("Draft") {
            action("Reset edits") {
                MaterialAlertDialogBuilder(this@MainActivity).setTitle("Reset this draft?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Reset") { _, _ -> file.setText(editOriginal) }.show()
            }
        }
    }

    private fun iconButton(icon: Int, title: String, action: (View) -> Unit) =
        AppCompatImageButton(this).apply {
            setImageResource(icon)
            val inset = dp(11)
            setPadding(inset, inset, inset, inset)
            imageTintList = ColorStateList.valueOf(cOnSurface)
            background = RippleDrawable(ColorStateList.valueOf(cOnSurface.withAlpha(0.20f)),
                null, GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) })
            contentDescription = title
            TooltipCompat.setTooltipText(this, title)
            setOnClickListener(action)
        }

    private fun buildToolbar(): LinearLayout {
        topTitle = label("Songs", 24f, 1f, true).apply {
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        timestampBackButton = iconButton(R.drawable.ui_back, "Back to lyrics") { closeTimestampEditor() }
        searchButton = iconButton(R.drawable.ui_search, "Search songs") { toggleSearch(!searchOpen) }
        songActions = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(searchButton, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(iconButton(R.drawable.ui_view, "Song view", ::showViewMenu), LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(iconButton(R.drawable.ui_more, "Song options", ::showSongMenu), LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(8), dp(4))
            minimumHeight = dp(60)
            addView(timestampBackButton, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(topTitle, LinearLayout.LayoutParams(0, -2, 1f))
            addView(songActions, LinearLayout.LayoutParams(-2, -2))
        }
    }

    private fun buildSearchBox(): FrameLayout {
        searchInput = EditText(this).apply {
            hint = "Search songs"
            setHintTextColor(cOnSurface.withAlpha(0.70f))
            setTextColor(cOnSurface)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setText(songQuery)
            contentDescription = "Search by title, artist, or album"
            doAfterTextChanged {
                songQuery = it?.toString().orEmpty()
                swipeIndex = 0
                swipeOrder = emptyList()
                renderSongs(force = true)
                scroll.scrollTo(0, 0)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) false
                else {
                    getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
                    true
                }
            }
        }
        return FrameLayout(this).apply {
            background = panelBackground(24, cCard)
            addView(searchInput, FrameLayout.LayoutParams(-1, dp(48)))
        }
    }

    private fun updateSearchChrome() {
        val songs = currentPage == 0 && !editingTimestamps
        val shown = songs && searchOpen
        songActions.visibility = if (songs) View.VISIBLE else View.GONE
        searchBox.visibility = if (shown) View.VISIBLE else View.GONE
        searchBack.isEnabled = shown || editingTimestamps
        val description = if (shown) "Close search" else "Search songs"
        searchButton.setImageResource(if (shown) R.drawable.ui_close else R.drawable.ui_search)
        searchButton.contentDescription = description
        TooltipCompat.setTooltipText(searchButton, description)
    }

    private fun toggleSearch(open: Boolean) {
        searchOpen = open
        updateSearchChrome()
        val keyboard = getSystemService(InputMethodManager::class.java)
        if (open) {
            searchInput.requestFocus()
            searchInput.post { if (searchOpen && currentPage == 0) keyboard?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT) }
        } else {
            keyboard?.hideSoftInputFromWindow(searchInput.windowToken, 0)
            searchInput.setText("")
            searchInput.clearFocus()
        }
    }

    private fun showViewMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            listOf("List", "Grid", "Swipe").forEachIndexed { index, label ->
                menu.add(1, index + 1, index, label)
            }
            menu.setGroupCheckable(1, true, true)
            menu.getItem(Prefs.historyView.coerceIn(0, 2)).isChecked = true
            setOnMenuItemClickListener {
                Prefs.historyView = it.itemId - 1
                swipeIndex = 0
                swipeOrder = emptyList()
                renderSongs(force = true)
                scroll.scrollTo(0, 0)
                true
            }
            show()
        }
    }

    private fun showSongMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Preferred player")
            menu.add(0, 2, 1, if (Prefs.saveHistory) "Pause history" else "Resume history")
            menu.add(0, 3, 2, "Clear history").isEnabled = SongHistory.songs.isNotEmpty()
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> {
                        val keys = listOf("original", "spotify", "youtube", "ymusic")
                        val names = arrayOf("Original player", "Spotify", "YouTube Music", "YMusic")
                        MaterialAlertDialogBuilder(this@MainActivity).setTitle("Preferred player")
                            .setSingleChoiceItems(names, keys.indexOf(Prefs.preferredPlayer).coerceAtLeast(0)) { dialog, which ->
                                Prefs.preferredPlayer = keys[which]
                                dialog.dismiss()
                            }.setNegativeButton("Cancel", null).show()
                        true
                    }
                    2 -> {
                        Prefs.saveHistory = !Prefs.saveHistory
                        SongHistory.endTrack()
                        toast(if (Prefs.saveHistory) "History resumed" else "History paused")
                        true
                    }
                    3 -> {
                        MaterialAlertDialogBuilder(this@MainActivity).setTitle("Clear song history?")
                            .setMessage("Saved lyrics and settings are kept.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Clear") { _, _ -> SongHistory.clear() }.show()
                        true
                    }
                    else -> false
                }
            }
            show()
        }
    }

    private fun buildSongs() {
        val holder = FrameLayout(this)
        songShelf = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        emptySongs = label("No music played", 17f, 0.84f, true).apply { gravity = Gravity.CENTER }
        holder.addView(songShelf, FrameLayout.LayoutParams(-1, -2))
        holder.addView(emptySongs, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        content.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        lastSwipeMatches = emptyList()
        renderSongs()
    }

    private fun renderSongs(force: Boolean = false) {
        val shelf = songShelf ?: return
        val catalog = songCatalog(SongHistory.songs)
        songsById = catalog.associateBy { it.display.catalogId }
        val all = catalog.map { it.display }
        val found = searchSongs(all, songQuery)
        val matches = if (Prefs.historyView == 2) {
            val selected = swipeOrder.getOrNull(swipeIndex)
            val ordered = stableSwipeDeck(swipeOrder, found)
            swipeOrder = ordered.map { it.identity }
            swipeIndex = selected?.let { swipeOrder.indexOf(it) }?.takeIf { it >= 0 } ?: swipeIndex
            // Ignore updates that only change the most recent play time: keep the gesture/card intact.
            val visual = ordered.map { it.copy(playedAt = 0L) }
            if (!force && visual.isNotEmpty() && visual == lastSwipeMatches && shelf.childCount > 0) return
            lastSwipeMatches = visual
            ordered
        } else {
            lastSwipeMatches = emptyList()
            found
        }
        shelf.removeAllViews()
        emptySongs?.apply {
            text = if (all.isEmpty()) "No music played" else "No results"
            visibility = if (matches.isEmpty()) View.VISIBLE else View.GONE
        }
        shelf.visibility = if (matches.isEmpty()) View.GONE else View.VISIBLE
        if (matches.isEmpty()) return
        when (Prefs.historyView) {
            1 -> {
                val columns = if (resources.configuration.screenWidthDp >= 600) 3 else 2
                for (group in matches.chunked(columns)) {
                    val row = LinearLayout(this)
                    for (song in group) row.addView(songCard(song, 1),
                        LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
                    repeat(columns - group.size) { row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
                    shelf.addView(row, LinearLayout.LayoutParams(-1, -2))
                }
            }
            2 -> {
                swipeIndex = swipeIndex.coerceIn(0, matches.lastIndex)
                val song = matches[swipeIndex]
                val card = songCard(song, 2)
                val stack = FrameLayout(this).apply {
                    clipChildren = false
                    clipToPadding = false
                    setPadding(dp(4), dp(10), dp(4), dp(4))
                }
                stack.addView(card, FrameLayout.LayoutParams(-1, -2))
                var moving = false
                fun go(delta: Int) {
                    val next = (swipeIndex + delta).coerceIn(0, matches.lastIndex)
                    if (moving) return
                    if (next == swipeIndex) {
                        card.animate().translationX(0f).rotation(0f).setDuration(140).start()
                        return
                    }
                    moving = true
                    // Keep the selection if fresh player metadata redraws the deck during the animation.
                    swipeIndex = next
                    playSavedSong(matches[next], allowLaunch = false)
                    card.animate().translationX(-delta * stack.width * 0.62f).rotation(-delta * 7f)
                        .alpha(0f).setDuration(140).withEndAction {
                            if (card.isAttachedToWindow) renderSongs(force = true)
                        }.start()
                }
                val touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop
                var x = 0f
                var y = 0f
                var dragging = false
                card.setOnTouchListener { v, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            x = event.rawX; y = event.rawY; dragging = false
                            if (!moving) v.animate().cancel()
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val dx = event.rawX - x
                            val dy = event.rawY - y
                            if (!dragging && kotlin.math.abs(dx) > touchSlop &&
                                kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                                dragging = true
                                v.parent.requestDisallowInterceptTouchEvent(true)
                            }
                            if (dragging && !moving) {
                                v.translationX = dx * 0.67f
                                v.rotation = (dx / dp(42)).coerceIn(-8f, 8f)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            val dx = event.rawX - x
                            if (event.actionMasked == MotionEvent.ACTION_UP && !moving) {
                                if (dragging && kotlin.math.abs(dx) > dp(48)) go(if (dx < 0) 1 else -1)
                                else if (dragging) v.animate().translationX(0f).rotation(0f).setDuration(130).start()
                                else if (kotlin.math.abs(event.rawY - y) < touchSlop) v.performClick()
                            } else if (!moving) v.animate().translationX(0f).rotation(0f).setDuration(130).start()
                            v.parent.requestDisallowInterceptTouchEvent(false)
                            dragging = false
                            true
                        }
                        else -> true
                    }
                }
                shelf.addView(stack, LinearLayout.LayoutParams(-1, -2))
                shelf.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(iconButton(R.drawable.ui_previous, "Previous song") { go(-1) }.apply {
                        isEnabled = swipeIndex > 0
                        alpha = if (isEnabled) 1f else 0.35f
                    }, LinearLayout.LayoutParams(dp(48), dp(48)))
                    addView(label("${swipeIndex + 1} / ${matches.size}", 13f, 0.8f).apply {
                        gravity = Gravity.CENTER
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(iconButton(R.drawable.ui_next, "Next song") { go(1) }.apply {
                        isEnabled = swipeIndex < matches.lastIndex
                        alpha = if (isEnabled) 1f else 0.35f
                    }, LinearLayout.LayoutParams(dp(48), dp(48)))
                })
            }
            else -> for (song in matches) {
                shelf.addView(songCard(song, 0), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
            }
        }
    }

    private fun playSavedSong(song: PlayedSong, allowLaunch: Boolean) {
        val entry = songsById[song.catalogId] ?: SavedSong(song, listOf(song))
        SongPlayer.play(this, entry, allowLaunch)
    }

    private val coverCache = android.util.LruCache<String, Bitmap>(32)
    private val coverWorkers = java.util.concurrent.Executors.newFixedThreadPool(2)

    override fun onDestroy() {
        if (::wallpaper.isInitialized) wallpaper.detach()
        coverWorkers.shutdownNow()
        super.onDestroy()
    }

    private fun songCard(song: PlayedSong, mode: Int): LinearLayout {
        val horizontal = mode == 0
        val albumArt = ImageView(this).apply {
            setImageResource(R.drawable.ic_note)
            scaleType = if (mode == 2) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            contentDescription = null
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(cPrimary.withAlpha(0.24f)) }
            clipToOutline = true
        }
        fun cover(bitmap: Bitmap) {
            albumArt.setImageBitmap(bitmap)
            if (mode == 2) albumArt.background = GradientDrawable().apply {
                // The outline still rounds the artwork, but no broad coloured bars sit behind it.
                cornerRadius = dp(16).toFloat()
                setColor(Color.TRANSPARENT)
            }
        }
        if (song.cover.isNotEmpty()) {
            val cached = coverCache.get(song.cover)
            if (cached != null) cover(cached)
            else coverWorkers.execute {
                song.coverBitmap()?.let { bitmap ->
                    coverCache.put(song.cover, bitmap)
                    LibraryIo.main.post { if (!isDestroyed) cover(bitmap) }
                }
            }
        }
        return LinearLayout(this).apply {
            orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = if (horizontal) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
            setPadding(dp(9), dp(9), dp(9), dp(9))
            if (mode != 2) background = panelBackground(14, cCard, 0.44f)
            foreground = RippleDrawable(ColorStateList.valueOf(cOnSurface.withAlpha(0.12f)), null,
                GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Color.WHITE) })
            val size = dp(when (mode) {
                0 -> 54
                2 -> minOf(resources.configuration.screenWidthDp - 62,
                    (resources.configuration.screenHeightDp * 0.54f).toInt(), 440).coerceAtLeast(120)
                else -> 112
            })
            addView(albumArt, LinearLayout.LayoutParams(if (horizontal || mode == 2) size else -1, size))
            val words = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(if (horizontal || mode == 2) dp(10) else 0, if (mode == 2) dp(13) else if (horizontal) 0 else dp(6), 0, 0)
                addView(label(song.title, if (mode == 2) 18f else 14f, 1f, true).apply {
                    maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                })
                val subtitle = song.artist.ifBlank { song.album.ifBlank { "Unknown artist" } }
                addView(label(subtitle, 12f, 0.7f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            }
            addView(words, if (horizontal) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2))
            if (horizontal) addView(ImageView(context).apply {
                setImageResource(R.drawable.ui_play)
                imageTintList = ColorStateList.valueOf(cOnSurface.withAlpha(0.70f))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(20), dp(20)))
            contentDescription = "Play ${song.title}, ${song.artist}"
            isFocusable = true
            setOnClickListener { playSavedSong(song, allowLaunch = true) }
        }
    }
}
