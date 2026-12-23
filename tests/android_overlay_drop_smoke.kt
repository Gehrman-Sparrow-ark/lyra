package com.lyricswidget.app

fun main() {
    // 3x portrait display with system bars; bin is centered and above the nav area.
    val portrait = OverlayRect(0, 96, 1080, 2280)
    val bin = checkNotNull(overlayBinBounds(portrait, 228, 186, 54))
    check(bin == OverlayRect(426, 2040, 654, 2226))
    check(bin.contains(540f, 2150f) && !bin.contains(540f, 2226f))
    check(!bin.contains(Float.NaN, 2150f) && !bin.contains(655f, 2150f))

    // IME or a landscape cutout makes the bin follow the usable area, not screen bottom.
    val ime = OverlayRect(44, 96, 1000, 1400)
    check(overlayBinBounds(ime, 228, 186, 54) == OverlayRect(408, 1160, 636, 1346))
    check(overlayBinBounds(OverlayRect(0, 0, 1080, 200), 228, 186, 54) == null)
    check(overlayBinBounds(OverlayRect(0, 0, 100, 900), 228, 186, 54) == null)

    // Use the display origin and system/IME insets, not the floating card's
    // short visible window frame. The latter used to put the bin near the card.
    val insetDisplay = OverlayRect(80, 40, 1160, 2440)
    val system = OverlayInsets(27, 82, 15, 132)
    val withKeyboard = safeOverlayDisplay(insetDisplay, system, imeBottom = 900)
    check(withKeyboard == OverlayRect(107, 122, 1145, 1540))
    val keyboardBin = checkNotNull(overlayBinBounds(withKeyboard, 324, 198, 54))
    check(keyboardBin == OverlayRect(464, 1288, 788, 1486))
    check(safeOverlayDisplay(insetDisplay, system, imeBottom = 0) == OverlayRect(107, 122, 1145, 2308))
    // Compact display can shrink the chip, never smaller than its usable minimum.
    val compact = OverlayRect(200, 300, 468, 530)
    check(overlayBinBounds(compact, 324, 198, 54, 216, 144) == OverlayRect(200, 300, 468, 476))
    check(overlayBinBounds(compact, 324, 198, 54, 216, 177) == null)
    check(keyboardBin.intersection(OverlayRect(100, 80, 1000, 1450)) == OverlayRect(464, 1288, 788, 1450))
    check(keyboardBin.intersection(OverlayRect(0, 0, 320, 330)) == null)

    check(!crossedOverlaySlop(3f, 4f, 5))
    check(crossedOverlaySlop(4f, 4f, 5))
    check(!crossedOverlaySlop(0f, 0f, 5))
    check(!crossedOverlaySlop(Float.NaN, 48f, 5))
    check(!crossedOverlaySlop(16f, Float.POSITIVE_INFINITY, 5))

    val drag = OverlayDropSession()
    check(drag.release(540f, 2150f, bin) == OverlayDropResult.IGNORE) // a tap never started a drag
    drag.start()
    drag.update(540f, 2150f, bin)
    check(drag.active && drag.hovered) // hover alone never hides
    drag.update(250f, 2150f, bin)
    check(drag.active && !drag.hovered)
    check(drag.release(250f, 2150f, bin) == OverlayDropResult.MOVE)
    check(!drag.active && !drag.hovered)

    drag.start()
    drag.update(540f, 2150f, bin)
    check(drag.cancel()) // Android gesture cancel, rotation, lock or multi-touch
    check(!drag.cancel())
    check(drag.release(540f, 2150f, bin) == OverlayDropResult.IGNORE)

    drag.start()
    drag.update(540f, 2150f, bin)
    check(drag.release(540f, 2150f, null) == OverlayDropResult.MOVE) // absent overlay cannot dismiss
    drag.start()
    check(drag.release(540f, 2150f, bin) == OverlayDropResult.DISMISS)
    check(drag.release(540f, 2150f, bin) == OverlayDropResult.IGNORE)
    println("PASS: overlay drop geometry, threshold, hover, normal move, cancel, and release-only hide")
}
