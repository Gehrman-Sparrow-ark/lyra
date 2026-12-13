# Maintaining Lyra

## Where to work

- [Android](../android/) and [Windows](../windows/) contain their own app code and setup guides.
- Linux / Wayland entry points remain at the repository root for the Arch package.
- [Tests](../tests/) contains shared and platform-specific checks.
- [Historical patches](patches/) are references, not install steps.

## Arch packages


1. Edit the files. If you changed any file the package installs (`lyrsearch`, `lyrsave`, `shell.qml`, `lyrics-widget-setup`, `LICENSE`), run `updpkgsums` (from `pacman-contrib`) so the checksums in `PKGBUILD` match.
2. Raise `pkgver` or `pkgrel` in `PKGBUILD`, commit and `git push`.
3. `bash release.sh` builds and stages the package under `dist/`. It publishes nothing.
4. `bash publish.sh` uploads it: an immutable versioned release first, then the package to the `repo` feed, then the feed database, checking each download. It refuses to run from uncommitted or unpushed work.
5. Update machines with `sudo pacman -Syu`, then run `lyrics-widget-setup` again so the copied `shell.qml` refreshes.

The staged `SHA256SUMS` and `PROVENANCE.txt` record what was built. They are not a digital signature.

Tests: `python -m unittest discover -s tests -p "test_*.py"` needs only Python. The two `*_smoke.py` files in `tests/` need PySide6 and run offscreen.

The Python unit test command does not require a GUI. The two smoke scripts require PySide6 and run offscreen. Check native Wayland behavior and Windows global hotkeys/window focus on the respective platforms.

## Android build check

The [Android workflow](../.github/workflows/android.yml) builds a debug APK using JDK 17 and Gradle 8.7. It does not publish the signed Android release.
