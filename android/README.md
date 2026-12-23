# Lyra for Android

A floating synced-lyrics card pinned at the top of the screen, like a music player card. It follows any music app that shows a media notification (Spotify, YouTube Music, browsers). Everything is customized inside the app.

[Choose another platform](../README.md#downloads)

## Download

[Download Lyra for Android 1.1.0](https://github.com/Gehrman-Sparrow-ark/lyra/releases/tag/android-v1.1.0)

The new signed app installs alongside the old test app and doesn’t transfer settings or saved timing automatically.

## First run

1. In **System → Setup**, tap **Allow** next to Notification access and Display over other apps.
2. Android may restrict notification access for apps installed outside Google Play. If Play Protect blocks installation, keep it enabled. Developers can test in the Android Studio emulator and consult [Google’s Play Protect guidance](https://developers.google.com/android/play-protect/warning-dev-guidance).
3. Set battery to **Unrestricted** so the card keeps running. On Xiaomi, also turn on Autostart.
4. Leave Lyrics Widget settings and press Play in your music app. The card can appear while the player is still sending song info or while lyrics are loading.

## Four pages (1.1.0)

- **Songs:** A new library shows “No music played.” The toolbar’s search, view and overflow icons reveal controls when needed. The most recent 50 tracks played while notification access is enabled are kept on your device, with title, artist, album, originating player and a thumbnail when the player shares usable artwork. The same song is shown once when its title and artist match after common upload labels are removed. Its original player entries are kept for replay. Search by title, artist or album and switch between List, Grid and Swipe. Swipe left or right across the unstretched cover to request playback of the revealed track. Tapping a track also requests playback. Choose the Original player, Spotify, YouTube Music or YMusic. Swipes stay in Lyrics Widget and use an active player’s media session. With no active session for the chosen player, tap a song to open that player and request playback by title and artist. If the player doesn’t support search-and-play, the app tries an exact track link, search results, or opens the player for manual search. Turn off history recording or clear it at any time.
- **Style:** Preview the floating card and adjust colors, size, cover colors, presets and controls. The app accent is separate from the card. **Themes** changes the in-app layout, surfaces and icons without changing **Colors** or the launcher icon. Workflows uses a side rail, Liquid Glass uses a floating dock, and Ink uses compact numbered rows.
- **Lyrics:** Play the track first. Use **Choose lyrics** to find a match, then open **Edit lines & timestamps**. On the separate Timestamps page, type or edit timed lines such as `[00:12.500] First line`. Tap **Stamp current time** to insert or replace the selected line’s timestamp, or nudge it by 0.10 s. Save to keep the edit for this song. Lyric speed and whole-song offset are separate controls.
- **System:** See the version, set the app’s White/Dark/System mode, or show the actual phone wallpaper behind the app using **Transparent** or **Blurred**. Blurred mode uses Android system blur when available. If the phone does not support it, choose the original wallpaper image under **System → Phone wallpaper → Blurred → Choose wallpaper photo**. The app keeps only a small, blurred copy on the device; it is not part of the backup. Without a chosen photo, unavailable system blur falls back to transparent wallpaper. Select **Custom photo** for an unblurred, app-only wallpaper. The launcher logo is independent of Themes. If you want to switch the black or white logo explicitly, double-tap the **Lyra** logo at the top of System. Your launcher may take a moment to refresh. Optional automatic update checks run on app open, at most once a day per installation; Android does not install updates silently. The check uses GitHub's API or release feed and opens the official GitHub release if you accept. If the phone cannot reach either check, you can open Releases in your browser.

### Display refresh rate

In **System → Display → Refresh rate**, choose Phone default, 60 Hz, 90 Hz, 120 Hz or 144 Hz. Rates that the display does not offer at its current resolution are unavailable. The app and floating widget send Android a preference; this does not change the phone-wide setting or the speed of the lyrics. Android may use another rate under device or power limits.

### Back up before uninstalling

In **System → Backup & restore**, tap **Export backup** and choose Downloads or cloud storage. Keep the resulting `lyrics-widget-backup.json` private: it includes saved lyrics, per-player lyric speeds, app and widget settings, and recent songs with cover thumbnails. It does not include audio, the temporary automatic lyric cache, account logins or Android permissions.

In another copy of Lyra (Lyrics Widget 1.1.0) or newer, tap **Import backup**, pick the file and confirm. Imported settings and matching lyric files/speeds replace existing values; unrelated saved lyrics are kept. Recent songs merge to the most recent 50. Re-enable Android permissions yourself after reinstalling.

## Using it

- Drag the top handle or swipe across the lyrics to move the card. Turn off **Lock position** first. **X** closes it until you tap **Show widget now** or turn the widget back on.
- Double-tap a blank part of the card to open Lyrics Widget. Tap the album cover to open the active music app if it provides a launch action. Dragging, tapping a lyric and using playback controls still work separately.
- Tap the line being sung to fix a constant timing offset. It is remembered for that song.
- **Lyrics → Timing → Lyric speed** changes the lyric clock from **50% to 200%** without changing the music. Try **125%** for a sped-up track or **100%** if the lyrics already match your version. The app saves the speed by player, artist and title.
- The speed panel estimates **lyrics duration ÷ song duration** (e.g. **4:00 ÷ 3:12 = 125%**). A last-lyric estimate is marked rough because it excludes any outro. The estimate is optional. The **Time match** label compares the shorter duration with the longer one (e.g. **3:12 ÷ 4:00 = 80%**); it is not a measure of line-by-line sync. A missing duration is shown as N/A in search.
- List button: open the widget-styled lyric picker, search by artist and title, and tap a result to use it. **Auto** or an empty search returns to automatic matching; Reload redoes the search.
- **Style → Widget → Show widget now** sends settings to the background and opens the card even if nothing is playing. Leave both automatic hide settings off to keep the card open until you press **X**.
- **System → Lock screen → Show lyrics widget** lets the lyrics card appear above the lock screen when you wake the screen during playback. This is not a notification or an always-on display, and it does not unlock the phone. Use **Back to lock screen** or the Android Back gesture to return to the normal lock screen. Some phones may block it. Anyone looking can see the lyrics, so this preference is opt-in on each device and is not exported in backups.
- Quick Settings tile **Lyrics widget** turns the card on and off.

## Settings (all in the app)

- Presets: Lyrics only, Default, Player
- **App appearance**: System, Light or Dark and a Wallpaper, Classic, Ocean, Forest or Lavender accent. The overlay keeps its own style.
- **Widget look → Match song cover colours**: automatically tint the widget using the current cover. If the cover is missing, the widget uses your saved manual background.
- Transparency, text size, corner roundness, width
- Lines shown (1, 3 or 5) and alignment
- Album art, title, progress bar, play buttons on or off
- Position, lock position, hide when paused or when no lyrics
- Import your own `.lrc` file for the current song

## Notes

- The most recent automatic lyric match is cached on this phone for up to seven days so it can be restored without searching again. Reload still searches again.
- Song titles and artists are sent to LRCLIB, Kugou and NetEase to find lyrics. Lyrics you pick are saved on the phone only.
- The widget uses the player’s Android media session for timing. YMusic compatibility cannot correct a different version of the lyrics, or a skipped section missing from the audio; try a different match or adjust lyric speed if the recording itself differs.
- Build it yourself: `cd android && gradle assembleDebug` (needs the Android SDK and JDK 17). The debug app installs separately from the signed public release and does not share its settings or permissions.

### Build the Rust-backed Android app

Use Gradle 8.7, JDK 17, Android SDK 34 and Android NDK 27.2.12479018. Install the
four Android Rust targets and the pinned `cargo-ndk` plugin before building:

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
cargo install cargo-ndk --version 4.1.2 --locked
cd android
gradle assembleDebug
```

The Gradle build packages `liblyra_core.so` for all four Android ABIs. Kotlin
continues to own Android UI, MediaSession, framework callbacks and OS permissions;
the lyric lookup state machine, synchronization and LRC handling run in Rust.
```sh
unzip -l app/build/outputs/apk/debug/app-debug.apk | grep liblyra_core
```
