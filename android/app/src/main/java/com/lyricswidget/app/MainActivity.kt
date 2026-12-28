package com.lyricswidget.app

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.widget.PopupWindow
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.TooltipCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.doOnLayout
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
    private lateinit var backdropRoot: LinearLayout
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
                if (!isFinishing && !isDestroyed && resolvedBackdrop == expectedMode) {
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
    private lateinit var nav: View
    private val ceramicTheme get() = appAppearance == LyraAppearance.CERAMIC
    private val themeLayout get() = appAppearance.layout()
    private val useRail get() = themeLayout.dock == ThemeDock.RAIL && resources.configuration.screenHeightDp >= 380
    private val destinationButtons = mutableListOf<View>()
    private lateinit var timestampBackButton: View
    private lateinit var editLyricsButton: View
    private lateinit var saveLyricsButton: MaterialButton
    private val editHistory = EditorHistory()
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
    private val resolvedBackdrop get() = BackdropMode.forAppearance(
        appAppearance.id,
        Prefs.appBackdrop.takeIf { Prefs.sp.contains("appBackdrop") },
        Prefs.appGlassBackdrop
    ).preference

    private fun saveBackdrop(mode: BackdropMode) {
        if (appAppearance == LyraAppearance.GLASS) Prefs.appGlassBackdrop = mode.preference
        else Prefs.appBackdrop = mode.preference
    }
    private val glass get() = resolvedBackdrop != "solid"
    // Keep an activity's widgets on the same palette until the replacement is ready.
    private lateinit var activeAccent: String
    private val gradientTheme get() = activeAccent == "gradient" && !ceramicTheme
    private var appearanceRefreshPending = false
    private var firstResume = true
    private var settingsPage: String? = null
    private var settingsHubScroll = 0
    private data class SettingsTile(val title: String, val icon: Int, val sections: Set<String>)
    private val settingsTiles = mapOf(
        1 to listOf(
            SettingsTile("Themes", R.drawable.ui_themes, setOf("Themes", "Phone wallpaper")),
            SettingsTile("Colors", R.drawable.ui_palette, setOf("Color palettes", "Appearance")),
            SettingsTile("Widget look", R.drawable.ui_widget, setOf("Widget", "Widget look")),
            SettingsTile("Card contents", R.drawable.ui_contents, setOf("Card contents")),
            SettingsTile("Position", R.drawable.ui_move, setOf("Position"))),
        2 to listOf(
            SettingsTile("Lyrics source", R.drawable.ui_search, setOf("Lyrics source")),
            SettingsTile("Timing", R.drawable.ui_clock, setOf("Timing")),
            SettingsTile("Edit & import", R.drawable.ui_edit, setOf("Edit & import"))),
        3 to listOf(
            SettingsTile("Setup", R.drawable.ui_setup, setOf("Setup")),
            SettingsTile("Display & lock screen", R.drawable.ui_display, setOf("Display", "Lock screen")),
            SettingsTile("Backup & restore", R.drawable.ui_archive, setOf("Backup & restore")),
            SettingsTile("Updates", R.drawable.ui_refresh, setOf("Updates")),
            SettingsTile("Privacy", R.drawable.ui_lock, setOf("Privacy")))
    )
    private var currentPage = 0
    private var songQuery = ""
    private var swipeIndex = 0
    private var songsById: Map<String, SavedSong> = emptyMap()
    private var swipeOrder: List<List<String>> = emptyList()
    private data class SongCardShape(val id: String, val title: String, val subtitle: String)
    private data class SongsLayout(
        val mode: Int, val columns: Int, val shown: List<SongCardShape>, val swipeId: String?,
        val emptyHistory: Boolean
    )
    private var lastSongsLayout: SongsLayout? = null
    private var lastPlayerArtwork: Map<String, String> = emptyMap()
    private val selectedSongs = linkedSetOf<String>()
    private var selectingSongs = false
    private var shownSongIds = emptySet<String>()
    private val songRows = mutableMapOf<String, Pair<View, Int>>()
    private val songArtworkRefresh = mutableMapOf<String, (PlayedSong) -> Unit>()
    private var selectionCount: TextView? = null
    private var selectionAll: com.google.android.material.checkbox.MaterialCheckBox? = null
    private var selectionDelete: View? = null
    private var songSelectionBar: LinearLayout? = null
    private var songShelf: LinearLayout? = null
    private var emptySongs: TextView? = null
    private var swipeTouch = false
    private val historyRedraw = Runnable { if (!swipeTouch && !selectingSongs) renderSongs() }
    private val historyListener: () -> Unit = {
        LibraryIo.main.removeCallbacks(historyRedraw)
        LibraryIo.main.postDelayed(historyRedraw, 150L)
    }
    private var pendingCover: SongCovers.Target? = null
    private var coverRequest = 0L
    private val coverPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = pendingCover
        pendingCover = null
        if (uri != null && target != null) {
            if (uri.scheme != "content" || !canApplyCustomCover(target)) {
                toast("That song is no longer available for this cover selection.")
            } else {
                val owner = java.lang.ref.WeakReference(this)
                val request = coverRequest
                SongCovers.loadCustomPreview(applicationContext, target, uri) { preview ->
                    val screen = owner.get()
                    if (screen == null || screen.isFinishing || screen.isDestroyed ||
                        screen.coverRequest != request || !screen.canApplyCustomCover(target)) {
                        preview?.recycle()
                    } else if (preview != null) {
                        screen.showCoverCrop(target, preview)
                    } else screen.toast("Couldn't open that image. Try a supported image under 12 MB.")
                }
            }
        }
    }

    private fun showCoverCrop(target: SongCovers.Target, preview: Bitmap) {
        val app = applicationContext
        val dialog = lyraDialog().setTitle("Crop cover")
        val screen = dialog.context
        val crop = CoverCropView(screen, preview, cOnSurface)
        val zoom = Slider(screen).apply {
            contentDescription = "Crop zoom"
            valueFrom = 1f
            valueTo = CoverCropGeometry.MAX_ZOOM
            value = 1f
            addOnChangeListener { _, amount, fromUser -> if (fromUser) crop.setZoom(amount) }
        }
        crop.onZoomChanged = { amount -> zoom.value = amount }
        val inset = dp(24)
        val previewHeight = dp((resources.configuration.screenHeightDp * 0.46f).toInt().coerceIn(132, 360))
        val box = LinearLayout(screen).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(inset, dp(6), inset, dp(8))
            addView(label("Drag to move. Pinch or use the slider to zoom.", 13f, 0.82f),
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            addView(crop, LinearLayout.LayoutParams(-1, previewHeight))
            addView(zoom, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        val body = ScrollView(screen).apply { addView(box, FrameLayout.LayoutParams(-1, -2)) }
        val owner = java.lang.ref.WeakReference(this)
        val editor = dialog.setView(body)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Reset", null)
            .setPositiveButton("Use crop") { _, _ ->
                if (!canApplyCustomCover(target)) {
                    toast("That song is no longer available for this cover selection.")
                    return@setPositiveButton
                }
                SongCovers.setCustomCrop(app, target, preview, crop.bounds()) { saved ->
                    owner.get()?.onCustomCoverChanged(target, saved, removing = false)
                }
            }.create()
        editor.show()
        editor.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener { crop.resetCrop() }
    }

    private fun canApplyCustomCover(target: SongCovers.Target): Boolean =
        SongCovers.stillValid(target) && songCatalog(SongHistory.songs).any { it.display.catalogId == target.songId }

    private fun onCustomCoverChanged(target: SongCovers.Target, success: Boolean, removing: Boolean) {
        if (isFinishing || isDestroyed || !canApplyCustomCover(target)) return
        if (success) {
            // Keep the scroll position, swipe deck and other cards intact.
            // An off-screen song will read its new artwork when rebound.
            refreshSongArtwork(target.songId)
            toast(if (removing) "Custom cover removed." else "Custom cover saved for this song.")
        } else toast(if (removing) "Could not remove the custom cover."
            else "Couldn't open that image. Try a supported image under 12 MB.")
    }

    private fun showCustomCover(song: PlayedSong) {
        val target = SongCovers.capture(song.catalogId)
        if (!canApplyCustomCover(target)) return
        val items = if (SongCovers.hasCustom(this, song.catalogId)) {
            arrayOf("Choose a different image", "Remove custom cover")
        } else arrayOf("Choose an image")
        val dialog = lyraDialog().setTitle("Custom cover")
        val adapter = object : android.widget.ArrayAdapter<String>(
            dialog.context, android.R.layout.select_dialog_item, android.R.id.text1, items
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = super.getView(position, null, parent)
                val iconRes = when (position) {
                    0 -> R.drawable.ui_add
                    1 -> R.drawable.ui_delete
                    else -> return row
                }
                val icon = themedIcon(context, iconRes)?.mutate() ?: return row
                val text = row.findViewById<TextView>(android.R.id.text1) ?: return row
                val start = text.paddingStart
                val end = text.paddingEnd
                val top = text.paddingTop
                val bottom = text.paddingBottom
                val height = maxOf(dp(48), text.minimumHeight)
                if (row !== text) (text.parent as? ViewGroup)?.removeView(text)
                text.setPaddingRelative(0, 0, 0, 0)
                text.minimumHeight = 0
                text.includeFontPadding = false
                text.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                text.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                return LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = height
                    setPaddingRelative(start, top, end, bottom)
                    contentDescription = text.text
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    addView(ImageView(context).apply {
                        setImageDrawable(icon)
                        imageTintList = ColorStateList.valueOf(cOnSurface)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) })
                    addView(text, LinearLayout.LayoutParams(0, -2, 1f))
                }
            }
        }
        dialog.setAdapter(adapter) { _, which ->
            if (!canApplyCustomCover(target)) return@setAdapter
            if (which == 0) {
                coverRequest++
                pendingCover = target
                runCatching { coverPicker.launch(arrayOf("image/*")) }.onFailure {
                    pendingCover = null
                    toast("Android's image picker could not open.")
                }
            } else {
                val owner = java.lang.ref.WeakReference(this)
                SongCovers.removeCustom(applicationContext, target) { removed ->
                    owner.get()?.onCustomCoverChanged(target, removed, removing = true)
                }
            }
        }.setNegativeButton("Cancel", null).show()
    }

    private var pendingAudioId: String? = null
    private val localLinks by lazy { getSharedPreferences("linked-audio", MODE_PRIVATE) }
    private val linkedAudio by lazy { LinkedAudio(this, ::updateLinkedAudio) }
    private var playbackBar: LinearLayout? = null
    private var playbackTitle: TextView? = null
    private var playbackToggle: AppCompatImageButton? = null
    private val audioPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = pendingAudioId
        pendingAudioId = null
        val song = songCatalog(SongHistory.songs).firstOrNull { it.display.catalogId == id }?.display
        if (song != null && uri?.scheme == "content") {
            val permission = Intent.FLAG_GRANT_READ_URI_PERMISSION
            val retained = runCatching { contentResolver.takePersistableUriPermission(uri, permission) }.isSuccess
            if (retained) {
                forgetLocalLinks(setOf(song.catalogId), keep = uri.toString())
                val liveIds = songCatalog(SongHistory.songs).mapTo(hashSetOf()) { it.display.catalogId }
                forgetLocalLinks(localLinks.all.keys - liveIds)
                localLinks.edit().putString(song.catalogId, uri.toString()).apply()
            } else toast("This file can play now, but Android won’t let Lyra keep the link.")
            val owner = java.lang.ref.WeakReference(this)
            SongCovers.useEmbedded(applicationContext, song, uri) {
                owner.get()?.takeIf { !it.isDestroyed && !it.isFinishing }?.let {
                    it.refreshSongArtwork(song.catalogId)
                }
            }
            playLinked(song, uri, explicit = true)
        }
    }

    private val exportBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) PortableBackup.export(this, uri) { result ->
            toast(result.fold({ "Backup saved: $it lyric files, settings, speeds and song history." },
                { "Backup failed: ${it.message ?: "storage error"}" }))
        }
    }
    private val importBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lyraDialog()
            .setTitle("Restore backup?")
            .setMessage("Restores saved settings and replaces lyric files and timing settings with matching names. Other saved lyrics stay on this device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Restore") { _, _ ->
                PortableBackup.restore(this, uri) { result ->
                    result.onSuccess {
                        toast("Restored $it lyric files. Android permissions must be granted separately.")
                        if (!isDestroyed && !isFinishing) {
                            LauncherIcon.apply(this)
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

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!appearanceRefreshPending && key != "appAccent" && key != "appAppearance" && key != "appBackdrop" &&
            key != "appGlassBackdrop")
            refreshPreview()
    }
    private val storeListener: () -> Unit = { updateNow() }
    private var pendingImportTarget: String? = null
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = pendingImportTarget
        pendingImportTarget = null
        if (uri != null) {
            if (target == null || target != LyricsStore.importTarget()) toast("Song changed. Choose the file again.")
            else importLrc(uri, target)
        }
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
        activeAccent = Prefs.appAccent
        val palette = lyraColor(activeAccent).style
        if (palette != 0) theme.applyStyle(palette, true)
        if (ceramicTheme) applyCeramicMaterial(this, defaultMint = activeAccent == "gradient")
        super.onCreate(savedInstanceState)
        LyricsStore.init(this)

        pendingAudioId = savedInstanceState?.getString("pendingAudioId")
        pendingCover = savedInstanceState?.let { state ->
            val id = state.getString("coverSongId") ?: return@let null
            val process = state.getString("coverProcessId") ?: return@let null
            SongCovers.Target(id, state.getLong("coverGeneration", -1), process).takeIf(SongCovers::stillValid)
        }
        pendingImportTarget = savedInstanceState?.getString("pendingImportTarget")
        currentPage = savedInstanceState?.getInt("page", 0)?.coerceIn(0, 3) ?: 0
        settingsPage = savedInstanceState?.getString("settingsPage")
            ?.takeIf { id -> settingsTiles[currentPage]?.any { it.title == id } == true }
        settingsHubScroll = savedInstanceState?.getInt("settingsHubScroll") ?: 0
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

        val backdropMode = BackdropMode.fromPreference(resolvedBackdrop)
        val frostFallback = appAppearance == LyraAppearance.GLASS && backdropMode == BackdropMode.BLURRED
        wallpaper = WallpaperBackdrop(this, cSurface, backdropMode, frostFallback) { shown ->
            if (::wallpaperLayer.isInitialized) wallpaperLayer.visibility = if (shown) View.VISIBLE else View.GONE
        }
        val photoLayer = backdropMode.needsPhotoLayer
        if (!photoLayer) wallpaper.attach()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            background = backdropContentBackground()
        }
        backdropRoot = root
        root.addView(buildToolbar(), LinearLayout.LayoutParams(-1, -2))
        root.addView(View(this).apply {
            background = if (ceramicTheme) GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor(cPrimary.withAlpha(0.45f))
            } else lyraAccentRule(this@MainActivity, activeAccent, dp(2).toFloat())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, dp(2)).apply { setMargins(dp(16), 0, dp(16), dp(7)) })
        searchBox = buildSearchBox()
        root.addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(16), dp(2), dp(16), dp(8))
        })
        searchBack = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                when {
                    editingTimestamps -> closeTimestampEditor()
                    selectingSongs -> finishSongSelection()
                    searchOpen -> toggleSearch(false)
                    else -> closeSettingsPage()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, searchBack)
        previewHost = WidgetPreviewFrame(this).apply {
            setPadding(dp(8), dp(16), dp(8), dp(16))
            background = if (ceramicTheme) ceramicPanel(20, cSurface, recessed = true)
            else GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                if (gradientTheme) intArrayOf(0xFF19575B.toInt(), 0xFF2C285C.toInt(), 0xFF263791.toInt())
                else intArrayOf(0xFF2A3350.toInt(), 0xFF8C8196.toInt(), 0xFFC9B79C.toInt())
            ).apply { cornerRadius = dp(appAppearance.radius(18)).toFloat() }
        }
        preview = LyricsCard(this)
        previewHost.addView(preview, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL))

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(themeLayout.side), dp(4), dp(themeLayout.side), dp(18))
        }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content, FrameLayout.LayoutParams(-1, -2))
        }
        songSelectionBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(8), 0)
            visibility = View.GONE
        }
        songSelectionBar?.let { buildSongSelectionBar(it); root.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        if (useRail) {
            val middle = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            nav = buildThemeDock()
            middle.addView(nav, LinearLayout.LayoutParams(dp(65), -2).apply {
                topMargin = dp(9)
                marginStart = dp(6)
            })
            middle.addView(scroll, LinearLayout.LayoutParams(0, -1, 1f))
            root.addView(middle, LinearLayout.LayoutParams(-1, 0, 1f))
        } else {
            root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        root.addView(buildLinkedPlaybackBar(), LinearLayout.LayoutParams(-1, -2))
        if (!useRail) {
            if (themeLayout.dock == ThemeDock.STOCK) root.addView(View(this).apply {
                setBackgroundColor(cOnSurface.withAlpha(0.14f))
            }, LinearLayout.LayoutParams(-1, dp(1)))
            nav = if (themeLayout.dock == ThemeDock.STOCK) buildStockDock() else buildThemeDock()
            root.addView(nav, LinearLayout.LayoutParams(-1, -2).apply {
                if (ceramicTheme) {
                    marginStart = dp(16); marginEnd = dp(16); topMargin = dp(6); bottomMargin = dp(10)
                } else if (themeLayout.dock in setOf(ThemeDock.CAPSULE, ThemeDock.GARDEN, ThemeDock.BEVEL)) {
                    marginStart = dp(12); marginEnd = dp(12); topMargin = dp(4); bottomMargin = dp(8)
                } else if (themeLayout.dock != ThemeDock.STOCK) {
                    marginStart = dp(6); marginEnd = dp(6); bottomMargin = dp(4)
                }
            })
        }
        if (photoLayer) {
            val blur = backdropMode == BackdropMode.BLURRED
            wallpaperImage = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                if (frostFallback) background = FrostedGlassBackdrop(cSurface, cPrimary)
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
                    LibraryIo.main.post {
                        if (!isFinishing && !isDestroyed && resolvedBackdrop == backdropMode.preference)
                            applyWallpaperPhoto(photo)
                    }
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
        outState.putString("settingsPage", settingsPage)
        outState.putInt("settingsHubScroll", settingsHubScroll)
        outState.putString("pendingAudioId", pendingAudioId)
        pendingCover?.let { target ->
            outState.putString("coverSongId", target.songId)
            outState.putLong("coverGeneration", target.generation)
            outState.putString("coverProcessId", target.processId)
        }
        outState.putString("pendingImportTarget", pendingImportTarget)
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
        if (firstResume) {
            firstResume = false
            updateNow()
        } else {
            buildContent()
            refreshPreview()
        }
        // Restore the same position after measurement, before the replacement can flash at the top.
        scroll.doOnLayout { it.scrollTo(0, y) }
    }

    /** Commit the newest tap immediately, then rebuild once, after the input callback returns. */
    private fun requestAppearanceRefresh(update: () -> Unit) {
        if (isFinishing || isDestroyed) return
        val alreadyPending = appearanceRefreshPending
        appearanceRefreshPending = true
        update()
        if (!alreadyPending) LibraryIo.main.post {
            if (!isFinishing && !isDestroyed) recreate()
        }
    }

    override fun onPause() {
        speedDialog?.dismiss()
        SongPlayer.cancelPending(keepWarmup = true)
        LibraryIo.main.removeCallbacks(historyRedraw)
        swipeTouch = false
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

    private fun ceramicPanel(rounding: Int, color: Int, recessed: Boolean = false, opacity: Float = 1f) =
        CeramicPanel(color, dp(rounding).toFloat(), resources.displayMetrics.density, recessed, opacity)

    private fun ceramicMarkBackground(): Int = if (activeAccent == "gradient")
        themeColor(com.google.android.material.R.attr.colorPrimaryContainer)
    else ColorUtils.blendARGB(cCard, cPrimary, 0.20f)

    private fun panelBackground(rounding: Int, color: Int, alpha: Float = 0.55f): android.graphics.drawable.Drawable {
        val opacity = if (glass) alpha else 1f
        if (ceramicTheme && rounding > 0) return ceramicPanel(appAppearance.radius(rounding), color,
            opacity = if (glass) opacity.coerceAtLeast(0.8f) else opacity)
        if (appAppearance == LyraAppearance.FUTURE && rounding > 0)
            return ConsolePanel(color.withAlpha(opacity), cPrimary.withAlpha(0.67f), dp(12).toFloat())
        if (appAppearance != LyraAppearance.CLASSIC)
            return appAppearance.surface(this, color, if (appAppearance == LyraAppearance.INK) cOnSurface else cPrimary,
                rounding, opacity)
        return GradientDrawable().apply {
            cornerRadius = dp(rounding).toFloat()
            setColor(color.withAlpha(opacity))
            setStroke(dp(1), (if (gradientTheme) cPrimary else cOnSurface).withAlpha(if (glass) 0.28f else 0.14f))
        }
    }

    private fun lyraDialog() = MaterialAlertDialogBuilder(this)
        .setBackground(panelBackground(24, cCard, 0.94f))

    private fun section(title: String, build: LinearLayout.() -> Unit) {
        val active = settingsTiles[currentPage]?.firstOrNull { it.title == settingsPage }
        if (!editingTimestamps) {
            if (active == null && !(currentPage == 2 && title == "Now playing")) return
            if (active != null && title !in active.sections) return
        }
        content.addView(label(title, 14f, 0.88f, true).apply {
            if (themeLayout.dock != ThemeDock.STOCK) typeface = appAppearance.heading()
            if (themeLayout.dock == ThemeDock.CONSOLE || themeLayout.dock == ThemeDock.LEDGER) letterSpacing = 0.10f
            setPadding(dp(3), dp(15), 0, dp(7))
        })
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
        addView(GradientStyleSlider(context, activeAccent).apply {
            contentDescription = title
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
        val group = MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
            if (ceramicTheme) {
                background = ceramicPanel(28, cSurface, recessed = true)
                setPadding(dp(5), dp(3), dp(5), dp(3))
            }
        }
        val ids = ArrayList<Int>()
        for (o in options) {
            val b = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = o
                if (appAppearance != LyraAppearance.CLASSIC) {
                    cornerRadius = dp(if (ceramicTheme) 24 else appAppearance.radius(14))
                    if (ceramicTheme) {
                        strokeWidth = 0
                        backgroundTintList = ColorStateList(
                            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                            intArrayOf(ceramicMarkBackground(), Color.TRANSPARENT))
                        setTextColor(cOnSurface)
                    }
                    if (themeLayout.dock == ThemeDock.CONSOLE || themeLayout.dock == ThemeDock.LEDGER)
                        typeface = Typeface.MONOSPACE
                }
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
        lyraDialog()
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
            if (appAppearance != LyraAppearance.CLASSIC) {
                cornerRadius = dp(appAppearance.radius(18))
                if (ceramicTheme) {
                    backgroundTintList = null
                    background = RippleDrawable(ColorStateList.valueOf(cPrimary.withAlpha(0.16f)),
                        ceramicPanel(27, ceramicMarkBackground()), ceramicPanel(27, Color.WHITE))
                    setTextColor(cOnSurface)
                }
                val edge = if (themeLayout.dock == ThemeDock.LEDGER) cOnSurface else cPrimary
                strokeColor = ColorStateList.valueOf(edge.withAlpha(if (themeLayout.dock == ThemeDock.CONSOLE) 0.75f else 0.47f))
                if (themeLayout.dock == ThemeDock.CONSOLE || themeLayout.dock == ThemeDock.LEDGER) {
                    typeface = Typeface.MONOSPACE
                    letterSpacing = 0.045f
                }
                if (themeLayout.dock in setOf(ThemeDock.BEVEL, ThemeDock.CAPSULE)) {
                    backgroundTintList = ColorStateList.valueOf(cPrimary.withAlpha(0.14f))
                    elevation = dp(2).toFloat()
                }
            }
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
        nowText?.let { field ->
            val status = if (s.hasPlayer) "${s.title}${if (s.artist.isNotEmpty()) " - " + s.artist else ""}\n" +
                (if (s.lines.isNotEmpty()) "Lyrics: ${s.srcLabel}" else s.status.ifEmpty { "No lyrics yet" })
            else "No music playing"
            if (field.text.toString() != status) field.text = status
        }
        offsetText?.let { field ->
            val status = "Timing: ${if (s.offset > 0) "+" else ""}${"%.1f".format(s.offset)}s"
            if (field.text.toString() != status) field.text = status
        }
        speedButton?.let {
            val title = "Lyric speed: ${s.lyricSpeed}%"
            if (it.text.toString() != title) it.text = title
            it.isEnabled = s.hasPlayer
        }
        if (editingTimestamps) saveLyricsButton.isEnabled = !editSaving && sameEditTrack()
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
        val dialog = lyraDialog()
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

    private fun chooseLyricsFile() {
        pendingImportTarget = LyricsStore.importTarget()
        if (pendingImportTarget == null) { toast("Play a song before importing lyrics."); return }
        importLauncher.launch(arrayOf("*/*"))
    }

    private fun importLrc(uri: Uri, target: String) {
        val song = listOf(LyricsStore.artist, LyricsStore.title).filter { it.isNotBlank() }.joinToString(" • ")
        LibraryIo.worker.execute {
            val text = try {
                contentResolver.openInputStream(uri)?.use { readBounded(it, PortableBackup.MAX_LRC) }
                    ?.removePrefix("\uFEFF")
            } catch (e: Exception) { null }
            val timed = Lrc.synced(text)
            LibraryIo.main.post {
                if (isFinishing || isDestroyed) return@post
                when {
                    target != LyricsStore.importTarget() -> toast("Song changed. Choose the file again.")
                    text == null -> toast("Couldn’t read the file. Choose an .lrc file up to 512 KB.")
                    !timed -> toast("Choose an .lrc file with at least three timed lines.")
                    else -> lyraDialog().setTitle("Import lyrics?")
                        .setMessage("Import for $song? This replaces any saved lyrics and timing edits for this song.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Import") { _, _ ->
                            if (target != LyricsStore.importTarget()) toast("Song changed. Choose the file again.")
                            else LyricsStore.importLrc(text, target) { ok ->
                                if (!isFinishing && !isDestroyed)
                                    toast(if (ok) "Lyrics imported for $song." else "Couldn’t save the lyrics for $song.")
                            }
                        }.show()
                }
            }
        }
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
        swipeTouch = false
        songSelectionBar?.visibility = View.GONE
        songShelf = null
        songRows.clear()
        songArtworkRefresh.clear()
        emptySongs = null
        topTitle.text = if (editingTimestamps) "Edit lyrics" else settingsPage ?: pages[currentPage]
        editLyricsButton.visibility = if (!editingTimestamps && currentPage == 2) View.VISIBLE else View.GONE
        saveLyricsButton.visibility = if (editingTimestamps) View.VISIBLE else View.GONE
        nav.visibility = if (editingTimestamps) View.GONE else View.VISIBLE
        timestampBackButton.visibility = if (editingTimestamps || settingsPage != null) View.VISIBLE else View.GONE
        timestampBackButton.contentDescription = if (editingTimestamps) "Back to Lyrics" else "Back to ${pages[currentPage]}"
        TooltipCompat.setTooltipText(timestampBackButton, timestampBackButton.contentDescription)
        updateSearchChrome()
        if (editingTimestamps) buildTimestampPage()
        else when (currentPage) {
            0 -> buildSongs()
            1 -> buildStyle()
            2 -> buildLyricPage()
            3 -> buildSystem()
        }
        if (!editingTimestamps && settingsPage == null && currentPage != 0) buildSettingsHub()
        updateNow()
    }

    private fun openDestination(index: Int) {
        if (currentPage == 0 && index != 0) {
            finishSongSelection()
            if (searchOpen) toggleSearch(false)
        }
        settingsPage = null
        settingsHubScroll = 0
        currentPage = index
        updateDockSelection()
        buildContent()
        scroll.scrollTo(0, 0)
    }

    private fun buildStockDock() = BottomNavigationView(this).apply {
        labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
        setItemHorizontalTranslationEnabled(false)
        background = backdropDockBackground()
        val colors = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(if (gradientTheme) cPrimary else cOnSurface, cOnSurface.withAlpha(0.78f)))
        itemIconTintList = colors
        itemTextColor = colors
        itemActiveIndicatorColor = ColorStateList.valueOf(cPrimary.withAlpha(if (gradientTheme) 0.19f else 0.23f))
        itemIconSize = dp(20)
        pages.forEachIndexed { index, title ->
            menu.add(0, 100 + index, index, title).icon = themedIcon(this@MainActivity, pageIcons[index])
        }
        selectedItemId = currentPage + 100
        setOnItemSelectedListener { openDestination(it.itemId - 100); true }
    }

    private fun buildThemeDock() = LinearLayout(this).apply {
        val dock = themeLayout.dock
        orientation = if (useRail) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        if (dock == ThemeDock.FLOAT) {
            setPadding(dp(7), dp(6), dp(7), dp(7))
            elevation = dp(6).toFloat()
        } else setPadding(dp(3), dp(4), dp(3), dp(4))
        background = backdropDockBackground()
        destinationButtons.clear()
        pages.forEachIndexed { index, title ->
            val button = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = dp(when { useRail -> 57; dock == ThemeDock.FLOAT -> 52; else -> 50 })
                setPadding(dp(1), dp(4), dp(1), dp(4))
                isFocusable = true
                contentDescription = title
                setOnClickListener { openDestination(index) }
                addView(ImageView(context).apply {
                    setImageDrawable(themedIcon(context, pageIcons[index]))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    imageTintList = ColorStateList.valueOf(cOnSurface)
                }, LinearLayout.LayoutParams(dp(if (dock == ThemeDock.BEVEL) 27 else 22),
                    dp(if (dock == ThemeDock.BEVEL) 27 else 22)).apply {
                    if (dock == ThemeDock.FLOAT) bottomMargin = dp(3)
                })
                addView(label(title, 11f, 0.93f, true).apply {
                    typeface = if (dock == ThemeDock.LEDGER || dock == ThemeDock.CONSOLE)
                        appAppearance.heading() else typeface
                    gravity = Gravity.CENTER
                    maxLines = 1
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(-1, -2))
            }
            destinationButtons.add(button)
            addView(button, if (useRail) LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(3) }
                else LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(1); marginEnd = dp(1) })
        }
        updateDockSelection()
    }

    private fun updateDockSelection() {
        destinationButtons.forEachIndexed { index, button ->
            button.isSelected = currentPage == index
            ((button as LinearLayout).getChildAt(0) as ImageView).imageTintList =
                ColorStateList.valueOf(if (button.isSelected) cPrimary else cOnSurface.withAlpha(0.84f))
            button.background = when {
                button.isSelected && ceramicTheme -> ceramicPanel(27, ceramicMarkBackground(), recessed = true)
                button.isSelected -> panelBackground(if (themeLayout.dock == ThemeDock.CAPSULE) 28 else 11,
                    ColorUtils.blendARGB(cCard, cPrimary, 0.23f), 0.95f)
                themeLayout.dock == ThemeDock.BEVEL -> panelBackground(10, cCard, 0.82f)
                else -> null
            }
        }
    }

    private fun closeSettingsPage() {
        if (settingsPage == null) return
        val y = settingsHubScroll
        settingsPage = null
        buildContent()
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun buildSettingsHub() {
        val tiles = settingsTiles[currentPage].orEmpty()
        val style = themeLayout
        style.rows(tiles.size).forEach { range ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            range.forEach { index ->
                val tile = tiles[index]
                val shape = style.tile(range.count())
                val stacked = shape == ThemeTile.VERTICAL
                val feature = shape == ThemeTile.FEATURE
                val height = when {
                    feature && style.dock == ThemeDock.GARDEN -> 128
                    feature -> style.tileHeight + 4
                    else -> style.tileHeight
                }
                val card = LinearLayout(this).apply {
                    orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(height)
                    setPadding(dp(if (stacked) 13 else 12), dp(9), dp(12), dp(9))
                    background = panelBackground(if (feature) 25 else 18, cCard, if (feature) 0.78f else 0.84f)
                    if (style.dock in setOf(ThemeDock.BEVEL, ThemeDock.CAPSULE, ThemeDock.FLOAT))
                        elevation = dp(if (style.dock == ThemeDock.BEVEL) 4 else 2).toFloat()
                    isFocusable = true
                    contentDescription = tile.title
                    foreground = RippleDrawable(ColorStateList.valueOf(cPrimary.withAlpha(0.18f)),
                        null, panelBackground(18, Color.WHITE, 1f))
                    setOnClickListener {
                        settingsHubScroll = scroll.scrollY
                        settingsPage = tile.title
                        buildContent()
                        scroll.scrollTo(0, 0)
                    }
                }
                if (style.dock == ThemeDock.LEDGER || style.dock == ThemeDock.CONSOLE) {
                    card.addView(label((index + 1).toString().padStart(2, '0'), 11f, 0.78f, true).apply {
                        typeface = Typeface.MONOSPACE
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(-2, -2).apply {
                        if (stacked) bottomMargin = dp(4) else marginEnd = dp(7)
                    })
                }
                val iconSize = if (feature) 41 else if (stacked) 29 else 23
                val emblem = ImageView(this).apply {
                    setImageDrawable(themedIcon(context, tile.icon))
                    if (style.dock == ThemeDock.FLOAT) {
                        background = ceramicPanel(iconSize, cSurface, recessed = true)
                        val pad = dp(4)
                        setPadding(pad, pad, pad, pad)
                    } else if (style.dock in setOf(ThemeDock.GARDEN, ThemeDock.BEVEL, ThemeDock.CAPSULE)) {
                        background = panelBackground(iconSize, cSurface, 0.76f)
                        val pad = dp(if (feature) 7 else 3)
                        setPadding(pad, pad, pad, pad)
                    }
                    imageTintList = ColorStateList.valueOf(if (style.dock == ThemeDock.LEDGER) cOnSurface else cPrimary)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                card.addView(emblem, LinearLayout.LayoutParams(dp(iconSize), dp(iconSize)).apply {
                    if (stacked) bottomMargin = dp(8) else marginEnd = dp(12)
                })
                card.addView(label(tile.title, if (feature) 19f else 15f, 1f, true).apply {
                    if (style.dock != ThemeDock.STOCK) typeface = appAppearance.heading()
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, if (stacked) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -2, 1f))
                if (!stacked) card.addView(label("›", 24f, 0.66f).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(-2, -2))
                row.addView(card, LinearLayout.LayoutParams(0, -1, 1f).apply {
                    if (index != range.last) marginEnd = dp(style.space)
                })
            }
            if (range.count() == 1 && style.dock in setOf(ThemeDock.STOCK, ThemeDock.SHEET, ThemeDock.FLOAT))
                row.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
            content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(style.space) })
        }
    }

    private fun buildStyle() {
        if (settingsPage != null && settingsPage !in setOf("Themes", "Colors")) content.addView(previewHost, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(4) })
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

        section("Themes") {
            addView(label("Themes change the app’s shape, texture and icons. Your Colors choice stays the same.", 13f, 0.78f))
            gap()
            // Put Ceramic Mint first in its own measured, full-width row.
            // A weighted MATCH_PARENT child beside a zero-height spacer can
            // collapse when the parent itself has a wrap-content height.
            val themeRows = listOf(listOf(LyraAppearance.CERAMIC)) +
                LyraAppearance.entries.filterNot { it == LyraAppearance.CERAMIC }.chunked(2)
            themeRows.forEach { pair ->
                val choices = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                pair.forEachIndexed { index, look ->
                    val selected = appAppearance == look
                    val ceramicPreview = if (look == LyraAppearance.CERAMIC)
                        android.view.ContextThemeWrapper(context, R.style.Theme_Lyrics).apply {
                            applyCeramicMaterial(this, defaultMint = true)
                        } else null
                    val ceramicInk = ceramicPreview?.let {
                        MaterialColors.getColor(it, com.google.android.material.R.attr.colorOnSurface, cOnSurface)
                    }
                    val card = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(100)
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        background = if (ceramicPreview != null) ceramicPanel(24,
                            MaterialColors.getColor(ceramicPreview, if (selected)
                                com.google.android.material.R.attr.colorPrimaryContainer
                            else com.google.android.material.R.attr.colorSurfaceContainer, cCard))
                        else look.surface(context, cCard, cPrimary, 18).apply {
                            if (selected) setStroke(dp(2), cPrimary)
                        }
                        isFocusable = true
                        isSelected = selected
                        contentDescription = look.title + if (selected) ", selected" else ""
                        setOnClickListener {
                            if (Prefs.appAppearance != look.id) requestAppearanceRefresh { Prefs.appAppearance = look.id }
                        }
                        addView(ImageView(context).apply {
                            setImageDrawable(look.icon(context, R.drawable.ui_style))
                            if (ceramicInk != null) imageTintList = ColorStateList.valueOf(ceramicInk)
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        }, LinearLayout.LayoutParams(dp(32), dp(32)).apply { bottomMargin = dp(4) })
                        addView(label(look.title + if (selected) " ✓" else "", 14f, 1f, true).apply {
                            typeface = look.heading()
                            if (ceramicInk != null) setTextColor(ceramicInk)
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        })
                        addView(label(look.description, 11f, 0.75f).apply {
                            if (ceramicInk != null) setTextColor(ceramicInk.withAlpha(0.78f))
                        })
                    }
                    if (pair.size == 1) {
                        choices.addView(card, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ))
                    } else {
                        choices.addView(card, LinearLayout.LayoutParams(0, -1, 1f).apply {
                            if (index == 0) marginEnd = dp(7)
                        })
                    }
                }
                addView(choices, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
        }

        section("Color palettes") {
            // Previews must start from a clean theme rather than inherit the current
            // palette's overrides (including attributes not replaced by another preset).
            val previewBase = applicationContext.createConfigurationContext(resources.configuration)
            lyraColors.forEach { preset ->
                val previewContext = android.view.ContextThemeWrapper(previewBase, R.style.Theme_Lyrics).apply {
                    if (preset.style != 0) theme.applyStyle(preset.style, true)
                }
                val primary = com.google.android.material.color.MaterialColors.getColor(
                    previewContext, androidx.appcompat.R.attr.colorPrimary, cPrimary)
                val surface = com.google.android.material.color.MaterialColors.getColor(
                    previewContext, com.google.android.material.R.attr.colorSurface, cSurface)
                val ink = com.google.android.material.color.MaterialColors.getColor(
                    previewContext, com.google.android.material.R.attr.colorOnSurface, cOnSurface)
                val selected = preset.id == activeAccent
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    minimumHeight = dp(57)
                    setPadding(dp(12), dp(9), dp(12), dp(9))
                    background = GradientDrawable().apply {
                        setColor(surface)
                        cornerRadius = dp(appAppearance.radius(14)).toFloat()
                        setStroke(dp(if (selected) 2 else 1), primary.withAlpha(if (selected) 1f else 0.42f))
                    }
                    isFocusable = true
                    isSelected = selected
                    contentDescription = preset.label + if (selected) ", selected" else ""
                    setOnClickListener {
                        if (Prefs.appAccent != preset.id) requestAppearanceRefresh { Prefs.appAccent = preset.id }
                    }
                    addView(label(preset.label + if (selected) "  ✓" else "", 15f, 1f, true).apply {
                        setTextColor(ink)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                    addView(View(context).apply {
                        background = lyraAccentRule(previewContext, preset.id, dp(2).toFloat())
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(6) })
                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
            }
        }

        section("Appearance") {
            val modes = listOf("system", "light", "dark")
            segmented("Appearance", listOf("System", "White", "Dark"), modes.indexOf(Prefs.appMode)) { i ->
                if (Prefs.appMode != modes[i]) { Prefs.appMode = modes[i]; applyAppMode() }
            }
        }
        section("Phone wallpaper") {
            val types = listOf("solid", "transparent", "blur", "photo")
            val labels = arrayOf("Off", "Transparent", "Blurred", "Custom photo")
            action("Backdrop: ${labels[types.indexOf(resolvedBackdrop).coerceAtLeast(0)]}") {
                lyraDialog().setTitle("Backdrop")
                    .setSingleChoiceItems(labels, types.indexOf(resolvedBackdrop)) { dialog, i ->
                        dialog.dismiss()
                        selectBackdrop(BackdropMode.fromPreference(types[i]))
                    }.setNegativeButton("Cancel", null).show()
            }
            if (resolvedBackdrop == "blur" || resolvedBackdrop == "photo") {
                action(if (fallbackPhotoSaved) "Change wallpaper photo" else "Choose wallpaper photo") {
                    if (resolvedBackdrop == "blur") chooseBlurredWallpaper.launch(arrayOf("image/*"))
                    else chooseClearWallpaper.launch(arrayOf("image/*"))
                }
                if (fallbackPhotoSaved) action("Remove wallpaper photo", ::forgetWallpaperPhoto)
            }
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
            switchRow("Lyrics only", null, { Prefs.lyricsOnly }) { Prefs.lyricsOnly = it; buildContent() }
            if (Prefs.lyricsOnly) return@section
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
            action("Import .lrc", ::chooseLyricsFile)
        }
    }

    private fun rebuildAtSameScroll() {
        val y = scroll.scrollY
        buildContent()
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun backdropContentBackground(): android.graphics.drawable.Drawable? = when {
        glass -> null
        appAppearance == LyraAppearance.CLASSIC -> android.graphics.drawable.ColorDrawable(cSurface)
        else -> ThemeCanvas(appAppearance, cSurface, cCard, cPrimary, cOnSurface, resources.displayMetrics.density)
    }

    private fun backdropDockBackground(): android.graphics.drawable.Drawable {
        val dock = themeLayout.dock
        return if (dock == ThemeDock.FLOAT) ceramicPanel(30, cCard, opacity = if (glass) 0.92f else 1f)
            else if (dock == ThemeDock.STOCK) panelBackground(0, cCard, if (glass) 0.66f else 1f)
            else panelBackground(if (dock == ThemeDock.CAPSULE) 30 else 16, cCard, if (glass) 0.76f else 1f)
    }

    private fun selectBackdrop(mode: BackdropMode) {
        if (appearanceRefreshPending || mode.preference == resolvedBackdrop) return
        if (!mode.canApplyInPlace) {
            requestAppearanceRefresh { saveBackdrop(mode) }
            return
        }

        // Keep this Activity and its already alpha-capable window when the user selects
        // Transparent (or Off). Only photos need the alternate content tree.
        saveBackdrop(mode)
        fallbackPhotoSaved = false
        wallpaper.applyLiveMode(mode)
        if (::wallpaperImage.isInitialized) wallpaperImage.setImageDrawable(null)
        backdropRoot.background = backdropContentBackground()
        nav.background = backdropDockBackground()
        updateDockSelection()
        rebuildAtSameScroll()
    }

    private fun applyWallpaperPhoto(photo: Bitmap?) {
        wallpaperImage.setImageBitmap(photo)
        fallbackPhotoSaved = photo != null
        wallpaper.setPhotoAvailable(fallbackPhotoSaved)
    }

    private fun forgetWallpaperPhoto() {
        val app = applicationContext
        val blur = resolvedBackdrop == "blur"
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
        lyraDialog()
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
            contentDescription = "Lyra logo. Switch logo."
            isFocusable = true
            val gesture = android.view.GestureDetector(this@MainActivity,
                object : android.view.GestureDetector.SimpleOnGestureListener() {
                    override fun onDown(e: MotionEvent) = true
                    override fun onDoubleTap(e: MotionEvent): Boolean = performClick()
                })
            setOnTouchListener { _, event -> gesture.onTouchEvent(event) }
            setOnClickListener {
                val useWhite = !Prefs.whiteLogo
                Prefs.whiteLogo = useWhite
                if (!LauncherIcon.apply(this@MainActivity)) {
                    Prefs.whiteLogo = !useWhite
                    LauncherIcon.apply(this@MainActivity)
                    toast("Couldn’t update the launcher icon.")
                    return@setOnClickListener
                }
                setImageResource(if (useWhite) R.drawable.lyra_white else R.drawable.lyra_black)
                rebuildAtSameScroll()
            }
            androidx.appcompat.widget.TooltipCompat.setTooltipText(this, "Double-tap to switch the launcher logo")
        }
        if (settingsPage == null) content.addView(LinearLayout(this).apply {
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
                lyraDialog().setTitle("Lyric search & data")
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
                    lyraDialog().setTitle("Android ${available.first} is available")
                        .setMessage("Open the official GitHub release for its APK and installation instructions.")
                        .setNegativeButton("Later", null)
                        .setPositiveButton("Open release") { _, _ ->
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(available.second))) }
                                .onFailure { toast("No browser is available.") }
                        }.show()
                } else if (manual) toast("No newer Android release found.")
            }.onFailure {
                if (manual) lyraDialog().setTitle("Couldn’t check for updates")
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
        if (!store.hasPlayer) {
            lyraDialog().setTitle("No song selected")
                .setMessage("Start or resume a song in your music player, then tap Edit lyrics again. If Lyra can’t see the song, check Notification access in System → Setup.")
                .setPositiveButton("OK", null).show()
            return
        }
        editTrack = store.key()
        editPlayer = store.mediaController?.packageName
        editTitle = store.title
        editDraft = store.editorText()
        editOriginal = editDraft
        editHistory.clear()
        editCursor = firstEditableLyric(editDraft)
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
        lyraDialog().setTitle("Discard unsaved edits?")
            .setNegativeButton("Keep editing", null)
            .setPositiveButton("Discard") { _, _ -> leaveTimestampEditor() }.show()
    }

    private fun saveTimestampDraft() {
        val field = editor ?: return
        if (editSaving) return
        if (!sameEditTrack()) { toast("Switch back to this song before saving."); return }
        val text = field.text.toString()
        if (text.toByteArray(Charsets.UTF_8).size > PortableBackup.MAX_LRC) {
            field.error = "Maximum file size: 512 KB."
            field.requestFocus()
            return
        }
        if (Lrc.parse(text).first.none { it.text.isNotBlank() }) {
            field.error = "Add lyrics to at least one timed line."
            field.requestFocus()
            return
        }
        editSaving = true
        field.isEnabled = false
        updateNow()
        LyricsStore.saveEditor(text) { ok ->
            editSaving = false
            if (!isFinishing && !isDestroyed) {
                if (ok) { leaveTimestampEditor(); toast("Lyrics saved for this song.") }
                else {
                    editor?.isEnabled = true
                    updateNow()
                    toast("Couldn’t save lyrics. Your draft is still here.")
                }
            }
        }
    }

    private fun buildTimestampPage() {
        val store = LyricsStore
        val file = EditText(this).apply {
            gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            textSize = 14f
            minLines = 7
            maxLines = 12
            typeface = Typeface.MONOSPACE
            hint = "[00:12.500] First line"
            contentDescription = "Lyrics and timestamps"
            setTextColor(cOnSurface)
            setHintTextColor(cOnSurface.withAlpha(0.65f))
            if (ceramicTheme) {
                background = ceramicPanel(21, cSurface, recessed = true)
                setPadding(dp(13), dp(11), dp(13), dp(11))
            }
            setText(editDraft)
            setSelection(editCursor.coerceIn(0, text.length))
            isEnabled = !editSaving
            setOnTouchListener { v, event ->
                if (v.canScrollVertically(1) || v.canScrollVertically(-1)) {
                    v.parent.requestDisallowInterceptTouchEvent(event.actionMasked != MotionEvent.ACTION_UP &&
                        event.actionMasked != MotionEvent.ACTION_CANCEL)
                }
                false
            }
        }
        editor = file
        var toolsChanging = false
        var lastTypingAt = 0L
        var nextTypingAt = -1
        var undo: View? = null
        var redo: View? = null
        fun refreshHistory() {
            undo?.isEnabled = editHistory.canUndo
            redo?.isEnabled = editHistory.canRedo
        }
        fun snapshot() = EditorSnapshot(editDraft, file.selectionStart.coerceIn(0, file.length()))
        fun restore(value: EditorSnapshot) {
            toolsChanging = true
            file.setText(value.text)
            file.setSelection(value.cursor.coerceIn(0, file.length()))
            toolsChanging = false
            lastTypingAt = 0
            refreshHistory()
        }
        file.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (toolsChanging || editSaving) return
                val now = android.os.SystemClock.uptimeMillis()
                val adjacent = start == nextTypingAt || (after == 0 && start + count == nextTypingAt)
                if (lastTypingAt == 0L || now - lastTypingAt > 600 || !adjacent || count > 1 || after > 1)
                    editHistory.record(snapshot())
                nextTypingAt = start + after
                lastTypingAt = now
            }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                editDraft = s?.toString().orEmpty()
                refreshHistory()
            }
        })
        fun replace(start: Int, end: Int, value: String) {
            if (editSaving || file.text.substring(start, end) == value) return
            editHistory.record(snapshot())
            lastTypingAt = 0
            toolsChanging = true
            file.text.replace(start, end, value)
            file.setSelection(start + value.length)
            toolsChanging = false
            refreshHistory()
        }
        fun replaceWhole(value: String) {
            if (editSaving || value == editDraft) return
            val previous = snapshot()
            editHistory.record(previous)
            restore(EditorSnapshot(value, previous.cursor))
        }
        fun change(stamp: String? = null, by: Int = 0, cursor: Int = file.selectionStart) {
            val edit = timestampEdit(editDraft, cursor, stamp, by)
            if (edit == null) toast(if (stamp == null) "Select a timed lyric line first." else "Select a lyric line first.")
            else replace(edit.start, edit.end, edit.replacement)
        }
        fun exactTime() {
            val cursor = file.selectionStart.coerceAtLeast(0)
            val time = EditText(this).apply {
                hint = "mm:ss.SSS"
                contentDescription = "Exact time"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setSingleLine(true)
            }
            val inset = LinearLayout(this).apply {
                setPadding(dp(23), dp(6), dp(23), 0)
                addView(time, LinearLayout.LayoutParams(-1, -2))
            }
            val dialog = lyraDialog().setTitle("Set line time").setView(inset)
                .setNegativeButton("Cancel", null).setPositiveButton("Apply", null).show()
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val stamp = exactEditorStamp(time.text.toString())
                if (stamp == null) time.error = "Enter a time like 01:05.250."
                else { change(stamp, cursor = cursor); dialog.dismiss() }
            }
        }
        section(editTitle.ifBlank { "Current song" }) {
            timestampStatus = label("", 13f)
            addView(timestampStatus)
            gap(6)
            addView(label("Tap a line to edit its words or set its timestamp.", 13f, 0.82f))
            gap(6)
            val history = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            undo = actionButton("Undo") {
                if (!editSaving) editHistory.undo(snapshot())?.let(::restore)
            }.also { history.addView(it, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) }) }
            redo = actionButton("Redo") {
                if (!editSaving) editHistory.redo(snapshot())?.let(::restore)
            }.also { history.addView(it, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) }) }
            addView(history)
        }
        section("Lyrics & timestamps") {
            addView(file, LinearLayout.LayoutParams(-1, -2))
            gap(6)
            buttons("Stamp playback time" to {
                val stamp = if (sameEditTrack()) store.editorStamp(editDraft) else null
                if (stamp == null) toast("Current song position is unavailable.") else change(stamp)
            }, "Set exact time" to ::exactTime)
            buttons("−0.10 s" to { change(by = -100) }, "+0.10 s" to { change(by = 100) },
                "New line" to {
                    val at = file.selectionEnd.coerceIn(0, file.length())
                    val end = file.text.indexOf('\n', at).let { if (it < 0) file.length() else it }
                    replace(end, end, "\n")
                })
        }
        section("Shift every timestamp") {
            addView(label("Moves all timed lines together. Undo reverses it.", 13f, 0.82f))
            buttons("All −0.50 s" to { replaceWhole(shiftEditorStamps(editDraft, -500)) },
                "All +0.50 s" to { replaceWhole(shiftEditorStamps(editDraft, 500)) })
        }
        section("Draft") {
            action("Reset draft") {
                if (editSaving) return@action
                lyraDialog().setTitle("Reset this draft?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Reset") { _, _ -> replaceWhole(editOriginal) }.show()
            }
        }
        refreshHistory()
    }

    private fun iconButton(icon: Int, title: String, action: (View) -> Unit) =
        AppCompatImageButton(this).apply {
            setImageDrawable(themedIcon(context, icon))
            val inset = dp(11)
            setPadding(inset, inset, inset, inset)
            imageTintList = ColorStateList.valueOf(cOnSurface)
            background = RippleDrawable(ColorStateList.valueOf(cOnSurface.withAlpha(0.20f)),
                if (ceramicTheme) android.graphics.drawable.InsetDrawable(ceramicPanel(24, cCard), dp(3)) else null,
                GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) })
            if (ceramicTheme) setPadding(inset, inset, inset, inset)
            contentDescription = title
            TooltipCompat.setTooltipText(this, title)
            setOnClickListener(action)
        }

    private fun buildToolbar(): LinearLayout {
        topTitle = label("Songs", themeLayout.titleSp, 1f, true).apply {
            typeface = appAppearance.heading()
            if (themeLayout.dock == ThemeDock.CONSOLE || themeLayout.dock == ThemeDock.LEDGER) letterSpacing = 0.06f
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        timestampBackButton = iconButton(R.drawable.ui_back, "Back") {
            if (editingTimestamps) closeTimestampEditor() else closeSettingsPage()
        }
        editLyricsButton = iconButton(R.drawable.ui_edit, "Edit lyrics") { showTimestampEditor() }
        saveLyricsButton = actionButton("Save", ::saveTimestampDraft)
        searchButton = iconButton(R.drawable.ui_search, "Search songs") { toggleSearch(!searchOpen) }
        songActions = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(searchButton, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(iconButton(R.drawable.ui_view, "Song view", ::showViewMenu), LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(iconButton(R.drawable.ui_more, "Song options", ::showSongMenu), LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(themeLayout.side), dp(4), dp(6), dp(4))
            minimumHeight = dp(themeLayout.toolbar)
            addView(timestampBackButton, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(topTitle, LinearLayout.LayoutParams(0, -2, 1f))
            addView(editLyricsButton, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(saveLyricsButton, LinearLayout.LayoutParams(-2, -2))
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
            background = if (ceramicTheme) ceramicPanel(26, cSurface, recessed = true) else panelBackground(24, cCard)
            addView(searchInput, FrameLayout.LayoutParams(-1, dp(48)))
        }
    }

    private fun updateSearchChrome() {
        val songs = currentPage == 0 && !editingTimestamps
        val shown = songs && searchOpen
        songActions.visibility = if (songs) View.VISIBLE else View.GONE
        searchBox.visibility = if (shown) View.VISIBLE else View.GONE
        searchBack.isEnabled = shown || editingTimestamps || settingsPage != null || (songs && selectingSongs)
        val description = if (shown) "Close search" else "Search songs"
        searchButton.setImageDrawable(themedIcon(this, if (shown) R.drawable.ui_close else R.drawable.ui_search))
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

    private data class MenuChoice(val id: Int, val title: String, val enabled: Boolean = true, val checked: Boolean = false)

    private fun showLyraMenu(anchor: View, entries: List<MenuChoice>, action: (Int) -> Unit) {
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val width = dp((resources.configuration.screenWidthDp - 28).coerceIn(200, 280))
        val menu = PopupWindow(rows, width, -2, true).apply {
            setBackgroundDrawable(panelBackground(20, cCard, 0.90f))
            isOutsideTouchable = true
            elevation = dp(8).toFloat()
        }
        for (entry in entries) rows.addView(label(
            if (entry.checked) "✓  ${entry.title}" else entry.title, 15f, if (entry.enabled) 1f else 0.45f,
            entry.checked).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            isEnabled = entry.enabled
            isFocusable = entry.enabled
            if (entry.enabled) {
                foreground = RippleDrawable(ColorStateList.valueOf(cOnSurface.withAlpha(0.14f)), null,
                    GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.WHITE) })
                setOnClickListener { menu.dismiss(); action(entry.id) }
            }
        }, LinearLayout.LayoutParams(-1, -2))
        menu.showAsDropDown(anchor, -dp(6), dp(4), Gravity.END)
    }

    private fun showViewMenu(anchor: View) {
        val choices = listOf("List", "Grid", "Swipe").mapIndexed { index, label ->
            MenuChoice(index, label, checked = Prefs.historyView == index)
        }
        showLyraMenu(anchor, choices) {
            Prefs.historyView = it
            swipeIndex = 0
            swipeOrder = emptyList()
            renderSongs(force = true)
            scroll.scrollTo(0, 0)
        }
    }

    private fun showSongMenu(anchor: View) {
        showLyraMenu(anchor, listOf(
            MenuChoice(1, "Preferred player"),
            MenuChoice(2, if (Prefs.saveHistory) "Pause history" else "Resume history"),
            MenuChoice(3, "Clear history", SongHistory.songs.isNotEmpty())
        )) {
            when (it) {
                1 -> showPreferredPlayers()
                2 -> {
                    Prefs.saveHistory = !Prefs.saveHistory
                    SongHistory.endTrack()
                    toast(if (Prefs.saveHistory) "History resumed" else "History paused")
                }
                3 -> lyraDialog().setTitle("Clear song history?")
                    .setMessage("Custom covers for these songs are removed. Saved lyrics and settings are kept.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ ->
                        SongCovers.clear(this)
                        resolvedArtwork.evictAll()
                        forgetLocalLinks(localLinks.all.keys)
                        SongHistory.clear()
                    }.show()
            }
        }
    }

    private fun showPreferredPlayers() {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(6)) }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val list = ScrollView(this).apply { addView(rows) }
        body.addView(bar)
        val added = Prefs.addedPlayers.sortedBy { SongPlayer.playerLabel(this, it) }
        val builtins = listOf("original" to "Original player", "spotify" to "Spotify",
            "youtube" to "YouTube Music", "ymusic" to "YMusic")
        val keys = builtins + added.map { "custom:$it" to SongPlayer.playerLabel(this, it) }
        body.addView(list, LinearLayout.LayoutParams(-1,
            dp(minOf(keys.size * 48, (resources.configuration.screenHeightDp * 0.48f).toInt()))))
        val dialog = lyraDialog().setTitle("Preferred player").setView(body)
            .setNegativeButton("Close", null).create()
        val selected = linkedSetOf<String>()
        var selecting = false
        val count = label("", 14f, 1f, true)
        bar.addView(count, LinearLayout.LayoutParams(0, -2, 1f))
        val add = iconButton(R.drawable.ui_add, "Add player") { dialog.dismiss(); chooseAddedPlayer() }
        val check = selectAllBox()
        val close = iconButton(R.drawable.ui_close, "Cancel selection") { selecting = false; selected.clear() }
        val delete = iconButton(R.drawable.ui_delete, "Delete selected players") {
            if (selected.isNotEmpty()) {
                Prefs.addedPlayers = Prefs.addedPlayers - selected
                Prefs.preferredPlayers = Prefs.preferredPlayers.filterNot { SongPlayer.customPackage(it) in selected }
                dialog.dismiss()
                showPreferredPlayers()
            }
        }
        val playerRows = mutableMapOf<String, Pair<TextView, String>>()
        fun update() {
            count.text = if (selecting) "${selected.size} to delete" else "${Prefs.preferredPlayers.size} selected"
            add.visibility = if (selecting) View.GONE else View.VISIBLE
            for (v in listOf(check, delete, close)) v.visibility = if (selecting) View.VISIBLE else View.GONE
            updateSelectAll(check, added.toSet(), selected)
            delete.isEnabled = selected.isNotEmpty()
            delete.alpha = if (delete.isEnabled) 1f else 0.38f
            for ((key, entry) in playerRows) {
                val (row, name) = entry
                val pkg = SongPlayer.customPackage(key)
                val priority = Prefs.preferredPlayers.indexOf(key)
                val checked = if (selecting) pkg in selected else priority >= 0
                row.text = if (selecting) (if (checked) "✓  $name" else "□  $name")
                    else if (checked) "✓  $name  ·  ${priority + 1}" else "□  $name"
                row.isEnabled = !selecting || pkg != null
                row.alpha = if (row.isEnabled) 1f else 0.45f
                paintSelection(row, checked, 0.1f)
            }
        }
        close.setOnClickListener { selecting = false; selected.clear(); update() }
        check.setOnClickListener { toggleAllSelected(added.toSet(), selected); update() }
        for (v in listOf(add, check, delete, close)) bar.addView(v, LinearLayout.LayoutParams(dp(48), dp(48)))
        for ((key, name) in keys) {
            val pkg = SongPlayer.customPackage(key)
            fun toggle() { if (pkg != null) { if (!selected.add(pkg)) selected.remove(pkg); update() } }
            val row = label(name, 16f, 1f, false).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), 0, dp(14), 0)
                minimumHeight = dp(48)
                isFocusable = true
                setOnClickListener {
                    if (selecting) toggle()
                    else {
                        Prefs.preferredPlayers = togglePlayerChoice(Prefs.preferredPlayers, key)
                        update()
                    }
                }
                setOnLongClickListener {
                    if (pkg != null) { selecting = true; toggle() }
                    else toast("Built-in players can’t be deleted.")
                    true
                }
            }
            playerRows[key] = row to name
            rows.addView(row, LinearLayout.LayoutParams(-1, dp(48)))
        }
        update()
        dialog.show()
    }

    private fun chooseAddedPlayer() {
        val added = Prefs.addedPlayers
        if (added.size >= 30) {
            toast("Remove an added player first. The limit is 30.")
            showPreferredPlayers()
            return
        }
        val choices = SongPlayer.availablePlayers(this).filterNot { it in added }
        if (choices.isEmpty()) {
            lyraDialog().setTitle("Add player")
                .setMessage("Play one song in the player first, then return here. Lyra needs Notification access to detect it.")
                .setPositiveButton("OK") { _, _ -> showPreferredPlayers() }
                .setOnCancelListener { showPreferredPlayers() }.show()
            return
        }
        val names = choices.map { "${SongPlayer.playerLabel(this, it)}\n$it" }.toTypedArray()
        lyraDialog().setTitle("Add player")
            .setItems(names) { _, index ->
                val pkg = choices[index]
                Prefs.addedPlayers = Prefs.addedPlayers + pkg
                Prefs.preferredPlayers = listOf("custom:$pkg") + Prefs.preferredPlayers.filterNot { it == "custom:$pkg" }
                showPreferredPlayers()
            }.setNegativeButton("Back") { _, _ -> showPreferredPlayers() }
            .setOnCancelListener { showPreferredPlayers() }.show()
    }

    private fun buildSongs() {
        val holder = FrameLayout(this)
        songShelf = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        emptySongs = label("No music played", 17f, 0.84f, true).apply { gravity = Gravity.CENTER }
        holder.addView(songShelf, FrameLayout.LayoutParams(-1, -2))
        holder.addView(emptySongs, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        content.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        lastSongsLayout = null
        lastPlayerArtwork = emptyMap()
        renderSongs()
    }

    private fun selectAllBox() = com.google.android.material.checkbox.MaterialCheckBox(this).apply {
        contentDescription = "Select all"
        TooltipCompat.setTooltipText(this, "Select all / Deselect all")
    }

    private fun updateSelectAll(box: com.google.android.material.checkbox.MaterialCheckBox,
        entries: Set<String>, selection: Set<String>) {
        box.isEnabled = entries.isNotEmpty()
        box.checkedState = when {
            entries.isNotEmpty() && selection.containsAll(entries) -> 1
            entries.any(selection::contains) -> 2
            else -> 0
        }
    }

    private fun paintSelection(row: View, selected: Boolean, base: Float) {
        if (row.getTag(R.id.selection_state) == selected) return
        row.setTag(R.id.selection_state, selected)
        row.isSelected = selected
        row.background = if (!selected && base == 0f) null
            else panelBackground(14,
                if (selected && !glass) androidx.core.graphics.ColorUtils.blendARGB(cCard, cPrimary, 0.30f)
                else if (selected) cPrimary else cCard, if (selected) 0.35f else base)
    }

    private fun finishSongSelection() {
        selectingSongs = false
        selectedSongs.clear()
        updateSongSelection()
        LibraryIo.main.removeCallbacks(historyRedraw)
        LibraryIo.main.post(historyRedraw)
    }

    private fun toggleSongSelection(id: String) {
        if (!selectingSongs) SongPlayer.cancelPending()
        selectingSongs = true
        if (!selectedSongs.add(id)) selectedSongs.remove(id)
        updateSongSelection()
    }

    private fun buildSongSelectionBar(bar: LinearLayout) {
        selectionCount = label("", 14f, 1f, true).also { bar.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        selectionAll = selectAllBox().also {
            it.setOnClickListener { toggleAllSelected(shownSongIds, selectedSongs); updateSongSelection() }
            bar.addView(it, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        selectionDelete = iconButton(R.drawable.ui_delete, "Delete selected songs") {
            val ids = selectedSongs.toSet()
            val count = ids.size
            if (count > 0) lyraDialog()
                .setTitle(if (count == 1) "Remove song from history?" else "Remove $count songs from history?")
                .setMessage("Custom covers for these songs are removed. Your music files and saved lyrics stay unchanged.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    finishSongSelection()
                    forgetLocalLinks(ids)
                    SongCovers.removeSongs(this, ids)
                    ids.forEach(::forgetResolvedArtwork)
                    SongHistory.removeCatalogEntries(ids)
                    renderSongs(force = true)
                }.show()
        }.also { bar.addView(it, LinearLayout.LayoutParams(dp(48), dp(48))) }
        bar.addView(iconButton(R.drawable.ui_close, "Cancel selection") { finishSongSelection() },
            LinearLayout.LayoutParams(dp(48), dp(48)))
    }

    private fun updateSongSelection() {
        songSelectionBar?.visibility = if (currentPage == 0 && selectingSongs) View.VISIBLE else View.GONE
        searchBack.isEnabled = editingTimestamps || settingsPage != null || (currentPage == 0 && (searchOpen || selectingSongs))
        selectionCount?.text = "${selectedSongs.size} selected"
        selectionAll?.let { updateSelectAll(it, shownSongIds, selectedSongs) }
        selectionDelete?.let {
            it.isEnabled = selectedSongs.isNotEmpty()
            it.alpha = if (it.isEnabled) 1f else 0.38f
        }
        for ((id, card) in songRows) paintSelection(card.first, id in selectedSongs, if (card.second == 2) 0f else 0.44f)
    }

    private fun renderSongs(force: Boolean = false) {
        val shelf = songShelf ?: return
        val catalog = songCatalog(SongHistory.songs)
        songsById = catalog.associateBy { it.display.catalogId }
        val all = catalog.map { it.display }
        val found = searchSongs(all, songQuery)
        shownSongIds = found.mapTo(linkedSetOf()) { it.catalogId }
        selectedSongs.retainAll(shownSongIds)
        updateSongSelection()
        val mode = Prefs.historyView
        val columns = if (resources.configuration.screenWidthDp >= 600) 3 else 2
        val matches = if (mode == 2) {
            val selected = swipeOrder.getOrNull(swipeIndex)
            val ordered = stableSwipeDeck(swipeOrder, found)
            swipeOrder = ordered.map { it.identity }
            swipeIndex = selected?.let { swipeOrder.indexOf(it) }?.takeIf { it >= 0 } ?: swipeIndex
            swipeIndex = swipeIndex.coerceIn(0, ordered.lastIndex.coerceAtLeast(0))
            ordered
        } else found
        val layout = SongsLayout(mode, columns,
            matches.map { SongCardShape(it.catalogId, it.title, songSubtitle(it)) },
            if (mode == 2) matches.getOrNull(swipeIndex)?.catalogId else null,
            all.isEmpty())
        val previousArtwork = lastPlayerArtwork
        lastPlayerArtwork = matches.associate { it.catalogId to it.cover }
        if (!force && layout == lastSongsLayout) {
            // Media sessions may resend thumbnails or timestamps while playing.
            // Update only changed artwork; don't detach every stable card.
            matches.forEach { song ->
                if (previousArtwork[song.catalogId] != song.cover) {
                    songArtworkRefresh[song.catalogId]?.invoke(song)
                }
            }
            return
        }
        lastSongsLayout = layout
        songRows.clear()
        songArtworkRefresh.clear()
        shelf.removeAllViews()
        emptySongs?.apply {
            text = if (all.isEmpty()) "No music played" else "No results"
            visibility = if (matches.isEmpty()) View.VISIBLE else View.GONE
        }
        shelf.visibility = if (matches.isEmpty()) View.GONE else View.VISIBLE
        if (matches.isEmpty()) return
        when (mode) {
            1 -> {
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
                    if (!selectingSongs) playSavedSong(matches[next], allowLaunch = false)
                    card.animate().translationX(-delta * stack.width * 0.62f).rotation(-delta * 7f)
                        .alpha(0f).setDuration(140).withEndAction {
                            swipeTouch = false
                            if (card.isAttachedToWindow) renderSongs(force = true)
                        }.start()
                }
                if (swipeIndex > 0) androidx.core.view.ViewCompat.addAccessibilityAction(card, "Previous song") { _, _ ->
                    go(-1); true
                }
                if (swipeIndex < matches.lastIndex) androidx.core.view.ViewCompat.addAccessibilityAction(card, "Next song") { _, _ ->
                    go(1); true
                }
                val touchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop
                var x = 0f
                var y = 0f
                var dragging = false
                var longPressed = false
                val hold = Runnable {
                    if (!moving && !dragging && card.isAttachedToWindow) {
                        longPressed = true
                        swipeTouch = false
                        card.performLongClick()
                    }
                }
                card.setOnTouchListener { v, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            swipeTouch = true
                            x = event.rawX; y = event.rawY; dragging = false
                            longPressed = false
                            if (!moving) {
                                v.animate().cancel()
                                v.postDelayed(hold, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                            }
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val dx = event.rawX - x
                            val dy = event.rawY - y
                            if (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop) v.removeCallbacks(hold)
                            if (!longPressed && !dragging && kotlin.math.abs(dx) > touchSlop &&
                                kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                                dragging = true
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                            }
                            if (dragging && !moving) {
                                v.translationX = dx * 0.67f
                                v.rotation = (dx / dp(42)).coerceIn(-8f, 8f)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            val dx = event.rawX - x
                            v.removeCallbacks(hold)
                            if (event.actionMasked == MotionEvent.ACTION_UP && !moving && !longPressed) {
                                if (dragging && kotlin.math.abs(dx) > dp(48)) go(if (dx < 0) 1 else -1)
                                else if (dragging) v.animate().translationX(0f).rotation(0f).setDuration(130).start()
                                else if (kotlin.math.abs(event.rawY - y) < touchSlop) v.performClick()
                            } else if (!moving) v.animate().translationX(0f).rotation(0f).setDuration(130).start()
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                            dragging = false
                            if (!moving) {
                                swipeTouch = false
                                LibraryIo.main.removeCallbacks(historyRedraw)
                                LibraryIo.main.post(historyRedraw)
                            }
                            true
                        }
                        else -> true
                    }
                }
                shelf.addView(stack, LinearLayout.LayoutParams(-1, -2))
                shelf.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(label("${swipeIndex + 1} / ${matches.size}", 13f, 0.8f).apply {
                        gravity = Gravity.CENTER
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                })
            }
            else -> for (song in matches) {
                shelf.addView(songCard(song, 0), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
            }
        }
    }

    private fun buildLinkedPlaybackBar(): LinearLayout = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(8), 0)
        setBackgroundColor(cCard)
        playbackTitle = label("", 14f, 1f, true).also {
            it.isSingleLine = true
            it.ellipsize = android.text.TextUtils.TruncateAt.END
            addView(it, LinearLayout.LayoutParams(0, -2, 1f))
        }
        playbackToggle = iconButton(R.drawable.ui_play, "Play") { linkedAudio.toggle() }.also {
            addView(it, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        addView(iconButton(R.drawable.ui_close, "Stop local playback") { linkedAudio.stop() },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        visibility = View.GONE
        playbackBar = this
    }

    private fun updateLinkedAudio() {
        val track = linkedAudio.song
        val controller = linkedAudio.controller
        playbackBar?.visibility = if (track == null) View.GONE else View.VISIBLE
        playbackTitle?.text = track?.title.orEmpty()
        playbackToggle?.apply {
            isEnabled = linkedAudio.prepared
            setImageDrawable(themedIcon(context, if (linkedAudio.playing) R.drawable.ui_pause else R.drawable.ui_play))
            contentDescription = if (linkedAudio.playing) "Pause" else "Play"
        }
        // The normal tracker feeds the widget whenever Notification access is enabled.
        val service = LyricsService.instance?.takeIf { it.isListening }
        if (service != null) service.localPlayback(controller)
        else if (track != null && controller != null) {
            val state = controller.playbackState
            LyricsStore.mediaController = controller
            LyricsStore.onMedia(true, track.title, track.artist, null,
                (controller.metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L) / 1000.0,
                (state?.position ?: 0L) / 1000.0, true, linkedAudio.playing, 1.0, false)
        } else if (track == null && LyricsStore.mediaController?.packageName == packageName) {
            LyricsStore.mediaController = null
            LyricsStore.noPlayer()
        }
    }

    private fun forgetLocalLinks(ids: Set<String>, keep: String? = null) {
        val snapshot = localLinks.all
        val removed = snapshot.filterKeys { it in ids }.values.filterIsInstance<String>().toSet()
        localLinks.edit().apply { ids.forEach { remove(it) } }.apply()
        val remaining = snapshot.filterKeys { it !in ids }.values.toSet()
        for (value in removed) if (value != keep && value !in remaining) runCatching {
            contentResolver.releasePersistableUriPermission(Uri.parse(value), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun playLinked(song: PlayedSong, uri: Uri, explicit: Boolean) {
        linkedAudio.start(song, uri) {
            toast("Couldn’t play the linked audio file.")
            if (explicit && !isFinishing && !isDestroyed &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) offerLink(song, replace = true)
        }
    }

    private fun offerLink(song: PlayedSong, replace: Boolean = false) {
        if (isFinishing || isDestroyed) return
        lyraDialog().setTitle(if (replace) "Choose the file again?" else "Play this song in Lyra?")
            .setMessage("REX doesn’t give Lyra a link to this old track. Choose the original audio file once to play it in Lyra.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Choose audio file") { _, _ ->
                pendingAudioId = song.catalogId
                audioPicker.launch(arrayOf("audio/*"))
            }.show()
    }

    private fun playSavedSong(song: PlayedSong, allowLaunch: Boolean) {
        val entry = songsById[song.catalogId] ?: SavedSong(song, listOf(song))
        val link = if (SongPlayer.rexReplay(entry)) localLinks.getString(song.catalogId, null) else null
        if (link != null) {
            SongPlayer.cancelPending()
            playLinked(song, Uri.parse(link), explicit = allowLaunch)
            return
        }
        linkedAudio.stop()
        SongPlayer.play(this, entry, allowLaunch) {
            if (allowLaunch) offerLink(song)
            else toast("Tap the cover to link the original audio file.")
        }
    }

    override fun onStop() {
        linkedAudio.stop()
        super.onStop()
    }

    private data class ArtworkSlot(val songId: String, val small: Boolean)
    private data class ArtworkFrame(val bitmap: Bitmap, val source: String)
    private val resolvedArtwork = object : android.util.LruCache<ArtworkSlot, ArtworkFrame>(16 * 1024 * 1024) {
        override fun sizeOf(key: ArtworkSlot, value: ArtworkFrame): Int =
            value.bitmap.allocationByteCount.coerceAtLeast(1)
    }

    private fun songSubtitle(song: PlayedSong): String =
        song.artist.ifBlank { song.album.ifBlank { "Unknown artist" } }

    private fun forgetResolvedArtwork(songId: String) {
        resolvedArtwork.remove(ArtworkSlot(songId, small = true))
        resolvedArtwork.remove(ArtworkSlot(songId, small = false))
    }

    private fun refreshSongArtwork(songId: String) {
        // A different view size must read the updated image on its next bind.
        forgetResolvedArtwork(songId)
        val song = songsById[songId]?.display ?: return
        songArtworkRefresh[songId]?.invoke(song)
    }

    private val coverWorkers = java.util.concurrent.Executors.newFixedThreadPool(2)

    override fun onDestroy() {
        if (::wallpaper.isInitialized) wallpaper.detach()
        coverWorkers.shutdownNow()
        super.onDestroy()
    }

    private fun songCard(song: PlayedSong, mode: Int): LinearLayout {
        val horizontal = mode == 0
        val dock = themeLayout.dock
        val albumArt = ImageView(this).apply {
            setImageDrawable(themedIcon(context, R.drawable.ic_note))
            scaleType = if (mode == 2) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            contentDescription = null
            background = if (ceramicTheme) ceramicPanel(19, cSurface, recessed = true)
            else GradientDrawable().apply { cornerRadius = dp(appAppearance.radius(12)).toFloat(); setColor(cPrimary.withAlpha(0.24f)) }
            if (ceramicTheme) {
                setPadding(dp(4), dp(4), dp(4), dp(4))
                imageTintList = ColorStateList.valueOf(cPrimary)
            }
            clipToOutline = true
        }
        val placeholderBackground = albumArt.background
        val placeholderTint = albumArt.imageTintList
        fun cover(bitmap: Bitmap?) {
            if (bitmap == null) {
                albumArt.setImageDrawable(themedIcon(albumArt.context, R.drawable.ic_note))
                albumArt.imageTintList = placeholderTint
                albumArt.background = placeholderBackground
                return
            }
            albumArt.imageTintList = null
            albumArt.setImageBitmap(bitmap)
            if (mode == 2 && !ceramicTheme) albumArt.background = GradientDrawable().apply {
                // The outline still rounds the artwork, but no broad coloured bars sit behind it.
                cornerRadius = dp(appAppearance.radius(16)).toFloat()
                setColor(Color.TRANSPARENT)
            }
        }
        val slot = ArtworkSlot(song.catalogId, small = horizontal)
        var loadGeneration = 0
        fun refreshArtwork(current: PlayedSong) {
            val generation = ++loadGeneration
            // Keep the previously resolved image visible until the new one
            // arrives, and reject a late result from an earlier revision.
            coverWorkers.execute {
                val image = SongCovers.bitmap(applicationContext, current, small = horizontal)
                    ?: current.cover.takeIf(String::isNotEmpty)?.let { current.coverBitmap() }
                LibraryIo.main.post {
                    if (!isDestroyed && albumArt.isAttachedToWindow && generation == loadGeneration) {
                        if (image == null) resolvedArtwork.remove(slot)
                        else resolvedArtwork.put(slot, ArtworkFrame(image, current.cover))
                        cover(image)
                    }
                }
            }
        }
        songArtworkRefresh[song.catalogId] = ::refreshArtwork
        val retained = resolvedArtwork.get(slot)
        retained?.let { cover(it.bitmap) }
        if (retained == null || retained.source != song.cover) refreshArtwork(song)
        return LinearLayout(this).apply {
            orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = if (horizontal) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
            val inset = dp(when (dock) {
                ThemeDock.LEDGER, ThemeDock.RAIL -> 6
                ThemeDock.GARDEN, ThemeDock.BEVEL, ThemeDock.CAPSULE, ThemeDock.FLOAT -> 12
                else -> 9
            })
            setPadding(inset, inset, inset, inset)
            songRows[song.catalogId] = this to mode
            paintSelection(this, song.catalogId in selectedSongs, if (mode == 2) 0f else 0.44f)
            foreground = RippleDrawable(ColorStateList.valueOf(cOnSurface.withAlpha(0.12f)), null,
                GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Color.WHITE) })
            val size = dp(when (mode) {
                0 -> when (dock) {
                    ThemeDock.LEDGER, ThemeDock.RAIL -> 43
                    ThemeDock.GARDEN, ThemeDock.CAPSULE, ThemeDock.FLOAT -> 64
                    else -> 54
                }
                2 -> minOf((resources.configuration.screenHeightDp * 0.62f).toInt(), 620).coerceAtLeast(120)
                else -> 112
            })
            addView(albumArt, LinearLayout.LayoutParams(if (horizontal) size else -1, size))
            val words = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(if (horizontal || mode == 2) dp(10) else 0, if (mode == 2) dp(13) else if (horizontal) 0 else dp(6), 0, 0)
                addView(label(song.title, if (mode == 2) 18f else 14f, 1f, true).apply {
                    if (dock != ThemeDock.STOCK) typeface = appAppearance.heading()
                    maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                })
                val subtitle = songSubtitle(song)
                addView(label(subtitle, 12f, 0.7f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            }
            val coverAction = iconButton(R.drawable.ui_more, "Custom cover for " + song.title) {
                if (selectingSongs) toggleSongSelection(song.catalogId) else showCustomCover(song)
            }
            if (horizontal) {
                addView(words, LinearLayout.LayoutParams(0, -2, 1f))
                addView(coverAction, LinearLayout.LayoutParams(dp(48), dp(48)))
            } else addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(words, LinearLayout.LayoutParams(0, -2, 1f))
                addView(coverAction, LinearLayout.LayoutParams(dp(48), dp(48)))
            }, LinearLayout.LayoutParams(-1, -2))
            if (horizontal) addView(ImageView(context).apply {
                setImageDrawable(themedIcon(context, R.drawable.ui_play))
                imageTintList = ColorStateList.valueOf(cOnSurface.withAlpha(0.70f))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(20), dp(20)))
            contentDescription = "Play ${song.title}, ${song.artist}"
            isFocusable = true
            setOnLongClickListener { toggleSongSelection(song.catalogId); true }
            setOnClickListener {
                if (selectingSongs) toggleSongSelection(song.catalogId)
                else playSavedSong(song, allowLaunch = true)
            }
        }
    }
}
