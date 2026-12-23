#!/usr/bin/env python3
"""Load the actual QML against a fixture-enabled Rust DLL/so, no live player or network."""
import os
import sys
from pathlib import Path
import tempfile

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
sys.dont_write_bytecode = True
from PySide6.QtCore import QMetaObject, QPointF, QSettings, Qt, QUrl, qInstallMessageHandler
from PySide6.QtQml import QQmlApplicationEngine
from PySide6.QtQuick import QQuickItem
from PySide6.QtTest import QTest
from PySide6.QtWidgets import QApplication
from shiboken6 import delete

PROJECT = Path(__file__).resolve().parents[1]
WINDOWS = PROJECT / "windows"
sys.path.insert(0, str(WINDOWS))
import lyricswidget as widget

def run(root, library):
    os.environ.update(USERPROFILE=str(root), LOCALAPPDATA=str(root))
    app = QApplication([])
    app.setOrganizationName("LyraQs")
    app.setApplicationName("Lyrics Fixture")
    QSettings.setDefaultFormat(QSettings.Format.IniFormat)
    QSettings.setPath(QSettings.Format.IniFormat, QSettings.Scope.UserScope, str(root))
    app.setQuitOnLastWindowClosed(False)
    warnings = []
    previous_handler = qInstallMessageHandler(lambda _mode, _context, msg: warnings.append(msg))
    native = widget.Native(library)
    backend = widget.QtBridge(native)
    backend.timer.stop()
    engine = QQmlApplicationEngine()
    engine.rootContext().setContextProperty("backend", backend)
    engine.load(QUrl.fromLocalFile(str(WINDOWS / "main.qml")))
    assert engine.rootObjects(), warnings
    win = engine.rootObjects()[0]

    def find(name):
        def walk(item):
            if item.objectName() == name:
                return item
            for child in item.childItems():
                hit = walk(child)
                if hit is not None:
                    return hit
            return None
        return walk(win.contentItem())

    def click(name):
        item = find(name)
        assert item is not None and item.isVisible(), (name, warnings)
        center = item.mapToScene(QPointF(item.width() / 2, item.height() / 2))
        QTest.mouseClick(win, Qt.MouseButton.LeftButton, Qt.KeyboardModifier.NoModifier, center.toPoint())
        app.processEvents()

    def fixture(action, payload):
        native.call(action, value=payload)
        backend.poll()
        app.processEvents()

    backend.send("picker")
    assert not backend.pickerOpen
    fixture("fixtureMedia", {"title": "Fixture track", "position": 10.0})
    backend.setStyleSize(420, 155)
    assert win.width() == 420
    assert QMetaObject.invokeMethod(win, "toggleStyle")
    QTest.qWait(20)
    for name in ("backgroundSwatches", "lineSwatches"):
        row = win.findChild(QQuickItem, name)
        assert row is not None
        assert 20 <= row.property("chipSize") <= 28
        assert row.property("width") <= row.property("available")

    backend.setStyleColor("bg", "#16213E")
    backend.setStyleColor("line", "#FFD166")
    backend.setStyleNumber("alpha", 0.8)
    assert backend.style["bg"] == "#16213E"
    assert backend.style["line"] == "#FFD166"

    backend.searchText("  typed next recording  ")
    assert backend.pickerOpen and backend.searchQuery == "typed next recording"
    assert not win.flags() & Qt.WindowType.WindowDoesNotAcceptFocus
    backend.autoSearch()
    assert not backend.searchQuery
    fixture("fixtureLocal", [{
        "source":"local", "artist":"Test artist", "title":"Fixture track","album":"",
        "duration":120.0, "score":2.0, "path":"",
        "lrc":"[00:10.000]one\n[00:10.200]two\n[00:11.000]three\n"
    }])
    assert backend.idx == 0
    backend.syncTo(0)
    assert backend.idx == 0 and abs(backend.offset + 0.15) < 0.000001
    backend.setLyricSpeed(125)
    assert backend.lyricSpeed == 125 and backend.idx == 2
    backend.setLyricSpeed(100)
    assert backend.idx == 0
    backend.send("flush")
    assert (root / "lyrics-widget" / "style.json").exists()
    assert (root / "Music" / "Lyrics" / "Test artist - Fixture track.lrc").exists()

    bridge_errors = [w for w in warnings if ("TypeError" in w or "ReferenceError" in w)]
    assert not bridge_errors, bridge_errors
    delete(engine)
    qInstallMessageHandler(previous_handler)

if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("Usage: python tests/windows_ui_smoke.py path/to/liblyra_core.so")
    with tempfile.TemporaryDirectory() as folder:
        run(Path(folder), Path(sys.argv[1]).resolve())
    print("Windows QML + Rust fixture integration passed (original QML, timing and persistence)")
