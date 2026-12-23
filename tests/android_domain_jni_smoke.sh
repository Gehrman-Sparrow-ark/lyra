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
kotlinc -classpath "$json_jar" -include-runtime -d "$scratch/domain.jar" \
    "$src"/{AndroidDomain,SongModel,SongCatalog,ReplayMetadata,PlayerPreferences,AndroidReleaseTags,LyraRepository,BackupSchema}.kt \
    tests/android_{song_catalog,player_preferences,domain_jni,lyra_repo,backup_schema}_smoke.kt
for main in Android_song_catalog_smokeKt Android_player_preferences_smokeKt Android_domain_jni_smokeKt \
    Android_lyra_repo_smokeKt Android_backup_schema_smokeKt; do
    java -Djava.library.path="$native_dir" -cp "$scratch/domain.jar:$json_jar" "com.lyricswidget.app.$main"
done
bash tests/android_backup_compat_smoke.sh "$json_jar" "$native_dir"
