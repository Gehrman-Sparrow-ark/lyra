#!/usr/bin/env python3
"""Run Windows backend/QML smoke checks without WinRT, Windows hotkeys or network.

From the project root, run: python tests/windows_ui_smoke.py
Requires PySide6. Qt activation eligibility is checked offscreen; Windows
foreground-window and global-hotkey behavior still needs a native check.
"""

import json
import logging
import math
import os
import sys
import tempfile
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ.setdefault("QT_QUICK_BACKEND", "software")
sys.dont_write_bytecode = True

from PySide6.QtCore import QMetaObject, QObject, QPointF, QTimer, Qt, QUrl, qInstallMessageHandler
from PySide6.QtQml import QQmlApplicationEngine
from PySide6.QtQuick import QQuickItem
from PySide6.QtTest import QTest
from PySide6.QtWidgets import QApplication
from shiboken6 import delete

WINDOWS = Path(__file__).resolve().parents[1] / "windows"
sys.path.insert(0, str(WINDOWS))


def run(root):
    os.environ["LOCALAPPDATA"] = str(root)
    import lyricswidget as widget
    sys.excepthook = sys.__excepthook__

    widget.LYR_DIR = root / "Lyrics"
    app = QApplication([])
    app.setQuitOnLastWindowClosed(False)
    warnings = []
    previous_handler = qInstallMessageHandler(lambda mode, context, message: warnings.append(message))

    backend = widget.Backend()
    jobs = []
    backend.spawn = lambda mode, generation: jobs.append((mode, generation, backend.searchQuery))
    engine = QQmlApplicationEngine()
    engine.rootContext().setContextProperty("backend", backend)
    engine.load(QUrl.fromLocalFile(str(WINDOWS / "main.qml")))
    assert engine.rootObjects(), warnings
    win = engine.rootObjects()[0]
    editor = win.findChild(QObject, "lyricsSearchInput")
    assert editor is not None
    no_focus = Qt.WindowType.WindowDoesNotAcceptFocus

    backend.searchText("cold search")
    backend.onHotkey("picker")
    assert not backend.pickerOpen and not jobs and win.flags() & no_focus

    backend.onMedia(True, "First track", "An artist", 10.0, 120.0, False)
    initial = backend.gen
    backend.setStyleSize(420, 155)
    assert win.width() == 420
    assert QMetaObject.invokeMethod(win, "toggleStyle")
    QTest.qWait(20)
    y = win.y()
    for name in ("backgroundSwatches", "lineSwatches"):
        row = win.findChild(QQuickItem, name)
        assert row is not None
        assert 20 <= row.property("chipSize") <= 28
        assert row.property("width") <= row.property("available")
        assert len([child for child in row.childItems() if child.property("width") == row.property("chipSize")]) == 9

    # Opening from the backend exercises the same route as the tray/global hotkey.
    backend.onHotkey("picker")
    QTest.qWait(20)
    assert backend.pickerOpen and not win.property("styleOpen")
    assert not win.flags() & no_focus
    assert editor.property("focus") and editor.property("activeFocus"), warnings
    assert win.y() == y
    assert len(jobs) == 1, jobs  # Online runs only once the local pass has returned.
    backend.onLocal(initial, {"candidates": []})
    assert jobs[-1] == ("--online-only", initial, "")

    # Closing by selecting Aa allows a pending search to finish but never reopens it.
    backend.searchText("  manual artist title  ")
    manual = backend.gen
    assert backend.pickerOpen and editor.property("text") == "manual artist title"
    assert jobs[-1] == ("--local-only", manual, "manual artist title")
    assert QMetaObject.invokeMethod(win, "toggleStyle")
    backend.onLocal(manual, {"candidates": []})
    backend.onOnline(manual, {"candidates": []})
    QTest.qWait(20)
    assert not backend.pickerOpen and win.property("styleOpen")
    assert win.flags() & no_focus and win.y() == y

    # Reload is a fresh lookup using the actual track; stale responses are ignored.
    backend.reload()
    automatic = backend.gen
    assert backend.searchQuery == "" and editor.property("text") == ""
    assert jobs[-1] == ("--local-only", automatic, "")
    backend.onOnline(manual, {"candidates": [{"title": "stale"}]})
    assert backend.cands == [] and not backend.pickerOpen

    backend.searchText("second manual query")
    stale = backend.gen
    backend.onMedia(True, "Second track", "An artist", 10.0, 120.0, False)
    assert backend.gen > stale and backend.searchQuery == "" and editor.property("text") == ""
    backend.onOnline(stale, {"candidates": []})
    assert not backend.pickerOpen

    # Verify the selected line is active, not the one 200 ms later.
    lrc = "[00:10.000]First\n[00:10.200]Second\n[00:11.000]Third\n"
    backend.onLocal(backend.gen, {"candidates": [{"source": "local", "lrc": lrc}]})
    backend.tick()
    assert backend.idx == 0  # The normal +150 ms display lead remains.
    backend.syncTo(0)
    backend.tick()
    assert backend.idx == 0 and math.isclose(backend.offset, -0.15)

    # Replacing a candidate after a click flushes the previous candidate's timing.
    old_path = widget.LYR_DIR / "old.lrc"
    old_path.parent.mkdir()
    old_path.write_text(lrc, encoding="utf-8")
    backend.curPath = str(old_path)
    backend.cands = [{"source": "local", "lrc": lrc.replace("First", "Replacement")}]
    backend.pick(0)
    assert old_path.read_text(encoding="utf-8").startswith("[offset:-150]\n")
    assert "Replacement" in backend.rawLrc and not backend.saveTimer.isActive()

    def click(item):
        assert item is not None and item.isVisible()
        center = item.mapToScene(QPointF(item.width() / 2, item.height() / 2))
        QTest.mouseClick(win, Qt.MouseButton.LeftButton, Qt.KeyboardModifier.NoModifier, center.toPoint())

    def speed_control(name):
        # Repeater delegates are visual children, not necessarily QObject children.
        def find(item):
            if item.objectName() == name:
                return item
            for child in item.childItems():
                hit = find(child)
                if hit is not None:
                    return hit
        return find(win.contentItem())

    # Time Match is a duration comparison, independent of the ranking score.
    assert widget.duration_match_label(240.0, 192.0) == "Time match: 80%"
    assert widget.duration_match_label(192.0, 240.0) == "Time match: 80%"
    assert widget.duration_match_label(192.0, 192.0) == "Time match: 100%"
    assert widget.duration_match_label(0.0, 192.0) == "Time match: N/A"
    assert widget.duration_match_label(192.0, float("nan")) == "Time match: N/A"
    assert widget.candidate_duration({"lrc": "[length:04:00]", "duration": 192}) == 240.0

    # Exercise the actual Windows QML buttons and immediate highlight update.
    click(speed_control("lyricsSpeedButton"))
    assert win.property("speedOpen") and not win.property("styleOpen") and win.y() == y
    click(speed_control("lyricSpeedFaster"))
    assert backend.lyricSpeed == 125 and backend.idx == 2
    click(speed_control("lyricSpeedUp"))
    assert backend.lyricSpeed == 126
    click(speed_control("lyricSpeedDown"))
    assert backend.lyricSpeed == 125
    click(speed_control("lyricSpeedSlowed"))
    assert backend.lyricSpeed == 75 and backend.idx == -1
    click(speed_control("lyricSpeedReset"))
    assert backend.lyricSpeed == 100 and backend.idx == 0
    assert json.loads((widget.STATE_DIR / "lyric-speeds.json").read_text(encoding="utf-8")) == {}

    click(speed_control("lyricSpeedFaster"))
    assert math.isclose(backend.lyricClock(), 10.15 * 1.25)
    assert backend.curPos() == 10.0
    backend.onMedia(True, "Second track", "An artist", 8.0, 120.0, False)
    assert backend.idx == 0  # Seeking uses the new absolute playback position.
    backend.onMedia(True, "Second track", "An artist", 9.0, 120.0, False)
    assert backend.idx == 2
    backend.syncTo(1)
    backend.tick()
    assert backend.idx == 1 and math.isclose(backend.offset, 10.2 - 9.15 * 1.25)
    backend.nudge(0.5)
    assert math.isclose(backend.offset, 10.2 - 9.15 * 1.25 + 0.625, abs_tol=0.0005)

    backend.onMedia(True, "Different edition", "An artist", 10.0, 120.0, False)
    assert backend.lyricSpeed == 100
    backend.onMedia(True, "Second track", "An artist", 10.0, 120.0, False)
    assert backend.lyricSpeed == 125
    backend.reload()
    assert backend.lyricSpeed == 125

    fresh = widget.Backend()
    fresh.spawn = lambda *args: None
    fresh.onMedia(True, "Second track", "An artist", 10.0, 120.0, False)
    assert fresh.lyricSpeed == 125  # Persisted across restart.
    fresh.setLyricSpeed(0)
    assert fresh.lyricSpeed == 50
    fresh.setLyricSpeed(250)
    assert fresh.lyricSpeed == 200
    (widget.STATE_DIR / "lyric-speeds.json").write_text("not json", encoding="utf-8")
    assert widget.load_lyric_speeds() == {}

    click(speed_control("lyricSpeedReset"))
    backend.onLocal(backend.gen, {"candidates": [{"source": "local", "lrc": lrc}]})
    backend.onMedia(True, "Second track", "An artist", 10.0, 120.0, False)
    backend.onHotkey("picker")
    assert backend.pickerOpen and not win.property("speedOpen") and win.y() == y

    # Try the three real buttons back-to-back on an oversized widget at the screen edge.
    backend.togglePicker()
    area = win.screen().availableGeometry()
    backend.setStyleSize(area.width() + 72, area.height() - 40)
    win.setX(area.x() - 48)
    win.setY(area.y() + 20)
    compact = win.geometry()
    buttons = {
        "speed": "lyricsSpeedButton",
        "style": "lyricsStyleButton",
        "picker": "lyricsPickerButton",
    }

    def check_panel(panel):
        assert win.property("activePanel") == panel
        for name in buttons:
            item = speed_control("lyrics" + name.title() + "Panel")
            assert item.isVisible() == (name == panel), name

    for panel in ("speed", "style", "picker", "style", "speed", "picker", "speed"):
        click(speed_control(buttons[panel]))
        check_panel(panel)
        assert area.contains(win.geometry()), (area, win.geometry())
        assert win.property("pillH") < compact.height()
        assert backend.style["h"] == compact.height()
    QTest.qWait(20)
    assert area.contains(win.geometry())
    click(speed_control(buttons["speed"]))
    check_panel("")
    assert win.geometry() == compact, (win.geometry(), compact)

    # Restore a typical size and check the estimate on candidate and media changes.
    backend.setStyleSize(520, 150)
    win.setX(area.x() + 30)
    win.setY(area.y() + 350)
    click(speed_control(buttons["speed"]))
    estimate = speed_control("lyricSpeedEstimate")
    backend.onMedia(True, "Ratio example", "An artist", 10, 0, False)
    example = "[00:10.000]First\n[03:36.000]Outro line\n"
    backend.cands = [{"source": "test", "lrc": example, "duration": 240, "score": 1.0}]
    backend.pick(0)
    assert "unavailable" in estimate.property("text")
    backend.onMedia(True, "Ratio example", "An artist", 10, 192, False)
    assert "125% (4:00 lyrics version ÷ 3:12 song)" in estimate.property("text")
    assert backend.lyricSpeed == 100, "the widget should not automatically apply the estimate"
    QTest.qWait(35)
    click(speed_control("lyricSpeedUseEstimate"))
    assert backend.lyricSpeed == 125
    saved = widget.LYR_DIR / "An artist - Ratio example.lrc"
    assert widget.tagged_duration(saved.read_text(encoding="utf-8")) == 240
    backend.cands = [{"source": "local", "lrc": saved.read_text(encoding="utf-8")}]
    assert backend.applyCandidate(0, False)
    assert backend.speedEstimate["percent"] == 125 and not backend.speedEstimate["approximate"]
    backend.cands = [{"source": "local", "lrc": example}]
    assert backend.applyCandidate(0, False)
    assert "113% (3:36 last lyric" in estimate.property("text")
    assert backend.lyricSpeed == 125
    backend.cands = [{"source": "local", "lrc": "[00:10.000]First"}]
    assert backend.applyCandidate(0, False)
    assert "unavailable" in estimate.property("text")
    backend.onMedia(True, "Second track", "An artist", 10, 120, False)
    assert "unavailable" in estimate.property("text"), "the old candidate must not leak to the next track"
    backend.onLocal(backend.gen, {"candidates": [{"source": "local", "lrc": lrc}]})
    backend.setLyricSpeed(100)
    backend.onHotkey("picker")
    check_panel("picker")

    # The normal quit hook flushes both timers before they have time to fire.
    backend.syncTo(0)
    backend.setStyleSize(455, 160)
    app.aboutToQuit.connect(backend.flushPendingSaves)
    QTimer.singleShot(0, app.quit)
    app.exec()
    assert not backend.saveTimer.isActive() and not backend.styleTimer.isActive()
    assert (widget.LYR_DIR / "An artist - Second track.lrc").read_text(encoding="utf-8").startswith("[offset:-150]\n")
    style = json.loads((widget.STATE_DIR / "style.json").read_text(encoding="utf-8"))
    assert style["w"] == 455 and style["h"] == 160
    assert widget.load_style()["w"] == 455
    win.hide()
    delete(engine)
    qInstallMessageHandler(previous_handler)
    assert not [warning for warning in warnings if any(fragment in warning for fragment in ("WindowDoesNotAcceptFocus", "ReferenceError", "TypeError", "Binding loop"))], warnings


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="lyrics-widget-test-") as d:
        try:
            run(Path(d))
        finally:
            logging.shutdown()
    print("Windows backend and offscreen QML smoke checks passed.")
