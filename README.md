# Lyra

**Synced lyrics in a floating widget that follows the music you already play.**

Lyra (formerly Lyrics Widget) runs alongside your music player. Use your own timed lyrics or search for a match, then adjust the timing or appearance without changing the music.

## Downloads

Choose your device first. Android, Windows and Linux have different setup steps.

| Platform | Get Lyra | Setup |
| :--- | :--- | :--- |
| **Android** | [Download APK](https://github.com/Gehrman-Sparrow-ark/lyra/releases/download/android-v2.0.0/Lyra-Android-2.0.0-corrected.apk) · [Release notes](https://github.com/Gehrman-Sparrow-ark/lyra/releases/tag/android-v2.0.0) | [Android guide](android/README.md) |
| **Windows** | [Download Windows 3.7.0 x64](https://github.com/Gehrman-Sparrow-ark/lyra/releases/download/windows-v3.7.0/Lyra-Windows-v3.7.0-x64.zip) | [Windows guide](windows/README.md) |
| **Linux / Wayland** | [Download Linux ZIP](https://github.com/Gehrman-Sparrow-ark/lyra/releases/download/v1.3.3-1/Lyra-Linux-1.3.3-1.zip) · [Arch package](docs/linux.md#install-arch) | [Linux guide](docs/linux.md) |
| **iPhone / iPad** | No native download in this repository | — |

Windows uses the `windows` folder in the ZIP and requires Python; it is not a standalone EXE. Linux uses Quickshell and a Wayland compositor. See [all releases](https://github.com/Gehrman-Sparrow-ark/lyra/releases) for version history.

## What you can do

- Keep synced lyrics on screen while you listen.
- Pick a different match or use your own `.lrc` files.
- Adjust lyric timing and the widget’s appearance. Available controls vary by platform.

## Source and help

| Location | What’s there |
| :--- | :--- |
| [`android/`](android/) | Android app source and setup |
| [`windows/`](windows/) | Windows widget source and setup |
| [Linux / Wayland guide](docs/linux.md) | Quickshell setup, Arch install, keybinds and troubleshooting |
| [`tests/`](tests/) · [Maintainer guide](docs/maintainers.md) | Test commands, platform layout and Arch release steps |

Lyrics are not bundled. Lyra can send track titles and artists to lyric providers to look up a match. See the relevant platform guide for details.

[Report a problem](https://github.com/Gehrman-Sparrow-ark/lyra/issues) · [MIT License](LICENSE)
