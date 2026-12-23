# Lyra Rust QA

## What changed

- **Windows:** Qt/QML remains the presentation layer. The Qt host forwards UI events and reads display deltas from the Rust DLL. The Windows QML file is unchanged. Rust owns Windows Media Controls, hotkeys, track identity and search generation, lyrics selection/reload, the lyric clock, storage, and widget preferences. The old Windows Python search implementation is not used.
- **Android:** The existing Android UI and playback integrations remain. Android framework adapters still use the media-session, accessibility, activity, notification, system settings and content-resolver APIs. Rust is the shared backend for lyrics, matching, state transitions and timing; Android's Rust domain also owns catalog and history policy, player selection and replay planning, artwork-provider lookups, release discovery, and backup encoding and validation. Android keeps the framework calls for actually starting playback, decoding images, writing documents and displaying the result. The app package install and data stay independent of the stable version.
- **Android appearance:** Colors changes the palette; Themes changes visible shapes, opacity and highlights, borders, typography and icon sets. Classic is the compatibility preset.
- **Sources:** The core supports LRCLIB, NetEase, KuGou, Better Lyrics and LyricsPlus alongside saved LRC. Online providers can rate-limit or impose availability rules. The existing display remains line-synced; importing a provider with syllable timing does not imply a syllable-by-syllable view.
- **Performance:** Hot local lookup and native messaging cost are separate from remote service latency. No blanket network-speed claim is made based on the programming language.

## Upstream references

- [mgtaco playback clock](https://github.com/mgtaco/terminal-lyrics/blob/main/src/clock.rs), [Windows media adapter](https://github.com/mgtaco/terminal-lyrics/blob/main/src/player/windows.rs), and [provider strategy](https://github.com/mgtaco/terminal-lyrics#sources).
- [ripgrep](https://github.com/BurntSushi/ripgrep) is a model for avoiding unnecessary local work; it isn't a Lyra runtime dependency.
- [Android PlaybackState](https://developer.android.com/reference/android/media/session/PlaybackState) supplies a monotonic sample epoch and the actual playback rate.

## Reproduce the host fixture test

On a Linux host with Rust stable and PySide6 6.10.2:

```sh
cargo test --locked --manifest-path lyrics-core/Cargo.toml --features jvm-test
cargo build --locked --manifest-path lyrics-core/Cargo.toml --features desktop-test
QT_QPA_PLATFORM=offscreen python tests/windows_ui_smoke.py lyrics-core/target/debug/liblyra_core.so
```

This exercises the real Rust clock, track state, persistence, Qt bridge, and QML without a Windows media session or network. Native Windows and Android device checks are separate.

With JDK, Kotlin 1.9.24 and an absolute path to a JVM org.json JAR, run the Android domain and backup compatibility fixtures against native JNI:

```sh
bash tests/android_domain_jni_smoke.sh /path/to/json.jar
```

These host checks do not exercise Android MediaSession/Intent behavior, audio focus, the notification overlay, or package installation; verify those in the APK on a device.

## Device equivalence test

Use the same edition of the recording and the same local LRC for each app. Do not compare a cover, remaster, lyric video, or different provider result against a studio master.

1. At 30 s, let the player repeat the old sample. Two playback seconds later, the lyric clock should show 32 s at 1×, not rewind.
2. Seek back to 30 s, pause, then resume. The new real seek must be accepted, the position must remain frozen while paused, and resumed playback must not include the paused time.
3. Try 0.75× and 1.25×, then rapid A → B → A. A stale answer from the first A must never replace the current lyrics.
4. Compare the selected line against a few audible timestamps near the start and near the end. A stable offset and a slope error are different faults.
5. On Windows repeat in the affected media player. On Android repeat in the affected player while locked/unlocked. Measure cold and warm provider lookups separately from clock error.
