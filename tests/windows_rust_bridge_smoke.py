"""Real Windows Rust DLL/Qt route. Uses isolated data, never live preferences."""
import importlib.util
import os
from pathlib import Path
import sys
import tempfile

from PySide6.QtCore import QUrl
from PySide6.QtQml import QQmlApplicationEngine
from PySide6.QtWidgets import QApplication

root = Path(__file__).resolve().parents[1]
module_spec = importlib.util.spec_from_file_location("lyra_ui", root / "windows" / "lyricswidget.py")
module = importlib.util.module_from_spec(module_spec)
module_spec.loader.exec_module(module)

def check():
    app = QApplication([])
    app.setOrganizationName("LyraTests")
    app.setApplicationName("LyraRustQa")
    with tempfile.TemporaryDirectory() as isolated:
        os.environ["USERPROFILE"] = isolated
        os.environ["LOCALAPPDATA"] = isolated
        native = module.Native()
        bridge = module.QtBridge(native)
        bridge.timer.stop()
        before = bridge.shown
        bridge.send("toggle")
        assert bridge.shown != before
        bridge.shown = True
        assert bridge.shown is True
        bridge.setStyleColor("bg", "#234567")
        assert bridge.style["bg"] == "#234567"
        bridge.send("flush")
        assert (Path(isolated) / "lyrics-widget" / "style.json").is_file()

        engine = QQmlApplicationEngine()
        engine.rootContext().setContextProperty("backend", bridge)
        engine.load(QUrl.fromLocalFile(str(root / "windows" / "main.qml")))
        assert engine.rootObjects(), "QML failed to load"
        app.processEvents()
        # Opening the UI may clamp the previous size, but may not change the palette.
        assert bridge.style["bg"] == "#234567"
        del engine

if __name__ == "__main__":
    if sys.platform != "win32":
        raise SystemExit("Run this test on Windows with the built DLL.")
    check()
    print("Rust DLL + Qt/QML bridge verified")
