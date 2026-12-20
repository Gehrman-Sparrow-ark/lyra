# Lyra for Windows

A floating synced-lyrics pill that follows whatever you play (Spotify, YouTube Music in a browser, and any app that reports to Windows' media controls). It checks your own `.lrc` folder first, then LRCLIB, Kugou and NetEase.

[Choose another platform](../README.md#downloads)

## Requirements

- Windows 10 1809 or newer, or Windows 11, on x64.
- x64 CPython 3.11 or 3.12 from [python.org](https://www.python.org/downloads/) with the `py` launcher. Installation tries 3.12 first and then 3.11. Python installed for ARM64 or 32-bit Windows is not covered by this dependency lock.

## Install

Download the ZIP of a release (it never changes after publishing):
[windows-v1.0.0](https://github.com/Gehrman-Sparrow-ark/lyra/releases/download/windows-v1.0.0/Lyra-Windows-1.0.0.zip).
Or clone the repository: `git clone https://github.com/Gehrman-Sparrow-ark/lyra.git`. Extract or clone to a normal local folder and open its `windows` subfolder.

Double-click `install.bat` or run it in Command Prompt. It uses a private `.venv` in this copy, repairs missing pip in an otherwise compatible environment, installs the pinned and hash-checked widget dependencies, runs dependency and import checks, and then asks whether to start the widget with Windows. If you say Yes, it saves a shortcut in your per-user Startup folder and reads back the target, working directory and arguments. To skip that prompt and never change Startup, run:

```bat
install.bat --no-autostart
```

If Windows or your organization blocks the installer, stop. Verify the ZIP source and record the exact Windows warning. Do not change SmartScreen, Smart App Control or administrator policy for this app.

## Run

After setup prints `Dependencies installed in .venv`, double-click `run.bat` or run it from Command Prompt. It uses this copy's virtual environment and keeps a console available to show startup errors. Play a song in an app that reports to Windows media controls. If the widget starts, its tray icon gives access to the picker and Quit.

```bat
.venv\Scripts\python.exe lyricswidget.py
```

## Update

Quit with the widget's tray menu before updating. For a ZIP, extract the newer release into a separate folder and run its `install.bat`, then re-enable autostart from that copy only if desired. For a Git clone, run `git pull` and rerun `install.bat` if `requirements.txt` or `install.bat` changed, or the launcher reports missing dependencies. Do not overwrite an existing virtual environment or copy one between folders.

## Hotkeys

| Keys | Action |
| --- | --- |
| Ctrl+Alt+L | Show or hide the widget |
| Ctrl+Alt+P | Open the lyrics picker |
| Ctrl+Alt+R | Reload the search |
| Ctrl+Alt+= | Lyrics half a second earlier |
| Ctrl+Alt+- | Lyrics half a second later |

You can change them in the `HOTKEYS` table in `lyricswidget.py`.

## Using it

- Drag the grip bar at the top to move it, and drag any corner to resize it.
- Click the line being sung to fix a constant timing offset. The offset is saved in the `.lrc` file.
- If regular-version lyrics drift on a sped-up/nightcore or slowed upload, click the percentage at the top left. Try **125%** for sped-up (the lyrics advance faster), **75%** for slowed, or **100%** to reset. Fine-tune by 1% between 50% and 200%, then click the line being sung if a constant offset remains. This changes only lyric timing. The setting is saved by the artist and title reported by the player; two uploads with exactly the same metadata share the setting. Use 100% if the lyrics are already timed for your version.
- **Time match** compares the song and lyric-version durations: shorter ÷ longer. For example, **3:12 ÷ 4:00 = 80%**. Missing duration shows **N/A**. The score does not check individual lyric timestamps.
- **Estimated speed** divides the selected lyrics version's duration by the playing song's duration. For example, **4:00 ÷ 3:12 = 125%**. Press **Use 125%** to apply it, or adjust manually. If the lyrics have no duration metadata, the last timed lyric gives a rough estimate and may underestimate songs with an outro. If the player does not report a duration, or there are not enough timed lyrics, no estimate is shown. Compare the same edit of the song.
- Only one panel opens at a time. The widget temporarily shrinks if the panel would run off the monitor's work area, then restores your previous size and position when you close it.
- The list button opens the picker. Type artist and title in the search box, or click a result to use it. Your choice is saved to `Music\Lyrics`.
- After a typed search an **Auto** button appears next to Search. Press it, or clear the box and press Enter, to go back to automatic matching. Reload and a new song also reset to automatic.
- The reload button redoes the search. The Aa button opens the style panel (background colour, line colour, transparency, text size).
- Right-click the tray icon for show/hide, choose lyrics, reload, search by hand, open the lyrics folder and quit.

## Files

- Lyrics you pick or adjust: `%USERPROFILE%\Music\Lyrics`
- Per-track lyric speeds: `%LOCALAPPDATA%\lyrics-widget\lyric-speeds.json`
- Style settings: `%LOCALAPPDATA%\lyrics-widget\style.json`
- Log: `%LOCALAPPDATA%\lyrics-widget\lyrics-widget.log`

## Privacy

Song titles and artists are sent to LRCLIB, Kugou and NetEase to find lyrics. Kugou and NetEase are unofficial endpoints and may change or stop working.

## Troubleshooting

- **`No module named PySide6` or PySide6 could not load:** open Command Prompt in the `windows` folder and run `install.bat --no-autostart`. Start `run.bat` only after setup succeeds.
- **`No module named pip` on an older installer:** if `.venv\Scripts\python.exe` exists, run `.venv\Scripts\python.exe -I -m ensurepip --upgrade`, then rerun `install.bat --no-autostart`. Fresh installs do not need this manual step.
- **Incomplete or incompatible `.venv`:** if setup cannot repair it, close the widget, rename `.venv` to an unused name such as `.venv-broken`, then rerun `install.bat --no-autostart`. Your saved lyrics and settings are outside `.venv`. If setup fails again, keep the first error message.

- **Black box instead of a see-through pill:** report your Windows build, GPU and the exact error or log; do not change Windows security settings.
- **Nothing appears:** read the log: `type %LOCALAPPDATA%\lyrics-widget\lyrics-widget.log`
- **A hotkey does nothing:** another program already uses it, and the log says so. Change it in `HOTKEYS`.
- **No lyrics for a song:** use the picker's search box, or open `Music\Lyrics` and add an `.lrc` file named like the song.
- **Chinese, Japanese or Korean lyrics show as boxes:** install a CJK font such as Noto Sans CJK.

## Uninstall

Quit the widget, open `shell:startup` and remove the Lyrics Widget shortcut if you created one, then remove the widget folder if no longer needed. This removes only this copy's `.venv`; do not uninstall packages from your global Python. Your lyrics in `Music\Lyrics` and local preferences are stored separately.
