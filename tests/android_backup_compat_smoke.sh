#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
json_jar=${1:?Supply an absolute path to a JVM org.json jar}
if [ "$#" -ge 2 ]; then
    native_dir=$2
else
    cargo build --locked --manifest-path lyrics-core/Cargo.toml --features jvm-test
    native_dir=${CARGO_TARGET_DIR:-"$PWD/lyrics-core/target"}/debug
fi
scratch=$(mktemp -d)
trap 'rm -r -- "$scratch"' EXIT
src=android/app/src/main/java/com/lyricswidget/app
git show "android-v1.1.1:$src/BackupSchema.kt" |
    sed -e 's/BackupSchema/LegacyBackupSchema/g' -e 's/fun readBounded/fun legacyReadBounded/' > "$scratch"/LegacyBackupSchema.kt
kotlinc -classpath "$json_jar" -include-runtime -d "$scratch"/backup.jar \
    "$src"/{AndroidDomain,SongModel,BackupChoices,BackupSchema,PlayerPreferences,RefreshRateSelection}.kt \
    "$scratch"/LegacyBackupSchema.kt tests/android_backup_compat_smoke.kt
java -Djava.library.path="$native_dir" -cp "$scratch/backup.jar:$json_jar" com.lyricswidget.app.Android_backup_compat_smokeKt
