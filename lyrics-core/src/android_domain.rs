//! Portable Lyra Android policies. Android owns documents, storage, images and MediaSession I/O.
use regex::Regex;
use serde::Deserialize;
use serde_json::{json, Map, Value};
use std::{
    collections::{HashMap, HashSet},
    sync::LazyLock,
};
use unicode_normalization::UnicodeNormalization;

#[path = "android_cover.rs"]
mod artwork;
#[path = "android_updates.rs"]
mod updates;
static RUNTIME: LazyLock<Option<tokio::runtime::Runtime>> = LazyLock::new(|| {
    tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
        .ok()
});
fn runtime() -> Result<&'static tokio::runtime::Runtime> {
    RUNTIME
        .as_ref()
        .ok_or("Lyra's network engine did not start.")
}

type Result<T> = std::result::Result<T, &'static str>;
const INVALID: &str = "Invalid Android domain request.";
const INVALID_BACKUP: &str = "The backup contains unsupported or invalid settings.";
const MAX_BACKUP: usize = 16 * 1024 * 1024;
const MAX_LRC: usize = 512 * 1024;

fn s<'a>(v: &'a Value, k: &str) -> &'a str {
    v[k].as_str().unwrap_or_default()
}
fn strings(v: &Value) -> Result<Vec<String>> {
    serde_json::from_value(v.clone()).map_err(|_| INVALID)
}
fn utf16_len(s: &str) -> usize {
    s.encode_utf16().count()
}
fn blank(s: &str) -> bool {
    s.trim().is_empty()
}

macro_rules! re {
    ($name:ident, $pattern:literal) => {
        static $name: LazyLock<Regex> =
            LazyLock::new(|| Regex::new($pattern).expect("constant regex"));
    };
}
re!(
    UPLOAD,
    r"(?i)[\[(]\s*(?:(?:official\s+)?(?:music\s+video|lyric\s+video|audio|video)|lyrics)\s*[\])]"
);
re!(
    FEATURING,
    r"(?i)\s*[\[(]?\b(?:feat\.?|ft\.?|featuring)\s+.*$"
);
re!(TOPIC, r"(?i)\s*[-–—]\s*topic\s*$");
re!(CREDIT_SPLIT, r"\s+[-–—]\s+");
re!(ARTIST_SPLIT, r"(?i)\s+(?:&|and|x|with)\s+|,\s*");
re!(KEY_WORD, r"[^\p{L}\p{N}]+");
re!(
    MEDIA_SUFFIX,
    r"(?i)\.(mp3|m4a|aac|flac|wav|ogg|opus|wma|alac|aiff|webm|mp4|mkv)$"
);
re!(
    VIDEO_SUFFIX,
    r"(?i)\s*[\[(]\s*(?:(?:official\s+)?(?:music\s+video|video|audio|visuali[sz]er|lyrics?)|lyric\s+video)\s*[\])]\s*$"
);
re!(
    PACKAGE,
    r"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$"
);
re!(SPOTIFY, r"^[A-Za-z0-9]{22}$");
re!(YOUTUBE, r"^[A-Za-z0-9_-]{11}$");
re!(HEX_COLOR, r"^#[a-fA-F0-9]{6}([a-fA-F0-9]{2})?$");

#[derive(Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
struct Song {
    title: String,
    artist: String,
    album: String,
    player: String,
    media_id: String,
    played_at: i64,
    has_cover: bool,
    media_uri: String,
    catalog_id: String,
}

impl Song {
    fn identity(&self) -> Vec<String> {
        if !self.catalog_id.is_empty() {
            return vec![self.catalog_id.clone()];
        }
        let mut v: Vec<String> = [&self.title, &self.artist, &self.player]
            .into_iter()
            .map(|s| s.trim().to_lowercase())
            .collect();
        if blank(&self.artist) && !blank(&self.media_id) {
            v.push(self.media_id.clone());
        }
        v
    }
}

fn song(v: &Value) -> Result<Song> {
    serde_json::from_value(v.clone()).map_err(|_| INVALID)
}
fn songs(v: &Value) -> Result<Vec<Song>> {
    serde_json::from_value(v.clone()).map_err(|_| INVALID)
}

fn normalized(v: &str) -> String {
    let plain: String = v
        .nfkc()
        .collect::<String>()
        .to_lowercase()
        .replace(['\'', '’'], "");
    KEY_WORD.replace_all(&plain, " ").trim().to_owned()
}
fn primary(v: &str) -> String {
    normalized(
        ARTIST_SPLIT
            .splitn(&FEATURING.replace(v, ""), 2)
            .next()
            .unwrap_or_default(),
    )
}

struct Label {
    title: String,
    artist: String,
    title_key: String,
    artist_key: String,
}
fn track_label(song: &Song) -> Label {
    let mut artist = TOPIC.replace(song.artist.trim(), "").trim().to_owned();
    if matches!(
        normalized(&artist).as_str(),
        "ymusic" | "you tube music" | "youtube music" | "youtube" | "spotify" | "unknown artist"
    ) {
        artist.clear();
    }
    let clean = UPLOAD.replace_all(&song.title, " ");
    let clean = FEATURING.replace(&clean, "");
    let output = clean.trim_matches([' ', '-', '–', '—']);
    let mut parts = CREDIT_SPLIT.splitn(output, 2);
    let left = parts.next().unwrap_or_default();
    let title = match parts.next() {
        Some(right)
            if !blank(left)
                && !blank(right)
                && (artist.is_empty() || primary(&artist) == primary(left)) =>
        {
            if artist.is_empty() {
                artist = left.trim().to_owned();
            }
            right.trim()
        }
        _ => output,
    };
    let title = if blank(title) {
        song.title.trim()
    } else {
        title
    }
    .to_owned();
    let title_key = normalized(&title);
    let artist_key = primary(&artist);
    Label {
        title,
        artist,
        title_key,
        artist_key,
    }
}
fn catalog_key(song: &Song, label: &Label) -> Vec<String> {
    if !label.artist_key.is_empty() && !label.title_key.is_empty() {
        vec![label.title_key.clone(), label.artist_key.clone()]
    } else {
        vec![
            label.title_key.clone(),
            song.player.clone(),
            if blank(&song.media_id) {
                song.artist.clone()
            } else {
                song.media_id.clone()
            },
        ]
    }
}
fn display_id(key: &[String]) -> String {
    key.iter()
        .map(|s| format!("{}:{s}", utf16_len(s)))
        .collect()
}
fn catalog(input: &[Song]) -> Value {
    let order = sorted(input);
    let labels: Vec<Label> = input.iter().map(track_label).collect();
    let mut seen = HashMap::new();
    let mut groups: Vec<(Vec<String>, Vec<usize>)> = Vec::new();
    for i in order {
        let key = catalog_key(&input[i], &labels[i]);
        let group = *seen.entry(key.clone()).or_insert_with(|| {
            let g = groups.len();
            groups.push((key, Vec::new()));
            g
        });
        groups[group].1.push(i);
    }
    Value::Array(
        groups
            .into_iter()
            .map(|(key, variants)| {
                let quality = |i: usize| {
                    let l = &labels[i];
                    let s = &input[i];
                    4 * u8::from(normalized(&s.title) == l.title_key)
                        + 2 * u8::from(!blank(&l.artist) && l.artist == s.artist)
                        + u8::from(s.has_cover)
                };
                let clean = &labels[*variants.iter().rev().max_by_key(|&&i| quality(i)).unwrap()];
                json!({
                    "title": clean.title, "artist": clean.artist, "catalogId": display_id(&key),
                    "variants": variants, "cover": variants.iter().find(|&&i| input[i].has_cover)
                })
            })
            .collect(),
    )
}
fn sorted(input: &[Song]) -> Vec<usize> {
    let mut indexes: Vec<_> = (0..input.len()).collect();
    indexes.sort_by_key(|&i| std::cmp::Reverse(input[i].played_at));
    indexes
}
fn merge(input: &[Song]) -> Value {
    let order = sorted(input);
    let keys: Vec<Vec<String>> = input.iter().map(Song::identity).collect();
    let mut first_art = HashMap::new();
    let mut first_uri = HashMap::new();
    for &i in &order {
        if input[i].has_cover {
            first_art.entry(&keys[i]).or_insert(i);
        }
        if !blank(&input[i].media_uri) {
            first_uri.entry((&keys[i], &input[i].media_id)).or_insert(i);
        }
    }
    let mut seen = HashSet::new();
    Value::Array(
        order
            .into_iter()
            .filter(|&i| seen.insert(&keys[i]))
            .take(50)
            .map(|i| {
                let cover = if input[i].has_cover {
                    Some(i)
                } else {
                    first_art.get(&keys[i]).copied()
                };
                let uri = if !input[i].media_uri.is_empty() {
                    Some(i)
                } else {
                    first_uri.get(&(&keys[i], &input[i].media_id)).copied()
                };
                json!([i, cover, uri])
            })
            .collect(),
    )
}
fn search(input: &[Song], q: &str) -> Vec<usize> {
    let q = q.to_lowercase();
    let terms: Vec<_> = q.split_whitespace().collect();
    input
        .iter()
        .enumerate()
        .filter_map(|(i, s)| {
            let haystack = format!("{} {} {}", s.title, s.artist, s.album).to_lowercase();
            terms.iter().all(|t| haystack.contains(t)).then_some(i)
        })
        .collect()
}
fn artwork_title(title: &str) -> String {
    let mut result = MEDIA_SUFFIX.replace(title.trim(), "").trim().to_owned();
    loop {
        let stripped = VIDEO_SUFFIX.replace(&result, "").trim().to_owned();
        if stripped == result {
            return if blank(&stripped) {
                title.trim().to_owned()
            } else {
                stripped
            };
        }
        result = stripped;
    }
}

fn added(v: &str) -> bool {
    v.len() <= 193 && PACKAGE.is_match(v)
}
fn choice(v: &str) -> bool {
    matches!(v, "original" | "spotify" | "youtube" | "ymusic")
        || v.strip_prefix("custom:").is_some_and(added)
}
fn parse_choices(v: &str) -> Vec<&str> {
    let mut seen = HashSet::new();
    v.split('|')
        .filter(|&s| choice(s) && seen.insert(s))
        .take(35)
        .collect()
}
fn spotify_id(v: &str) -> Option<&str> {
    let id = if let Some(id) = v.strip_prefix("spotify:track:") {
        id
    } else if let Some(tail) = v.strip_prefix("https://open.spotify.com/track/") {
        tail.split('?').next()?
    } else {
        v
    };
    SPOTIFY.is_match(id).then_some(id)
}
fn youtube_id(v: &str) -> Option<&str> {
    if YOUTUBE.is_match(v) {
        return Some(v);
    }
    let url = reqwest::Url::parse(v).ok()?;
    if !v.starts_with("https://") || !url.username().is_empty() || url.password().is_some() {
        return None;
    }
    let after_scheme = v.strip_prefix("https://")?;
    let authority = after_scheme.split(['/', '?', '#']).next()?;
    if authority.contains('@') {
        return None;
    }
    let tail = &after_scheme[authority.len()..];
    let path = tail.split(['?', '#']).next()?;
    let id = match url.host_str()? {
        "youtu.be" => path.strip_prefix('/')?,
        "www.youtube.com" | "youtube.com" | "music.youtube.com" | "m.youtube.com"
            if path == "/watch" =>
        {
            tail.split('#')
                .next()?
                .split_once('?')?
                .1
                .split('&')
                .find_map(|p| p.strip_prefix("v="))?
        }
        _ => return None,
    };
    YOUTUBE.is_match(id).then_some(id)
}
fn local_uri(v: &str) -> bool {
    let Some(rest) = v.strip_prefix("content://") else {
        return false;
    };
    let Some((host, _)) = rest.split_once('/') else {
        return false;
    };
    if host.is_empty()
        || !host
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'-')
    {
        return false;
    }
    let Ok(parsed) = reqwest::Url::parse(v) else {
        return false;
    };
    parsed.username().is_empty()
        && parsed.password().is_none()
        && parsed.port().is_none()
        && !parsed.path().is_empty()
        && parsed.host_str() == Some(host)
}
fn same_metadata(song: &Song, title: Option<&str>, artist: &str) -> bool {
    title.is_some_and(|t| t.trim().to_lowercase() == song.title.trim().to_lowercase())
        && artist.trim().to_lowercase() == song.artist.trim().to_lowercase()
}
fn deck(previous: Vec<Vec<String>>, input: &[Song]) -> Vec<usize> {
    let keys: Vec<_> = input.iter().map(Song::identity).collect();
    let by_key: HashMap<_, _> = keys.iter().enumerate().map(|(i, k)| (k, i)).collect();
    let known: HashSet<_> = previous.iter().collect();
    previous
        .iter()
        .filter_map(|k| by_key.get(k).copied())
        .chain(
            keys.iter()
                .enumerate()
                .filter_map(|(i, k)| (!known.contains(k)).then_some(i)),
        )
        .collect()
}

fn safe_name(name: &str) -> bool {
    name.len() <= 255
        && utf16_len(name) > 4
        && !name.starts_with('.')
        && name
            .as_bytes()
            .get(name.len().saturating_sub(4)..)
            .is_some_and(|b| b.eq_ignore_ascii_case(b".lrc"))
        && !name.chars().any(|c| c < ' ' || c == '/' || c == '\\')
}
fn safe_color(name: &str) -> bool {
    utf16_len(name) <= 32
        && (HEX_COLOR.is_match(name)
            || matches!(
                name.to_ascii_lowercase().as_str(),
                "black"
                    | "darkgray"
                    | "gray"
                    | "lightgray"
                    | "white"
                    | "red"
                    | "green"
                    | "blue"
                    | "yellow"
                    | "cyan"
                    | "magenta"
                    | "aqua"
                    | "fuchsia"
                    | "darkgrey"
                    | "grey"
                    | "lightgrey"
                    | "lime"
                    | "maroon"
                    | "navy"
                    | "olive"
                    | "purple"
                    | "silver"
                    | "teal"
            ))
}
fn allowed_preset(v: &str) -> bool {
    matches!(
        v,
        "wallpaper"
            | "classic"
            | "ocean"
            | "forest"
            | "lavender"
            | "gradient"
            | "chrome"
            | "ink"
            | "system_os"
            | "liquid_glass"
            | "workflows"
    )
}
fn bounded_list(text: &str, max_len: usize, count: usize, valid: impl Fn(&str) -> bool) -> bool {
    utf16_len(text) <= max_len
        && (text.is_empty() || (text.split('|').count() <= count && text.split('|').all(valid)))
}
fn prefs(v: &Value) -> Result<Map<String, Value>> {
    let mut out = Map::new();
    for (key, val) in v.as_object().ok_or(INVALID_BACKUP)? {
        let range = |min, max| val.as_i64().is_some_and(|i| (min..=max).contains(&i));
        let test = |pred: fn(&str) -> bool| val.as_str().is_some_and(pred);
        let valid = match key.as_str() {
            "enabled" | "whiteLogo" | "coverColors" | "alignLeft" | "showArt" | "showTitle"
            | "lyricsOnly" | "showProgress" | "showControls" | "hideWhenPaused"
            | "hideNoLyrics" | "lockPos" | "saveHistory" | "autoUpdate" => val.is_boolean(),
            "refreshRateHz" => matches!(val.as_i64(), Some(0 | 60 | 90 | 120 | 144)),
            "bgOpacity" => range(20, 100),
            "textScale" => range(70, 140),
            "visibleLines" => matches!(val.as_i64(), Some(1 | 3 | 5)),
            "radius" => range(0, 40),
            "widthPct" => range(60, 100),
            "posX" => range(-200, 200),
            "posY" => range(-1, 10_000),
            "historyView" => range(0, 2),
            "preferredPlayer" => test(choice),
            "addedPlayerPackages" => test(|t| bounded_list(t, 5850, 30, added)),
            "preferredPlayers" => test(|t| bounded_list(t, 7040, 35, choice)),
            "appAppearance" => test(|t| {
                matches!(
                    t,
                    "classic"
                        | "botanical"
                        | "chrome"
                        | "ink"
                        | "future"
                        | "glass"
                        | "workflows"
                        | "wallpaper"
                        | "ceramic"
                )
            }),
            "appAccent" | "appThemePreset" => test(allowed_preset),
            "appMode" => test(|t| matches!(t, "system" | "light" | "dark")),
            "appBackdrop" => test(|t| matches!(t, "solid" | "transparent" | "blur" | "photo")),
            "appGlassBackdrop" => {
                test(|t| matches!(t, "" | "solid" | "transparent" | "blur" | "photo"))
            }
            "bg" => test(safe_color),
            "line" => test(|t| t.is_empty() || safe_color(t)),
            _ => continue,
        };
        if !valid {
            return Err(INVALID_BACKUP);
        }
        out.insert(key.clone(), val.clone());
    }
    if let Some(v) = out.remove("appThemePreset") {
        out.insert("appAccent".into(), v);
    }
    Ok(out)
}
fn backup(v: &Value) -> Result<Value> {
    // org.json's optInt historically accepted the string "1" as well.
    if s(v, "format") != "lyrics-widget-android"
        || !(v["version"].as_i64() == Some(1) || v["version"].as_str() == Some("1"))
    {
        return Err("This is not a supported Lyrics Widget backup.");
    }
    let settings = prefs(&v["settings"])?;
    let speeds = v["speeds"].as_object().ok_or(INVALID_BACKUP)?;
    if speeds.len() > 20_000
        || speeds.iter().any(|(key, v)| {
            key.is_empty()
                || utf16_len(key) > 3000
                || !v.as_i64().is_some_and(|i| (50..=200).contains(&i))
        })
    {
        return Err(INVALID_BACKUP);
    }
    if !v["songs"].as_array().is_some_and(|a| a.len() <= 50) {
        return Err(INVALID_BACKUP);
    }
    let lyrics = v["lyrics"].as_object().ok_or(INVALID_BACKUP)?;
    if lyrics.len() > 3000 {
        return Err(INVALID_BACKUP);
    }
    for (key, v) in lyrics {
        if !safe_name(key) {
            return Err("Invalid lyric filename in backup.");
        }
        if !v.as_str().is_some_and(|t| t.len() <= MAX_LRC) {
            return Err(INVALID_BACKUP);
        }
    }
    // Only return normalized settings. Kotlin keeps the already parsed large lyrics/songs maps
    // and the OS's document/AtomicFile I/O, avoiding a second copy of the full payload over JNI.
    Ok(Value::Object(settings))
}
fn history_rows(v: &Value) -> Result<Value> {
    let rows = v["songs"].as_array().ok_or(INVALID)?;
    if rows.len() > 50 {
        return Err(INVALID);
    }
    let now = v["now"].as_i64().ok_or(INVALID)?.max(0);
    Ok(Value::Array(rows.iter().map(|row| {
        let row = row.as_object().ok_or(INVALID)?;
        let valid = |field: &str, max: usize| {
            let value = row.get(field).filter(|v| !v.is_null()).map(|v| {
                v.as_str().map(str::to_owned).unwrap_or_else(|| v.to_string())
            }).unwrap_or_default();
            (utf16_len(&value) <= max).then_some(value).ok_or(INVALID)
        };
        let title = valid("title", 512)?;
        if blank(&title) { return Err(INVALID); }
        let played = row.get("playedAt").and_then(|v| {
            v.as_i64().or_else(|| v.as_str().and_then(|s| s.parse().ok()))
        }).ok_or(INVALID)?.clamp(0, now);
        Ok(json!({"title":title,"artist":valid("artist",512)?,"album":valid("album",512)?,
            "player":valid("player",512)?,"mediaId":valid("mediaId",512)?,"mediaUri":valid("mediaUri",512)?,
            "playedAt":played,"cover":valid("cover",220000)?}))
    }).collect::<Result<Vec<_>>>()?))
}

fn observe_history(v: &Value) -> Result<Value> {
    let observed = song(&v["song"])?;
    let key = catalog_key(&observed, &track_label(&observed));
    let hidden = !v["hidden"].is_null() && strings(&v["hidden"])? == key;
    if hidden {
        return Ok(json!({"hidden": true}));
    }
    let last = if v["last"].is_null() {
        None
    } else {
        Some(song(&v["last"])?)
    };
    let same = last
        .as_ref()
        .is_some_and(|last| observed.identity() == last.identity());
    let art_present = v["artPresent"].as_bool().unwrap_or(false);
    let same_art = v["sameArt"].as_bool().unwrap_or(false);
    let uri = v["uri"].as_str();
    let same_uri = uri == v["lastUri"].as_str();
    let unchanged =
        same && last.as_ref().is_some_and(|last| {
            observed.media_id == last.media_id
                && observed.album == last.album
                && observed.media_uri == last.media_uri
        }) && (!art_present || same_art)
            && (uri.is_none() || same_uri);
    Ok(
        json!({"hidden": false, "unchanged": unchanged, "same": same,
        "artChanged": art_present && (!same || !same_art), "uriChanged": uri.is_some() && (!same || !same_uri),
        "catalogId": display_id(&key)}),
    )
}

const SPOTIFY_APP: &str = "com.spotify.music";
const YT_MUSIC_APP: &str = "com.google.android.apps.youtube.music";
const Y_MUSIC_APPS: [&str; 3] = [
    "io.ymusic.android",
    "com.kapp.youtube.final",
    "io.ymusic.android.debug",
];

fn streaming_package(pkg: &str) -> bool {
    matches!(pkg, SPOTIFY_APP | YT_MUSIC_APP) || Y_MUSIC_APPS.contains(&pkg)
}
fn preferred_packages(v: &Value) -> Result<Value> {
    let preferred = strings(&v["preferred"])?;
    let added: HashSet<_> = strings(&v["added"])?.into_iter().collect();
    let originals = strings(&v["players"])?;
    let mut seen = HashSet::new();
    let mut output = Vec::new();
    for key in if preferred.is_empty() {
        vec!["original".to_owned()]
    } else {
        preferred
    } {
        let candidates: Vec<&str> = match key.as_str() {
            "original" => originals
                .iter()
                .map(String::as_str)
                .filter(|p| p.len() <= 255 && PACKAGE.is_match(p))
                .collect(),
            "spotify" => vec![SPOTIFY_APP],
            "youtube" => vec![YT_MUSIC_APP],
            "ymusic" => Y_MUSIC_APPS.to_vec(),
            custom => custom
                .strip_prefix("custom:")
                .filter(|p| added.contains(*p) && p.len() <= 255 && PACKAGE.is_match(p))
                .into_iter()
                .collect(),
        };
        for package in candidates {
            if seen.insert(package.to_owned()) {
                output.push(package.to_owned());
            }
        }
    }
    Ok(json!(output))
}
fn session_choice(v: &Value) -> Result<Value> {
    let preferred = strings(&v["preferred"])?;
    let installed: HashSet<_> = strings(&v["installed"])?.into_iter().collect();
    let sessions = v["sessions"].as_array().ok_or(INVALID)?;
    let best = preferred.iter().find_map(|pkg| {
        sessions
            .iter()
            .enumerate()
            .filter(|(_, r)| s(r, "pkg") == pkg && r["usable"] == true)
            .rev()
            .max_by_key(|(_, r)| {
                if r["same"] == true {
                    2
                } else if r["playing"] == true {
                    1
                } else {
                    0
                }
            })
            .map(|(i, _)| (i, pkg))
    });
    let target = best
        .map(|(_, pkg)| pkg)
        .or_else(|| preferred.iter().find(|pkg| installed.contains(*pkg)))
        .or_else(|| preferred.first());
    Ok(json!({"session": best.map(|(i,_)|i), "target": target}))
}
static ROUTES: LazyLock<std::sync::Mutex<HashMap<String, String>>> =
    LazyLock::new(|| std::sync::Mutex::new(HashMap::new()));
fn route_plan(v: &Value) -> Value {
    let pkg = s(v, "pkg");
    let same = v["same"] == true;
    let mut routes = vec![];
    if same && v["playing"] == true {
        return json!({"alreadyPlaying":true,"routes":routes});
    }
    if same && v["canResume"] == true {
        routes.push("RESUME");
    }
    if !same && v["hasQueue"] == true {
        routes.push("QUEUE");
    }
    let last = ROUTES.lock().ok().and_then(|map| map.get(pkg).cloned());
    let mut tail = vec![];
    if v["hasId"] == true {
        tail.push("ID");
    }
    if v["hasUri"] == true {
        tail.push("URI");
    }
    if !same && streaming_package(pkg) && v["canSearch"] == true {
        tail.push("SEARCH");
    }
    tail.sort_by_key(|&route| Some(route) != last.as_deref());
    routes.extend(tail);
    json!({"alreadyPlaying":false,"routes":routes})
}
fn remember_route(v: &Value) {
    let pkg = s(v, "pkg");
    let route = s(v, "route");
    if pkg.len() <= 255 && PACKAGE.is_match(pkg) && matches!(route, "ID" | "URI" | "SEARCH") {
        if let Ok(mut map) = ROUTES.lock() {
            if map.len() >= 256 && !map.contains_key(pkg) {
                map.clear();
            }
            map.insert(pkg.to_owned(), route.to_owned());
        }
    }
}
fn playback_verify(v: &Value) -> Value {
    if v["same"] != true {
        return json!({"matched": false});
    }
    if v["playing"] == true {
        remember_route(v);
        return json!({"matched":true,"complete":true});
    }
    json!({"matched":true,"complete":false,
        "resume":v["paused"] == true && s(v,"route") == "QUEUE" && v["canResume"] == true && v["alreadyResumed"] != true,
        "grace":if v["graceSet"] == true { 0 } else { 4000 } })
}
fn player_uri(song: &Song, target: &str) -> Option<String> {
    let options = [&song.media_uri, &song.media_id];
    if target == SPOTIFY_APP {
        options
            .into_iter()
            .find_map(|s| spotify_id(s))
            .map(|id| format!("spotify:track:{id}"))
    } else if target == YT_MUSIC_APP || Y_MUSIC_APPS.contains(&target) {
        options
            .into_iter()
            .find_map(|s| youtube_id(s))
            .map(|id| format!("https://www.youtube.com/watch?v={id}"))
    } else if target == song.player {
        options.into_iter().find(|s| local_uri(s)).cloned()
    } else {
        None
    }
}
fn cold_plan(v: &Value) -> Result<Value> {
    let target = s(v, "target");
    let query = s(v, "query");
    let mut uri = if v["song"].is_null() {
        None
    } else {
        player_uri(&song(&v["song"])?, target)
    };
    if uri.is_none() && (target == YT_MUSIC_APP || Y_MUSIC_APPS.contains(&target)) {
        uri = songs(&v["variants"])?
            .iter()
            .filter(|song| {
                song.player == YT_MUSIC_APP || Y_MUSIC_APPS.contains(&song.player.as_str())
            })
            .find_map(|song| player_uri(song, target));
    }
    let search_url = if target == SPOTIFY_APP {
        let mut url =
            reqwest::Url::parse("https://open.spotify.com/search").map_err(|_| INVALID)?;
        url.path_segments_mut().map_err(|_| INVALID)?.push(query);
        Some(url)
    } else if target == YT_MUSIC_APP || Y_MUSIC_APPS.contains(&target) {
        let (base, key) = if target == YT_MUSIC_APP {
            ("https://music.youtube.com/search", "q")
        } else {
            ("https://www.youtube.com/results", "search_query")
        };
        let mut url = reqwest::Url::parse(base).map_err(|_| INVALID)?;
        url.query_pairs_mut().append_pair(key, query);
        Some(url)
    } else {
        None
    };
    let mut routes = Vec::new();
    if uri.is_some() {
        routes.push("exact");
    }
    if streaming_package(target) {
        routes.extend(["play_search", "search"]);
    }
    if search_url.is_some() {
        routes.push("results");
    }
    routes.push("launcher");
    Ok(
        json!({"uri":uri,"searchUrl":search_url.map(|v|v.to_string()),"routes":routes,
        "audioType":!streaming_package(target)}),
    )
}

fn dispatch(v: &Value) -> Result<Value> {
    Ok(match s(v, "op") {
        "catalog" => catalog(&songs(&v["songs"])?),
        "catalogKey" => {
            let song = song(&v["song"])?;
            json!(catalog_key(&song, &track_label(&song)))
        }
        "catalogKeyId" => {
            let song = song(&v["song"])?;
            json!(display_id(&catalog_key(&song, &track_label(&song))))
        }
        "exclude" => {
            let ids: HashSet<_> = strings(&v["ids"])?.into_iter().collect();
            json!(songs(&v["songs"])?
                .iter()
                .enumerate()
                .filter_map(
                    |(i, s)| (!ids.contains(&display_id(&catalog_key(s, &track_label(s)))))
                        .then_some(i)
                )
                .collect::<Vec<_>>())
        }
        "merge" => merge(&songs(&v["songs"])?),
        "search" => json!(search(&songs(&v["songs"])?, s(v, "query"))),
        "artTitle" => json!(artwork_title(s(v, "value"))),
        "forPlayer" => json!(songs(&v["songs"])?
            .iter()
            .enumerate()
            .filter(|(_, x)| x.player == s(v, "value"))
            .rev()
            .max_by_key(|(_, x)| (!blank(&x.media_id) || !blank(&x.media_uri), x.played_at))
            .map(|(i, _)| i)),
        "spotify" => json!(spotify_id(s(v, "value"))),
        "youtube" => json!(youtube_id(s(v, "value"))),
        "sameMetadata" => json!(same_metadata(
            &song(&v["song"])?,
            v["title"].as_str(),
            s(v, "artist")
        )),
        "replayMatches" => {
            let song = song(&v["song"])?;
            let id = s(v, "id");
            json!(
                if s(v, "player") == song.player && !blank(&song.media_id) && !blank(id) {
                    id == song.media_id
                } else {
                    same_metadata(&song, v["title"].as_str(), s(v, "artist"))
                }
            )
        }
        "deck" => json!(deck(
            serde_json::from_value(v["previous"].clone()).map_err(|_| INVALID)?,
            &songs(&v["songs"])?
        )),
        "musicPackage" => {
            let t = s(v, "value");
            json!(t.len() <= 255 && PACKAGE.is_match(t))
        }
        "localReplay" => {
            let song = song(&v["song"])?;
            json!(if song.player == s(v, "target") {
                [song.media_uri, song.media_id]
                    .into_iter()
                    .find(|s| local_uri(s))
            } else {
                None
            })
        }
        "addedPlayer" => json!(added(s(v, "value"))),
        "playerChoice" => json!(choice(s(v, "value"))),
        "parsePlayers" => json!(parse_choices(s(v, "value"))),
        "togglePlayer" => {
            let mut current = strings(&v["current"])?;
            let key = s(v, "key");
            if choice(key) {
                if current.iter().any(|x| x == key) {
                    current.retain(|x| x != key);
                } else {
                    current.truncate(34);
                    current.insert(0, key.to_owned());
                }
            }
            json!(current)
        }
        "backupName" => json!(safe_name(s(v, "value"))),
        "backupPrefs" => Value::Object(prefs(&v["settings"])?),
        "backup" => backup(&v["payload"])?,
        "backupEncode" => {
            let payload = json!({"format":"lyrics-widget-android","version":1,
                "settings":v["settings"],"speeds":v["speeds"],"songs":v["songs"],"lyrics":v["lyrics"]});
            backup(&payload)?;
            let encoded = payload.to_string();
            if encoded.len() > MAX_BACKUP {
                return Err("The backup is too large.");
            }
            json!(encoded)
        }

        "historyRows" => history_rows(v)?,
        "observeHistory" => observe_history(v)?,
        "availablePlayers" => {
            let mut seen = HashSet::new();
            json!(strings(&v["players"])?
                .into_iter()
                .filter(|pkg| pkg != s(v, "self")
                    && pkg.len() <= 255
                    && PACKAGE.is_match(pkg)
                    && !streaming_package(pkg)
                    && seen.insert(pkg.clone()))
                .collect::<Vec<_>>())
        }
        "preferredPackages" => preferred_packages(v)?,
        "sessionChoice" => session_choice(v)?,
        "routePlan" => route_plan(v),
        "playbackVerify" => playback_verify(v),
        "playerUri" => json!(player_uri(&song(&v["song"])?, s(v, "target"))),
        "coldPlan" => cold_plan(v)?,
        "coverKey" => json!(artwork::cache_name(
            &song(&v["song"])?,
            v["embedded"] == true
        )),
        "linkedStart" => json!(
            if v["hasPlayer"] == true && s(v, "requested") == s(v, "current") {
                if v["ready"] == true && v["playing"] != true {
                    "resume"
                } else {
                    "unchanged"
                }
            } else {
                "load"
            }
        ),
        "linkedSeek" => {
            let position = v["position"].as_i64().ok_or(INVALID)?.max(0);
            let duration = v["duration"].as_i64().ok_or(INVALID)?;
            json!(if duration >= 0 {
                position.min(duration)
            } else {
                position
            })
        }
        "releaseCheck" => json!(runtime()?.block_on(updates::check(s(v, "value")))?),
        "releaseVersion" => json!(updates::version(s(v, "value"))),
        "releaseTags" => json!(updates::feed_tags(s(v, "value"))?),
        "releaseNewer" => {
            let tags = strings(&v["tags"])?;
            json!(updates::newer(
                tags.iter().map(String::as_str),
                s(v, "value")
            )?)
        }
        "shouldCheckRelease" => {
            let now = v["now"].as_i64().ok_or(INVALID)?;
            let last = v["last"].as_i64().ok_or(INVALID)?;
            json!(v["manual"] == true || !(0..86_400_000).contains(&now.saturating_sub(last)))
        }

        _ => return Err(INVALID),
    })
}

fn call(input: &str, backup_only: bool) -> String {
    let limit = MAX_BACKUP + if backup_only { 0 } else { 4096 };
    let outcome = if input.len() > limit {
        Err("The selected file is too large.")
    } else {
        serde_json::from_str(input)
            .map_err(|_| if backup_only { INVALID_BACKUP } else { INVALID })
            .and_then(|v| {
                if backup_only {
                    backup(&v)
                } else {
                    dispatch(&v)
                }
            })
    };
    match outcome {
        Ok(value) => json!({"value":value}).to_string(),
        Err(e) => json!({"error":e}).to_string(),
    }
}

#[cfg(any(target_os = "android", feature = "jvm-test"))]
mod jvm {
    use jni::{
        objects::{JObject, JString},
        sys::{jboolean, jstring},
        JNIEnv,
    };

    #[no_mangle]
    pub extern "system" fn Java_com_lyricswidget_app_AndroidDomain_callNative(
        mut env: JNIEnv,
        _this: JObject,
        input: JString,
        backup_only: jboolean,
    ) -> jstring {
        let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let text: String = env.get_string(&input).ok()?.into();
            let value = super::call(&text, backup_only != 0);
            env.new_string(value).ok().map(JString::into_raw)
        }));
        outcome.ok().flatten().unwrap_or(std::ptr::null_mut())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn item(title: &str, artist: &str, player: &str, id: &str, played: i64, cover: bool) -> Value {
        json!({"title":title,"artist":artist,"album":"","player":player,"mediaId":id,"playedAt":played,"hasCover":cover})
    }
    #[test]
    fn remote_cover_operations_are_no_longer_supported() {
        for op in ["coverReleases", "coverAlbum", "coverImage"] {
            let request = json!({"op": op, "song": {"title": "Synthetic", "artist": "Example"}});
            assert!(call(&request.to_string(), false).contains("error"));
        }
    }

    #[test]
    fn catalog_prefers_clean_title_and_keeps_cover_and_variant_order() {
        let payload = json!({"op":"catalog","songs":[item("Lyra – Song (Official Video)","YouTube Music","yt","a",8,false),
            item("Song","Lyra","spot","b",3,true), item("Song","Not Lyra","spot","c",6,false)]});
        let actual = dispatch(&payload).unwrap();
        assert_eq!(
            actual[0],
            json!({"title":"Song","artist":"Lyra","catalogId":"4:song4:lyra","variants":[0,1],"cover":1})
        );
        assert_eq!(actual[1]["variants"], json!([2]));
    }
    #[test]
    fn merge_preserves_older_art_and_uri_only_for_same_recording() {
        let mut older = item("Song", "Lyra", "spot", "different", 2, true);
        older["mediaUri"] = json!("content://lyrics/42");
        let payload =
            json!({"op":"merge","songs":[item("Song","Lyra","spot","current",3,false),older]});
        assert_eq!(dispatch(&payload).unwrap(), json!([[0, 1, null]]));
    }
    #[test]
    fn unknown_artist_survives_separate_players_and_utf16_id_remains_stable() {
        let payload = json!({"op":"catalog","songs":[item("Song","","p","🎵",2,false), item("Song","","q","🎵",1,false)]});
        let actual = dispatch(&payload).unwrap();
        assert_eq!(actual[0]["catalogId"], "4:song1:p2:🎵");
        assert_eq!(actual[1]["catalogId"], "4:song1:q2:🎵");
    }
    #[test]
    fn rejects_misdirected_replay_uri_and_disguised_youtube_hosts() {
        assert_eq!(
            youtube_id("https://music.youtube.com/watch?list=x&v=abcdef012_-"),
            Some("abcdef012_-")
        );
        assert!(youtube_id("https://youtube.com@evil.example/watch?v=abcdef012_-").is_none());
        assert!(youtube_id("https://@youtube.com/watch?v=abcdef012_-").is_none());
        assert!(youtube_id("https://youtube.com/watch?v=%61bcdef012_-").is_none());
        assert!(local_uri("content://com.player.library/audio/11"));
        assert!(!local_uri("content://me@com.player.library/audio/11"));
        assert!(!local_uri("content://com.player.library:42/audio/11"));
        assert!(!local_uri("file:///audio/11"));
    }
    #[test]
    fn player_pref_and_verified_transport_route() {
        let pkg = "com.example.partyplayer";
        let planned = preferred_packages(
            &json!({"preferred":["original","ymusic","custom:com.example.partyplayer","spotify"],
            "added":[pkg],"players":[pkg,"not-a-package",pkg]}),
        )
        .unwrap();
        assert_eq!(
            planned,
            json!([
                pkg,
                "io.ymusic.android",
                "com.kapp.youtube.final",
                "io.ymusic.android.debug",
                "com.spotify.music"
            ])
        );
        let choice = session_choice(
            &json!({"preferred":[pkg,"com.spotify.music"], "installed":[pkg], "sessions":[
            {"pkg":"com.spotify.music","usable":true,"same":true},
            {"pkg":pkg,"usable":true,"playing":true}, {"pkg":pkg,"usable":true,"same":true}]}),
        )
        .unwrap();
        assert_eq!(choice, json!({"session":2,"target":pkg}));
        let resume = playback_verify(
            &json!({"pkg":pkg,"same":true,"route":"QUEUE","paused":true,"canResume":true}),
        );
        assert_eq!(
            resume,
            json!({"matched":true,"complete":false,"resume":true,"grace":4000})
        );
        assert_eq!(
            playback_verify(&json!({"pkg":pkg,"same":true,"route":"URI","playing":true})),
            json!({"matched":true,"complete":true})
        );
        assert_eq!(
            route_plan(
                &json!({"pkg":pkg,"hasQueue":true,"hasId":true,"hasUri":true,"canSearch":true})
            ),
            json!({"alreadyPlaying":false,"routes":["QUEUE","URI","ID"]})
        );
    }

    #[test]
    fn backup_keeps_legacy_alias_blocks_traversal_and_rejects_invalid_types() {
        let v = json!({"format":"lyrics-widget-android","version":1,"settings":{"appAccent":"lavender","appThemePreset":"chrome",
            "appAppearance":"glass","preferredPlayer":"spotify","line":"","futureKey":true},"speeds":{},"songs":[],"lyrics":{"track.lrc":"ok"}});
        assert_eq!(
            backup(&v).unwrap(),
            json!({"appAccent":"chrome","appAppearance":"glass","preferredPlayer":"spotify","line":""})
        );
        let mut glass = v.clone();
        glass["settings"]["appGlassBackdrop"] = json!("");
        assert_eq!(backup(&glass).unwrap()["appGlassBackdrop"], json!(""));
        glass["settings"]["appGlassBackdrop"] = json!("transparent");
        assert_eq!(backup(&glass).unwrap()["appGlassBackdrop"], json!("transparent"));
        glass["settings"]["appGlassBackdrop"] = json!("not a mode");
        assert!(backup(&glass).is_err());
        let mut bad = v.clone();
        bad["lyrics"] = json!({"../track.lrc":"unsafe"});
        assert_eq!(backup(&bad), Err("Invalid lyric filename in backup."));
        let mut bad = v;
        bad["settings"]["refreshRateHz"] = json!(60.0);
        assert!(backup(&bad).is_err());
        assert!(call(
            r#"{"op":"artTitle","value":"Song (Official Video).mp3"}"#,
            false
        )
        .contains("Song"));
        assert!(call(r#"{"op":"backupPrefs","settings":{}}"#, true).contains("error"));
    }
}
