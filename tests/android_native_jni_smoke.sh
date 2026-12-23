#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")/.."
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT HUP INT TERM
cargo build --locked --manifest-path lyrics-core/Cargo.toml --features jvm-test --lib
javac -encoding UTF-8 -d "$classes" tests/android_native_jni_smoke.java
java -Djava.library.path="${CARGO_TARGET_DIR:-$PWD/lyrics-core/target}/debug" -cp "$classes" com.lyricswidget.app.NativeLyrics
