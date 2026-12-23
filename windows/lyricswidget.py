#!/usr/bin/env python3
"""Qt presentation host. Media, lyrics, persistence and state live in lyra_core.dll."""
import ctypes
import json
import logging
import os
import sys
from pathlib import Path

os.environ.setdefault("QT_QUICK_BACKEND", "software")
os.environ.setdefault("QSG_SOFTWARE_RENDERER_FORCE_PARTIAL_UPDATES", "0")

from PySide6.QtCore import QDir, QLockFile, QObject, QRect, QTimer, QUrl, Property, Signal, Slot
from PySide6.QtGui import QColor, QCursor, QDesktopServices, QIcon, QPainter, QPixmap
from PySide6.QtCore import Qt
from PySide6.QtQml import QQmlApplicationEngine
from PySide6.QtWidgets import QApplication, QInputDialog, QMenu, QMessageBox, QSystemTrayIcon

APP = Path(__file__).resolve().parent
QA = (APP / "Rust-QA.marker").is_file()
LOG = logging.getLogger("lyrics-widget")

FIELDS = {
    "shown": (bool, True), "hasPlayer": (bool, False), "status": (str, ""),
    "lines": ("QVariantList", []), "idx": (int, -1), "offset": (float, 0.0),
    "lyricSpeed": (int, 100), "speedEstimate": ("QVariantMap", {}),
    "srcLabel": (str, ""), "cands": ("QVariantList", []), "curIndex": (int, -1),
    "pickerOpen": (bool, False), "searchQuery": (str, ""), "busy": (bool, False),
    "palette": ("QVariantMap", {}), "style": ("QVariantMap", {}),
}

class Native:
    def __init__(self, test_library=None):
        # Absolute path: never resolve a similarly named DLL in CWD or PATH.
        self.dll = ctypes.CDLL(str(test_library if test_library is not None else APP / "lyra_core.dll"))
        self.dll.lyra_desktop_call.argtypes = [ctypes.c_char_p]
        self.dll.lyra_desktop_call.restype = ctypes.c_void_p
        self.dll.lyra_desktop_free.argtypes = [ctypes.c_void_p]
        self.dll.lyra_desktop_free.restype = None
        self.call("init", appDir=str(APP), qa=QA if test_library is None else False)

    def call(self, action, **payload):
        request = json.dumps({"action": action, **payload}, ensure_ascii=False).encode("utf-8")
        ptr = self.dll.lyra_desktop_call(request)
        if not ptr:
            raise RuntimeError("Lyra engine returned no response")
        try:
            result = json.loads(ctypes.string_at(ptr).decode("utf-8"))
        finally:
            self.dll.lyra_desktop_free(ptr)
        if "error" in result:
            raise RuntimeError(result["error"])
        return result

class QtBridge(QObject):
    # Qt binds to a named property and one notify signal per field.
    def _property(name, type_):
        changed = Signal()
        if name == "shown":
            setter = lambda self, state: self.send("shown", state)
        else:
            setter = None
        return changed, Property(type_, lambda self: self._view[name], setter, notify=changed)

    shownChanged, shown = _property("shown", bool)
    hasPlayerChanged, hasPlayer = _property("hasPlayer", bool)
    statusChanged, status = _property("status", str)
    linesChanged, lines = _property("lines", "QVariantList")
    idxChanged, idx = _property("idx", int)
    offsetChanged, offset = _property("offset", float)
    lyricSpeedChanged, lyricSpeed = _property("lyricSpeed", int)
    speedEstimateChanged, speedEstimate = _property("speedEstimate", "QVariantMap")
    srcLabelChanged, srcLabel = _property("srcLabel", str)
    candsChanged, cands = _property("cands", "QVariantList")
    curIndexChanged, curIndex = _property("curIndex", int)
    pickerOpenChanged, pickerOpen = _property("pickerOpen", bool)
    searchQueryChanged, searchQuery = _property("searchQuery", str)
    busyChanged, busy = _property("busy", bool)
    paletteChanged, palette = _property("palette", "QVariantMap")
    styleChanged, style = _property("style", "QVariantMap")

    def __init__(self, native):
        super().__init__()
        self.native = native
        self._view = {key: default for key, (_, default) in FIELDS.items()}
        self._polling = False
        self._poll_again = False
        self.poll()
        self.timer = QTimer(self)
        self.timer.setInterval(40)
        self.timer.timeout.connect(self.poll)
        self.timer.start()

    def poll(self):
        if self._polling:
            self._poll_again = True
            return
        self._polling = True
        try:
            delta = self.native.call("poll")
            changed = [(key, value) for key, value in delta.items()
                       if key in self._view and self._view[key] != value]
            self._view.update(changed)
            for key, _ in changed:
                getattr(self, key + "Changed").emit()
        except Exception:
            LOG.exception("could not read Lyra view")
            if hasattr(self, "timer"):
                self.timer.stop()
            self._view["status"] = "Lyra backend disconnected; reopen the widget"
            self.statusChanged.emit()
        finally:
            self._polling = False
            if self._poll_again:
                self._poll_again = False
                QTimer.singleShot(0, self.poll)

    def send(self, action, value=None):
        try:
            self.native.call(action, value=value)
            self.poll()
        except Exception:
            LOG.exception("Lyra action failed: %s", action)

    @Slot()
    def reload(self): self.send("reload")
    @Slot()
    def togglePicker(self): self.send("togglePicker")
    @Slot()
    def autoSearch(self): self.send("autoSearch")
    @Slot(str)
    def searchText(self, value): self.send("searchText", value)
    @Slot(int)
    def pick(self, value): self.send("pick", value)
    @Slot(int)
    def syncTo(self, value): self.send("syncTo", value)
    @Slot(int)
    def setLyricSpeed(self, value): self.send("setLyricSpeed", value)
    @Slot()
    def useSpeedEstimate(self): self.send("useSpeedEstimate")
    @Slot(float, float)
    def setStyleSize(self, w, h): self.send("setStyleSize", {"w": w, "h": h})
    @Slot(str, str)
    def setStyleColor(self, key, value): self.send("setStyleColor", {key: value})
    @Slot(str, float)
    def setStyleNumber(self, key, value): self.send("setStyleNumber", {key: value})
    @Slot()
    def resetStyle(self): self.send("resetStyle")

    @Slot(int, int, int, int, result="QVariant")
    def screenWorkArea(self, x, y, width, height):
        rect = QRect(x, y, width, height)
        screen = QApplication.screenAt(rect.center())
        if screen is None:
            def overlap(candidate):
                shared = candidate.geometry().intersected(rect)
                return shared.width() * shared.height()
            screen = max(QApplication.screens(), key=overlap, default=None)
            if screen is None or not overlap(screen):
                screen = QApplication.primaryScreen()
        if screen is None:
            return {}
        area = screen.availableGeometry()
        return {"left": area.x(), "top": area.y(), "width": area.width(), "height": area.height()}

    @Slot(result="QVariant")
    def cursorPos(self):
        point = QCursor.pos()
        return {"x": point.x(), "y": point.y()}

def default_icon():
    pixmap = QPixmap(64, 64)
    pixmap.fill(Qt.transparent)
    painter = QPainter(pixmap)
    painter.setRenderHint(QPainter.Antialiasing)
    painter.setPen(Qt.NoPen)
    painter.setBrush(QColor("#1b1410"))
    painter.drawEllipse(2, 2, 60, 60)
    painter.setPen(QColor("#E9D5BF"))
    font = painter.font()
    font.setPixelSize(38)
    painter.setFont(font)
    painter.drawText(pixmap.rect(), Qt.AlignCenter, "♪")
    painter.end()
    return QIcon(pixmap)

def main():
    app = QApplication(sys.argv)
    app.setApplicationName("Lyrics Widget Rust QA" if QA else "Lyrics Widget")
    app.setQuitOnLastWindowClosed(False)

    lock = QLockFile(QDir.temp().filePath("lyrics-widget-rust-qa.lock" if QA else "lyrics-widget.lock"))
    if not lock.tryLock(100):
        return 0
    try:
        backend = QtBridge(Native())
    except (OSError, RuntimeError) as error:
        QMessageBox.critical(None, "Lyra", "Could not start the Rust backend.\n"
                             "Use a complete Lyra Windows build with lyra_core.dll.\n\n" + str(error))
        return 1

    engine = QQmlApplicationEngine()
    engine.warnings.connect(lambda ws: [LOG.warning("QML: %s", w.toString()) for w in ws])
    engine.rootContext().setContextProperty("backend", backend)
    engine.load(QUrl.fromLocalFile(str(APP / "main.qml")))
    if not engine.rootObjects():
        return 1
    app.aboutToQuit.connect(lambda: backend.send("flush"))

    tray = QSystemTrayIcon(default_icon(), app)
    tray.setToolTip("Lyra Rust QA" if QA else "Lyrics Widget")
    menu = QMenu()

    def add(label, action):
        menu.addAction(label).triggered.connect(lambda *_: action())

    def search_by_hand():
        if not backend.hasPlayer:
            tray.showMessage("Lyrics Widget", "Play a song before looking up lyrics.",
                             QSystemTrayIcon.MessageIcon.Information, 3000)
            return
        text, ok = QInputDialog.getText(None, "Search lyrics", "Artist and title:")
        if ok and text.strip():
            backend.send("shown", True)
            backend.searchText(text)

    def open_folder():
        reply = backend.native.call("openFolder")
        QDesktopServices.openUrl(QUrl.fromLocalFile(reply["lyricsFolder"]))

    add("Show / hide lyrics", lambda: backend.send("toggle"))
    add("Choose lyrics…", lambda: backend.send("picker"))
    add("Reload lyrics", backend.reload)
    add("Search by hand…", search_by_hand)
    add("Open lyrics folder", open_folder)
    menu.addSeparator()
    add("Quit", app.quit)
    tray.setContextMenu(menu)
    tray.activated.connect(lambda reason: backend.send("toggle")
                           if reason == QSystemTrayIcon.ActivationReason.Trigger else None)
    tray.show()

    code = app.exec()
    del engine  # Tear down bindings before their presentation bridge.
    return code

if __name__ == "__main__":
    sys.exit(main())
