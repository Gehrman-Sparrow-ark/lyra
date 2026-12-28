//! Windows domain state. Qt consumes a JSON view and sends user intents only.
#[cfg(windows)]
use crate::platform_windows::{self, MediaSample};
use crate::{
    search::{self, Candidate, Request, SearchResult},
    timing::{self, Clock},
};
use serde_json::{json, Map, Value};
use std::{
    collections::HashMap,
    fs,
    path::{Path, PathBuf},
    time::{Duration, Instant},
};
#[cfg(any(windows, feature = "desktop-test"))]
use std::{
    ffi::{c_char, CStr, CString},
    panic::{catch_unwind, AssertUnwindSafe},
    sync::{Mutex, OnceLock},
};

const DISPLAY_LEAD: f64 = 0.15;
const LRC_LIMIT: usize = 1024 * 1024;

#[derive(Clone, Debug, Default)]
struct Sample {
    player: String,
    title: String,
    artist: String,
    album: String,
    position: Option<f64>,
    duration: f64,
    playing: bool,
    rate: f64,
    stamp_ms: Option<u64>,
    sampled_ms: u64,
}
#[cfg(windows)]
impl From<MediaSample> for Sample {
    fn from(s: MediaSample) -> Self {
        Self {
            player: s.player,
            title: s.title,
            artist: s.artist,
            album: s.album,
            position: s.position,
            duration: s.duration,
            playing: s.playing,
            rate: s.rate,
            stamp_ms: s.stamp_ms,
            sampled_ms: s.sampled_ms,
        }
    }
}

#[derive(Default)]
struct PlayerClock {
    clock: Clock,
    known: bool,
    raw: Option<f64>,
    stamp: Option<u64>,
    playing: bool,
    rate: f64,
}
impl PlayerClock {
    fn update(&mut self, s: &Sample, now: f64, new_track: bool) {
        let rate = timing::rate_or_one(s.rate);
        let previous = self.clock.position(now);
        let raw = s.position.filter(|p| p.is_finite() && *p >= 0.0);
        let stamp = s.stamp_ms.filter(|t| *t > 0 && *t <= s.sampled_ms);
        let changed = self.raw != raw || stamp != self.stamp;
        if let Some(p) = raw {
            let stamp_regressed = stamp.zip(self.stamp).is_some_and(|(a, b)| a < b);
            if new_track || !self.known || (changed && !stamp_regressed) {
                // Windows gives the position as of the timestamp even when it
                // repeats that same sample across many polls. Use its age at read
                // once, then a monotonic clock. Ignore unstable wall-clock ages.
                let age_ms = stamp.map_or(0, |t| s.sampled_ms.saturating_sub(t));
                let elapsed = if s.playing && age_ms <= 15_000 {
                    age_ms as f64 / 1000.0
                } else {
                    0.0
                };
                let position = clamp_position(p + elapsed * rate, s.duration);
                if new_track || !self.known || self.playing != s.playing || self.rate != rate {
                    self.clock.anchor(position, now, s.playing, rate);
                } else {
                    self.clock.reconcile(position, now, s.playing, rate, 0.16);
                }
                self.raw = raw;
                self.stamp = stamp;
            } else if self.playing != s.playing || self.rate != rate {
                // Some players publish a status before their next timeline;
                // freeze/resume where we are, never snap to a stale position.
                self.clock.anchor(previous, now, s.playing, rate);
            }
        } else {
            self.clock
                .anchor(if new_track { 0.0 } else { previous }, now, false, rate);
            if new_track {
                self.raw = None;
                self.stamp = None;
            }
        }
        self.known = raw.is_some();
        self.playing = s.playing;
        self.rate = rate;
    }
    fn position(&self, now: f64, length: f64) -> f64 {
        clamp_position(self.clock.position(now), length)
    }
}
fn positive(v: f64) -> f64 {
    if v.is_finite() && v > 0.0 {
        v
    } else {
        0.0
    }
}
fn clamp_position(v: f64, length: f64) -> f64 {
    if length > 0.0 {
        v.clamp(0.0, length)
    } else {
        v.max(0.0)
    }
}
fn match_label(reference: f64, player: f64) -> String {
    if positive(reference) == 0.0 || positive(player) == 0.0 {
        "Time match: N/A".into()
    } else {
        format!(
            "Time match: {}%",
            (100.0 * reference.min(player) / reference.max(player)) as u32
        )
    }
}
fn candidate_duration(c: &Candidate) -> f64 {
    let tag = search::tagged_duration(&c.lrc);
    if tag > 0.0 {
        tag
    } else {
        positive(c.duration)
    }
}
fn default_style() -> Value {
    json!({"bg":"","line":"","alpha":0.85,"scale":1.0,"w":760.0,"h":150.0})
}
fn read_json(path: &Path) -> Value {
    fs::read(path)
        .ok()
        .filter(|s| s.len() <= LRC_LIMIT)
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or(Value::Null)
}
fn atomic_write(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    let parent = path.parent().ok_or(std::io::ErrorKind::InvalidInput)?;
    fs::create_dir_all(parent)?;
    let mut tmp = tempfile::NamedTempFile::new_in(parent)?;
    use std::io::Write;
    tmp.write_all(bytes)?;
    tmp.as_file().sync_all()?;
    tmp.persist(path).map_err(|e| e.error)?;
    Ok(())
}
fn log_err(dir: &Path, message: &str) {
    use std::io::Write;
    if let Ok(mut f) = fs::OpenOptions::new()
        .append(true)
        .create(true)
        .open(dir.join("lyrics-widget.log"))
    {
        let _ = writeln!(f, "{message}");
    }
}
fn file_title(artist: &str, title: &str) -> String {
    let raw = if artist.is_empty() {
        title.to_owned()
    } else {
        format!("{artist} - {title}")
    };
    let mut safe = raw
        .chars()
        .map(|c| {
            if c.is_control() || r#"\/:*?"<>|"#.contains(c) {
                ' '
            } else {
                c
            }
        })
        .collect::<String>()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ");
    safe = safe.trim_matches([' ', '.']).to_owned();
    while safe.len() > 200 {
        safe.pop();
    }
    safe = safe.trim_end_matches([' ', '.']).to_owned();
    let base = safe.split('.').next().unwrap_or("").to_ascii_uppercase();
    if base.is_empty() {
        safe = "untitled".into();
    }
    if matches!(base.as_str(), "CON" | "PRN" | "AUX" | "NUL")
        || ((base.starts_with("COM") || base.starts_with("LPT"))
            && base.chars().count() == 4
            && base
                .chars()
                .last()
                .is_some_and(|v| "123456789¹²³".contains(v)))
    {
        safe.insert(0, '_');
    }
    format!("{safe}.lrc")
}

struct Job {
    generation: u64,
    local: bool,
    speed: u32,
    request: Request,
}

struct State {
    state_dir: PathBuf,
    lyrics_dir: PathBuf,
    started: Instant,
    shown: bool,
    player: Option<Sample>,
    clock: PlayerClock,
    length: f64,
    status: String,
    lines: Vec<(f64, String)>,
    idx: i32,
    offset: f64,
    speed: u32,
    speeds: HashMap<String, u32>,
    reference: f64,
    last_line: f64,
    source: String,
    chosen: Option<usize>,
    selected: Option<Candidate>,
    local: Vec<Candidate>,
    online: Vec<Candidate>,
    picker: bool,
    query: String,
    generation: u64,
    local_running: bool,
    online_running: bool,
    online_finished: bool,
    retry: bool,
    palette: Value,
    style: Value,
    save_due: Option<f64>,
    style_due: Option<f64>,
    last_view: Value,
    pending_clock_at: f64,
    lines_dirty: bool,
    candidates_dirty: bool,
    #[cfg(windows)]
    task: Option<tokio::task::AbortHandle>,
}

impl State {
    fn new(state_dir: PathBuf, lyrics_dir: PathBuf, app_dir: &Path) -> Self {
        let _ = fs::create_dir_all(&state_dir);
        let speeds: HashMap<String, u32> =
            serde_json::from_value(read_json(&state_dir.join("lyric-speeds.json")))
                .unwrap_or_default();
        let palette = [state_dir.join("colors.json"), app_dir.join("colors.json")]
            .iter()
            .map(|p| read_json(p))
            .find(Value::is_object)
            .unwrap_or_else(|| json!({}));
        let mut style = default_style();
        if let Some(saved) = read_json(&state_dir.join("style.json")).as_object() {
            for (key, v) in saved {
                if valid_style(key, v) {
                    style[key] = v.clone();
                }
            }
        }
        Self {
            state_dir,
            lyrics_dir,
            started: Instant::now(),
            shown: true,
            player: None,
            clock: PlayerClock::default(),
            length: 0.0,
            status: String::new(),
            lines: Vec::new(),
            idx: -1,
            offset: 0.0,
            speed: 100,
            speeds,
            reference: 0.0,
            last_line: 0.0,
            source: String::new(),
            chosen: None,
            selected: None,
            local: Vec::new(),
            online: Vec::new(),
            picker: false,
            query: String::new(),
            generation: 0,
            local_running: false,
            online_running: false,
            online_finished: false,
            retry: false,
            palette,
            style,
            save_due: None,
            style_due: None,
            last_view: Value::Null,
            pending_clock_at: 0.0,
            lines_dirty: true,
            candidates_dirty: true,
            #[cfg(windows)]
            task: None,
        }
    }

    fn now(&self) -> f64 {
        self.started.elapsed().as_secs_f64()
    }
    fn key(&self) -> String {
        self.player
            .as_ref()
            .map_or_else(String::new, |p| json!([p.artist, p.title]).to_string())
    }
    fn time(&self, now: f64) -> f64 {
        (self.clock.position(now, self.length) + DISPLAY_LEAD) * f64::from(self.speed) / 100.0
    }
    fn tick(&mut self, now: f64) {
        if self.clock.known {
            self.idx = timing::line_index(&self.lines, self.time(now) + self.offset);
        }
        if self.save_due.is_some_and(|t| t <= now) {
            self.flush_lyrics();
        }
        if self.style_due.is_some_and(|t| t <= now) {
            self.flush_style();
        }
    }
    fn has_player(&self) -> bool {
        self.player.is_some()
    }
    fn media(&mut self, sample: Option<Sample>, now: f64) -> Option<Job> {
        let Some(mut next) = sample.filter(|s| !s.title.trim().is_empty()) else {
            if self.player.is_none() {
                return None;
            }
            self.flush_lyrics();
            self.player = None;
            self.length = 0.0;
            self.clock = PlayerClock::default();
            self.local_running = false;
            self.online_running = false;
            self.online_finished = false;
            self.generation = self.generation.wrapping_add(1);
            self.abort_search();
            self.clear_lyrics();
            self.status.clear();
            return None;
        };
        let new_track = self.player.as_ref().is_none_or(|p| {
            p.player != next.player
                || p.title != next.title
                || p.artist != next.artist
                || (!p.album.is_empty() && !next.album.is_empty() && p.album != next.album)
        });
        if new_track {
            self.flush_lyrics();
        }
        if !new_track {
            if next.duration <= 0.0 {
                next.duration = self.length;
            }
            if next.album.is_empty() {
                if let Some(previous) = &self.player {
                    next.album = previous.album.clone();
                }
            }
        }
        if self.length != positive(next.duration) {
            self.candidates_dirty = true;
        }
        // Some players publish the reliable recording duration after title/artist.
        // Re-rank an automatic provisional match without resetting the media clock.
        let recheck_duration = !new_track
            && self.query.is_empty()
            && next.duration > 0.0
            && (self.length == 0.0 || (self.length - next.duration).abs() > 8.0)
            && self.save_due.is_none()
            && self.selected.as_ref().is_none_or(|candidate| {
                let known = candidate_duration(candidate);
                candidate.path.as_os_str().is_empty()
                    && (known == 0.0 || (next.duration - known).abs() > 8.0)
            });
        self.length = positive(next.duration);
        self.clock.update(&next, now, new_track);
        self.player = Some(next);
        if new_track {
            self.picker = false;
            self.begin(String::new(), false, now)
        } else if recheck_duration {
            self.begin(String::new(), false, now)
        } else {
            self.tick(now);
            None
        }
    }

    fn abort_search(&mut self) {
        #[cfg(windows)]
        if let Some(task) = self.task.take() {
            task.abort();
        }
    }
    fn clear_lyrics(&mut self) {
        self.idx = -1;
        self.lines.clear();
        self.offset = 0.0;
        self.reference = 0.0;
        self.last_line = 0.0;
        self.source.clear();
        self.chosen = None;
        self.selected = None;
        self.local.clear();
        self.online.clear();
        self.lines_dirty = true;
        self.candidates_dirty = true;
    }
    fn request(&self) -> Option<Request> {
        let p = self.player.as_ref()?;
        Some(Request {
            title: p.title.clone(),
            artist: p.artist.clone(),
            album: p.album.clone(),
            query: self.query.clone(),
            edited_name: String::new(),
            duration: self.length,
            dir: self.lyrics_dir.clone(),
            cache: self.state_dir.join("provider-cache"),
            force: self.retry,
            android: false,
        })
    }
    fn begin(&mut self, query: String, force: bool, now: f64) -> Option<Job> {
        if !self.has_player() {
            return None;
        }
        self.flush_lyrics();
        self.abort_search();
        let retain = !query.is_empty() && self.selected.is_some();
        if !retain {
            self.clear_lyrics();
        } else {
            self.local.clear();
            self.online.clear();
            self.chosen = None;
            self.candidates_dirty = true;
        }
        self.generation = self.generation.wrapping_add(1);
        self.query = query;
        self.retry = force;
        self.local_running = true;
        self.online_running = false;
        self.online_finished = false;
        self.pending_clock_at = now;
        self.status = "checking local files…".into();
        if !self.query.is_empty() {
            self.picker = true;
        }
        self.speed = self
            .speeds
            .get(&self.key())
            .copied()
            .filter(|p| (50..=200).contains(p))
            .unwrap_or(100);
        Some(Job {
            generation: self.generation,
            local: true,
            speed: self.speed,
            request: self.request()?,
        })
    }
    fn start_online(&mut self) -> Option<Job> {
        if self.local_running || self.online_running || self.online_finished {
            return None;
        }
        let request = self.request()?;
        self.online_running = true;
        if self.lines.is_empty() {
            self.status = "searching online…".into();
        }
        Some(Job {
            generation: self.generation,
            local: false,
            speed: self.speed,
            request,
        })
    }
    fn finished(
        &mut self,
        generation: u64,
        local: bool,
        result: SearchResult,
        now: f64,
    ) -> Option<Job> {
        if generation != self.generation || !self.has_player() {
            return None;
        }
        if local {
            self.local_running = false;
            self.local = result.candidates;
            self.candidates_dirty = true;
            let preferred_local = self.local.iter().position(|c| {
                let duration = candidate_duration(c);
                self.length == 0.0 || duration == 0.0 || (self.length - duration).abs() <= 8.0
            });
            if self.query.is_empty() && preferred_local.is_some_and(|i| self.select(i, false, now))
            {
                return if self.picker || self.retry {
                    self.start_online()
                } else {
                    None
                };
            }
            self.start_online()
        } else {
            self.online_running = false;
            self.online_finished = true;
            self.online = result.candidates;
            self.candidates_dirty = true;
            if self.selected.is_none() && self.query.is_empty() {
                // Keep the provider's final ranked order. An automatic pick
                // is temporary so users can still choose and save another.
                let start = self.local.len();
                (0..self.online.len()).any(|i| self.select(start + i, false, now));
            }
            if self.selected.is_none() {
                self.status = if self.local.is_empty() && self.online.is_empty() {
                    if result.net_errors > 0 {
                        "no lyrics matched; some source requests failed, press ↻ to retry".into()
                    } else {
                        "no lyrics found, press ↻ to retry".into()
                    }
                } else {
                    format!(
                        "{} possible matches, ☰ to choose",
                        self.candidate_count()
                    )
                };
            } else {
                self.status.clear();
            }
            None
        }
    }
    fn candidate_count(&self) -> usize {
        let total = self.local.len() + self.online.len();
        if self.query.is_empty() { total.min(search::AUTO_PICKER_LIMIT) } else { total }
    }
    fn select(&mut self, index: usize, save: bool, now: f64) -> bool {
        let Some(c) = self.local.iter().chain(&self.online).nth(index).cloned() else {
            return false;
        };
        let (lines, off) = search::parse_lrc(&c.lrc);
        if !lines.iter().any(|(_, line)| !line.is_empty()) {
            self.status = "that file has no timestamps".into();
            return false;
        }
        self.flush_lyrics();
        self.chosen = Some(index);
        self.reference = candidate_duration(&c);
        self.last_line = lines
            .iter()
            .rev()
            .find(|(_, l)| !l.is_empty())
            .map_or(0.0, |(t, _)| *t);
        self.source = if c.source == "local" {
            "Local".into()
        } else {
            c.source.clone()
        };
        self.lines = lines;
        self.lines_dirty = true;
        self.offset = off as f64 / 1000.0;
        self.selected = Some(c);
        self.idx = -1;
        self.status.clear();
        self.tick(now);
        if save {
            self.save_due = Some(now);
            self.flush_lyrics();
        }
        true
    }
    fn flush_lyrics(&mut self) {
        if self.save_due.take().is_none() {
            return;
        }
        let (Some(c), Some(p)) = (&mut self.selected, &self.player) else {
            return;
        };
        let base = &self.lyrics_dir;
        let inside = base
            .canonicalize()
            .ok()
            .zip(c.path.canonicalize().ok())
            .filter(|(root, path)| {
                path.starts_with(root)
                    && path != root
                    && path
                        .extension()
                        .and_then(|e| e.to_str())
                        .is_some_and(|e| e.eq_ignore_ascii_case("lrc"))
            });
        let dest = inside
            .map(|(_, path)| path)
            .unwrap_or_else(|| base.join(file_title(&p.artist, &p.title)));
        let mut body = String::new();
        if self.reference > 0.0 && search::tagged_duration(&c.lrc) == 0.0 {
            let ms = (self.reference * 1000.0).round() as u64;
            body.push_str(&format!(
                "[length:{:02}:{:02}.{:03}]\n",
                ms / 60_000,
                ms / 1000 % 60,
                ms % 1000
            ));
        }
        let offset = (self.offset * 1000.0).round() as i64;
        if offset != 0 {
            body.push_str(&format!("[offset:{offset}]\n"));
        }
        for line in c.lrc.trim_start_matches('\u{feff}').lines() {
            if !line
                .trim_start()
                .to_ascii_lowercase()
                .starts_with("[offset:")
            {
                body.push_str(line);
                body.push('\n');
            }
        }
        if body.len() > LRC_LIMIT {
            return;
        }
        match atomic_write(&dest, body.as_bytes()) {
            Ok(()) => c.path = dest,
            Err(e) => log_err(&self.state_dir, &format!("saving lyrics: {e}")),
        }
    }
    fn flush_style(&mut self) {
        if self.style_due.take().is_some() {
            if let Err(e) = atomic_write(
                &self.state_dir.join("style.json"),
                self.style.to_string().as_bytes(),
            ) {
                log_err(&self.state_dir, &format!("saving style: {e}"));
            }
        }
    }
    fn set_speed(&mut self, speed: u32) {
        if !self.has_player() {
            return;
        }
        self.speed = speed.clamp(50, 200);
        let key = self.key();
        if self.speed == 100 {
            self.speeds.remove(&key);
        } else {
            self.speeds.insert(key, self.speed);
        }
        if let Ok(bytes) = serde_json::to_vec(&self.speeds) {
            if let Err(e) = atomic_write(&self.state_dir.join("lyric-speeds.json"), &bytes) {
                log_err(&self.state_dir, &format!("saving lyric speed: {e}"));
            }
        }
    }
    fn estimate(&self) -> Value {
        let quote = if self.reference > 0.0 {
            self.reference
        } else {
            self.last_line
        };
        if quote <= 0.0 || self.length <= 0.0 {
            return json!({"percent":0,"canApply":false,"lyric":0,"song":0,"approximate":true});
        }
        let percent = (100.0 * quote / self.length).round() as u32;
        json!({"percent":percent,"canApply":(50..=200).contains(&percent),"lyric":quote,
            "song":self.length,"approximate":self.reference<=0.0})
    }
    fn command(&mut self, kind: &str, v: &Value, now: f64) -> Option<Job> {
        match kind {
            "reload" => return self.begin(String::new(), true, now),
            "autoSearch" => return self.begin(String::new(), false, now),
            "searchText" => {
                let q = v
                    .as_str()
                    .unwrap_or("")
                    .trim()
                    .chars()
                    .take(500)
                    .collect::<String>();
                if !q.is_empty() || !self.query.is_empty() {
                    return self.begin(q, false, now);
                }
            }
            "toggle" => self.shown = !self.shown,
            "shown" => {
                if let Some(b) = v.as_bool() {
                    self.shown = b;
                }
            }
            "picker" | "togglePicker" => {
                if kind == "picker" {
                    self.shown = true;
                }
                if self.picker || self.has_player() {
                    self.picker = !self.picker;
                    if self.picker {
                        return self.start_online();
                    }
                }
            }
            "pick" => {
                if let Some(i) = v.as_u64().and_then(|i| usize::try_from(i).ok()) {
                    if self.select(i, true, now) {
                        self.picker = false;
                    }
                }
            }
            "syncTo" => {
                if self.clock.known {
                    if let Some(line) = v
                        .as_u64()
                        .and_then(|i| usize::try_from(i).ok())
                        .and_then(|i| self.lines.get(i))
                    {
                        self.offset = line.0 - self.time(now);
                        self.save_due = Some(now + 0.7);
                    }
                }
            }
            "earlier" | "later" => {
                if self.selected.is_some() {
                    let delta = if kind == "earlier" { 0.5 } else { -0.5 };
                    self.offset = ((self.offset + delta * f64::from(self.speed) / 100.0) * 1000.0)
                        .round()
                        / 1000.0;
                    self.save_due = Some(now + 0.7);
                }
            }
            "setLyricSpeed" => {
                if let Some(s) = v.as_u64().and_then(|s| u32::try_from(s).ok()) {
                    self.set_speed(s);
                }
            }
            "useSpeedEstimate" => {
                let e = self.estimate();
                if e["canApply"] == true {
                    self.set_speed(e["percent"].as_u64().unwrap_or(100) as u32);
                }
            }
            "setStyleSize" | "setStyleColor" | "setStyleNumber" => {
                if let Some(map) = v.as_object() {
                    for (key, value) in map {
                        if valid_style(key, value) {
                            self.style[key] = value.clone();
                        }
                    }
                    self.style_due = Some(now + 0.5);
                }
            }
            "resetStyle" => {
                self.style = default_style();
                self.style_due = Some(now + 0.5);
            }
            "flush" => {
                self.flush_lyrics();
                self.flush_style();
            }
            _ => {}
        }
        self.tick(now);
        None
    }

    fn delta(&mut self, now: f64) -> Value {
        self.tick(now);
        if (self.local_running || self.online_running) && (now - self.pending_clock_at) > 25.0 {
            self.abort_search();
            self.generation = self.generation.wrapping_add(1);
            self.local_running = false;
            self.online_running = false;
            self.online_finished = true;
            if self.lines.is_empty() {
                self.status = "search timed out, press ↻ to retry".into();
            }
        }
        let src = if self.source.is_empty() {
            String::new()
        } else {
            format!(
                "{} · {}",
                self.source,
                match_label(self.reference, self.length)
            )
        };
        let mut view = json!({
            "shown":self.shown,"hasPlayer":self.has_player(),"status":self.status,
            "idx":self.idx,"offset":self.offset,"lyricSpeed":self.speed,"speedEstimate":self.estimate(),
            "srcLabel":src,"curIndex":self.chosen.map_or(-1,|v|v as i32),"pickerOpen":self.picker,
            "searchQuery":self.query,"busy":self.local_running||self.online_running,
            "palette":self.palette,"style":self.style
        });
        if std::mem::take(&mut self.lines_dirty) {
            view["lines"] = Value::Array(
                self.lines
                    .iter()
                    .map(|(t, s)| json!({"t":t,"text":s}))
                    .collect(),
            );
        }
        if std::mem::take(&mut self.candidates_dirty) {
            view["cands"] = Value::Array(
                self.local
                    .iter()
                    .chain(&self.online)
                    .take(self.candidate_count())
                    .map(|c| {
                        json!({"source":c.source,
                "artist":c.artist,"title":c.title,"album":c.album,"duration":c.duration,
                "score":c.score,"timeMatch":match_label(candidate_duration(c),self.length)})
                    })
                    .collect(),
            );
        }
        let last = self.last_view.as_object_mut();
        let delta = if let Some(last) = last {
            let mut changed = Map::new();
            for (key, value) in view.as_object_mut().unwrap() {
                if last.get(key) != Some(value) {
                    changed.insert(key.to_owned(), value.clone());
                    last.insert(key.to_owned(), std::mem::take(value));
                }
            }
            changed
        } else {
            let initial = view.as_object().unwrap().clone();
            self.last_view = view;
            initial
        };
        Value::Object(delta)
    }
}

fn valid_style(key: &str, v: &Value) -> bool {
    match key {
        "bg" | "line" => v.as_str().is_some_and(|s| s.len() <= 40),
        "alpha" => v.as_f64().is_some_and(|x| (0.0..=1.0).contains(&x)),
        "scale" => v.as_f64().is_some_and(|x| (0.1..=5.0).contains(&x)),
        "w" | "h" => v.as_f64().is_some_and(|x| (40.0..=16_000.0).contains(&x)),
        _ => false,
    }
}

#[cfg(any(windows, feature = "desktop-test"))]
static DESKTOP: OnceLock<Mutex<State>> = OnceLock::new();
#[cfg(windows)]
static RUNTIME: OnceLock<tokio::runtime::Runtime> = OnceLock::new();

#[cfg(windows)]
fn core(f: impl FnOnce(&mut State) -> Option<Job>) {
    let job = DESKTOP
        .get()
        .and_then(|s| s.lock().ok())
        .and_then(|mut s| f(&mut s));
    if let Some(job) = job {
        queue(job);
    }
}
#[cfg(windows)]
fn queue(job: Job) {
    let Some(runtime) = RUNTIME.get() else {
        return;
    };
    let generation = job.generation;
    let local = job.local;
    let task = runtime.spawn(async move {
        let result = if local {
            tokio::task::spawn_blocking(move || search::local(&job.request))
                .await
                .unwrap_or_default()
        } else {
            search::online_picker(&job.request, job.speed).await
        };
        core(|s| {
            let now = s.now();
            s.finished(generation, local, result, now)
        });
    });
    if !local {
        if let Some(mut state) = DESKTOP.get().and_then(|s| s.lock().ok()) {
            if state.generation == generation && state.online_running {
                state.task = Some(task.abort_handle());
            } else {
                task.abort();
            }
        }
    }
}

#[cfg(any(windows, feature = "desktop-test"))]
fn handle(request: Value) -> Result<Value, String> {
    let kind = request["action"].as_str().ok_or("missing action")?;
    if kind == "init" {
        if DESKTOP.get().is_some() {
            return Err("already initialized".into());
        }
        let app_dir = request["appDir"]
            .as_str()
            .map(PathBuf::from)
            .ok_or("missing app directory")?;
        let home = std::env::var_os("USERPROFILE")
            .map(PathBuf::from)
            .ok_or("USERPROFILE unavailable")?;
        let qa = request["qa"].as_bool().unwrap_or(false);
        let state = std::env::var_os("LOCALAPPDATA")
            .map(PathBuf::from)
            .unwrap_or_else(|| home.clone())
            .join(if qa {
                "lyrics-widget-rust-qa"
            } else {
                "lyrics-widget"
            });
        #[cfg(windows)]
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .worker_threads(2)
            .build()
            .map_err(|e| e.to_string())?;
        #[cfg(windows)]
        RUNTIME
            .set(runtime)
            .map_err(|_| "could not initialize worker")?;
        let lyrics = home
            .join("Music")
            .join(if qa { "Lyrics Rust QA" } else { "Lyrics" });
        DESKTOP
            .set(Mutex::new(State::new(state, lyrics.clone(), &app_dir)))
            .map_err(|_| "could not initialize state")?;
        #[cfg(windows)]
        platform_windows::start(
            |s| {
                core(|model| {
                    let now = model.now();
                    model.media(s.map(Into::into), now)
                })
            },
            |name| {
                core(|model| {
                    let now = model.now();
                    model.command(name, &Value::Null, now)
                })
            },
        );
        return Ok(json!({"lyricsFolder":lyrics}));
    }
    if kind == "poll" {
        let mut state = DESKTOP
            .get()
            .ok_or("not initialized")?
            .lock()
            .map_err(|_| "internal state")?;
        let now = state.now();
        return Ok(state.delta(now));
    }
    if kind == "openFolder" {
        let state = DESKTOP
            .get()
            .ok_or("not initialized")?
            .lock()
            .map_err(|_| "internal state")?;
        fs::create_dir_all(&state.lyrics_dir).map_err(|e| e.to_string())?;
        return Ok(json!({"lyricsFolder":state.lyrics_dir}));
    }
    #[cfg(all(not(windows), feature = "desktop-test"))]
    {
        let mut model = DESKTOP
            .get()
            .ok_or("not initialized")?
            .lock()
            .map_err(|_| "internal state")?;
        let now = model.now();
        match kind {
            "fixtureMedia" => {
                let value = &request["value"];
                let _ = model.media(
                    Some(Sample {
                        player: "fixture".into(),
                        title: value["title"].as_str().unwrap_or("fixture").into(),
                        artist: "Test artist".into(),
                        duration: 120.0,
                        position: value["position"].as_f64(),
                        ..Sample::default()
                    }),
                    now,
                );
            }
            "fixtureLocal" => {
                let list =
                    serde_json::from_value(request["value"].clone()).map_err(|e| e.to_string())?;
                let generation = model.generation;
                let _ = model.finished(
                    generation,
                    true,
                    SearchResult {
                        candidates: list,
                        ..SearchResult::default()
                    },
                    now,
                );
            }
            _ => {
                let _ = model.command(kind, &request["value"], now);
            }
        }
    }
    #[cfg(windows)]
    core(|model| {
        let now = model.now();
        model.command(kind, &request["value"], now)
    });
    Ok(json!({}))
}

#[cfg(any(windows, feature = "desktop-test"))]
#[no_mangle]
pub extern "C" fn lyra_desktop_call(arg: *const c_char) -> *mut c_char {
    let response = catch_unwind(AssertUnwindSafe(|| {
        if arg.is_null() {
            return Err("no request".to_owned());
        }
        // Caller keeps its terminating NUL and backing buffer live during this call.
        let arg = unsafe { CStr::from_ptr(arg) }
            .to_str()
            .map_err(|e| e.to_string())?;
        if arg.len() > 64 * 1024 {
            return Err("request too large".into());
        }
        let value = serde_json::from_str(arg).map_err(|e| e.to_string())?;
        handle(value)
    }));
    let out = match response {
        Ok(Ok(v)) => v,
        Ok(Err(e)) => json!({"error":e}),
        Err(_) => json!({"error":"Rust backend encountered an internal error"}),
    };
    CString::new(out.to_string()).map_or(std::ptr::null_mut(), CString::into_raw)
}

#[cfg(any(windows, feature = "desktop-test"))]
#[no_mangle]
pub extern "C" fn lyra_desktop_free(ptr: *mut c_char) {
    if !ptr.is_null() {
        drop(unsafe { CString::from_raw(ptr) });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn stale_report_does_not_rewind_pause_or_resume() {
        let mut s = Sample {
            position: Some(10.0),
            duration: 250.0,
            playing: true,
            rate: 1.25,
            stamp_ms: Some(1000),
            sampled_ms: 1000,
            ..Sample::default()
        };
        let mut c = PlayerClock::default();
        c.update(&s, 0.0, true);
        s.playing = false;
        s.sampled_ms = 3000;
        c.update(&s, 2.0, false);
        assert_eq!(c.position(3.0, 250.0), 12.5);
        s.playing = true;
        s.sampled_ms = 5000;
        c.update(&s, 4.0, false);
        assert_eq!(c.position(6.0, 250.0), 15.0);
        s.position = Some(2.0);
        s.stamp_ms = Some(7000);
        s.sampled_ms = 7000;
        c.update(&s, 6.0, false);
        assert_eq!(c.position(6.0, 250.0), 2.0);
    }

    #[test]
    fn repeating_stamp_does_not_hide_seek_to_same_raw_position() {
        let mut s = Sample {
            position: Some(30.0),
            duration: 120.0,
            playing: true,
            rate: 1.0,
            stamp_ms: Some(1000),
            sampled_ms: 1000,
            ..Sample::default()
        };
        let mut c = PlayerClock::default();
        c.update(&s, 0.0, true);
        s.sampled_ms = 3000;
        c.update(&s, 2.0, false);
        assert!((c.position(2.0, 120.0) - 32.0).abs() < 1e-8);
        s.stamp_ms = Some(3200);
        s.sampled_ms = 3200;
        c.update(&s, 2.2, false);
        assert!((c.position(2.2, 120.0) - 30.0).abs() < 1e-8);
        s.playing = false;
        c.update(&s, 2.2, false);
        assert!((c.position(5.2, 120.0) - 30.0).abs() < 1e-8);
    }

    #[test]
    fn late_duration_restarts_provisional_discovery_without_resetting_clock() {
        let temp = tempfile::tempdir().unwrap();
        let mut state = State::new(
            temp.path().join("state"),
            temp.path().join("lyrics"),
            temp.path(),
        );
        let mut p = Sample {
            title: "recording".into(),
            position: Some(30.0),
            playing: true,
            rate: 1.0,
            stamp_ms: Some(1000),
            sampled_ms: 1000,
            ..Sample::default()
        };
        let first = state.media(Some(p.clone()), 0.0).unwrap();
        p.duration = 120.0;
        p.sampled_ms = 3000;
        let replacement = state.media(Some(p), 2.0).unwrap();
        assert_ne!(first.generation, replacement.generation);
        assert_eq!(replacement.request.duration, 120.0);
        assert_eq!(state.clock.position(2.0, 120.0), 32.0);
    }

    #[test]
    fn stale_search_completion_cannot_replace_new_song_and_reload_bypasses_cache() {
        let temp = tempfile::tempdir().unwrap();
        let mut state = State::new(
            temp.path().join("state"),
            temp.path().join("lyrics"),
            temp.path(),
        );
        let p = |title: &str| {
            Some(Sample {
                player: "test".into(),
                title: title.into(),
                position: Some(0.0),
                ..Sample::default()
            })
        };
        let previous = state.media(p("old"), 0.0).unwrap();
        let middle = state.media(p("new"), 1.0).unwrap();
        let current = state.media(p("old"), 1.2).unwrap();
        assert_ne!(previous.generation, current.generation);
        assert_ne!(middle.generation, current.generation);
        assert_eq!(previous.request.title, current.request.title);
        assert!(state
            .finished(previous.generation, true, SearchResult::default(), 1.5)
            .is_none());
        assert!(state
            .finished(middle.generation, false, SearchResult::default(), 1.6)
            .is_none());
        assert!(state.local_running);
        let reload = state.command("reload", &Value::Null, 2.0).unwrap();
        assert!(reload.request.force);
        assert_eq!(reload.request.title, "old");
    }

    #[test]
    fn auto_uses_the_first_ranked_result_without_saving_and_manual_search_does_not() {
        for query in ["", "typed query"] {
            let temp = tempfile::tempdir().unwrap();
            let lyrics = temp.path().join("lyrics");
            let mut state = State::new(temp.path().join("state"), lyrics.clone(), temp.path());
            state.media(Some(Sample {
                title: "Track".into(),
                position: Some(8.0),
                ..Sample::default()
            }), 0.0);
            state.query = query.into();
            let result = SearchResult {
                candidates: vec![
                    Candidate { source: "LRCLIB".into(), score: 0.47, lrc: "[00:01]first fixture".into(), ..Default::default() },
                    Candidate { source: "NetEase".into(), score: 0.46, lrc: "[00:02]second fixture".into(), ..Default::default() },
                ],
                ..Default::default()
            };
            state.finished(state.generation, false, result, 0.5);
            assert_eq!(state.online.len(), 2);
            assert_eq!(state.chosen, query.is_empty().then_some(0));
            assert!(!lyrics.exists() || std::fs::read_dir(&lyrics).unwrap().next().is_none());
        }
    }

    #[test]
    fn views_and_windows_reserved_names_are_safe() {
        let temp = tempfile::tempdir().unwrap();
        let mut s = State::new(
            temp.path().join("state"),
            temp.path().join("lyrics"),
            temp.path(),
        );
        assert_eq!(s.delta(0.0)["shown"], true);
        assert_eq!(s.delta(0.1), json!({}));
        s.command("toggle", &Value::Null, 0.1);
        assert_eq!(s.delta(0.1), json!({"shown":false}));
        assert_eq!(file_title("", "COM1.txt"), "_COM1.txt.lrc");
        assert_eq!(file_title("", "A/B"), "A B.lrc");
    }
}
