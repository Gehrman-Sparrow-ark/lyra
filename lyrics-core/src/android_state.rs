// Android domain state. Framework callbacks carry values in; the native core
// decides when to load, clear, synchronize, persist, or discard a result.
use crate::{
    search::{parse_lrc, tagged_duration, Candidate, Request, SearchResult},
    timing::{line_index, Clock},
};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{io::Write, path::PathBuf};

const LEAD: f64 = 0.15;
const MAX_LRC: usize = 512 * 1024;
const MIN_SPEED: i32 = 50;
const MAX_SPEED: i32 = 200;
const RETRY_DELAYS_MS: [u64; 2] = [3_000, 12_000];

fn local_conflict(duration: f64, length: f64, speed: i32) -> bool {
    // A deliberately retimed save can differ from the source recording.
    // A missing length is not evidence against a previously saved lyric.
    duration > 0.0
        && length > 0.0
        && (length - duration).abs() > 8.0
        && (length - duration * f64::from(speed.clamp(MIN_SPEED, MAX_SPEED)) / 100.0).abs() > 8.0
}

fn recording_length(c: &Candidate) -> f64 {
    let tagged = tagged_duration(&c.lrc);
    if tagged > 0.0 {
        tagged
    } else {
        c.duration
    }
}

fn text<'a>(v: &'a Value, key: &str) -> &'a str {
    v[key].as_str().unwrap_or("")
}
fn num(v: &Value, key: &str) -> f64 {
    v[key].as_f64().filter(|x| x.is_finite()).unwrap_or(0.0)
}
fn yes(v: &Value, key: &str) -> bool {
    v[key].as_bool().unwrap_or(false)
}
fn len16(s: &str) -> usize {
    s.encode_utf16().count()
}

pub(super) fn filename(artist: &str, title: &str) -> String {
    let key = format!("{}:{artist}{title}", len16(artist));
    format!("edit-{:x}.lrc", Sha256::digest(key.as_bytes()))
}

fn with_offset(lrc: &str, offset_ms: i64) -> String {
    static OFFSET: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
        regex::Regex::new(r"(?im)^\[offset:[^\]\r\n]*\][ \t]*\r?\n?").unwrap()
    });
    let clean = OFFSET.replace_all(lrc, "");
    if offset_ms == 0 {
        clean.into_owned()
    } else {
        format!("[offset:{offset_ms}]\n{clean}")
    }
}

fn with_length(lrc: &str, duration: f64) -> String {
    if duration > 0.0 && tagged_duration(lrc) == 0.0 {
        format!("[length:{duration:.3}]\n{lrc}")
    } else {
        lrc.into()
    }
}

fn stamp(seconds: f64) -> String {
    let ms = (seconds.max(0.0) * 1000.0).round() as u64;
    format!(
        "[{:02}:{:02}.{:03}]",
        ms / 60_000,
        ms / 1000 % 60,
        ms % 1000
    )
}

fn timed(lrc: &str) -> bool {
    static START: std::sync::LazyLock<regex::Regex> =
        std::sync::LazyLock::new(|| regex::Regex::new(r"(?m)^\[\d+:\d+").unwrap());
    START
        .find_iter(lrc.trim_start_matches('\u{feff}'))
        .take(3)
        .count()
        == 3
}

pub(super) fn request(v: &Value) -> Request {
    let artist = text(v, "artist");
    let title = text(v, "title");
    Request {
        title: title.into(),
        artist: artist.into(),
        album: text(v, "album").into(),
        query: text(v, "query").into(),
        edited_name: filename(artist, title),
        duration: num(v, "duration"),
        dir: PathBuf::from(text(v, "dir")),
        cache: PathBuf::from(text(v, "cache")),
        force: yes(v, "force"),
        android: true,
    }
}

pub(super) fn write_edit(v: &Value) -> bool {
    let path = PathBuf::from(text(v, "path"));
    let lrc = text(v, "text");
    if lrc.len() > MAX_LRC
        || path.file_name().and_then(|s| s.to_str()).is_none_or(|s| {
            s.len() != 73
                || !s.starts_with("edit-")
                || !s.ends_with(".lrc")
                || !s.as_bytes()[5..69].iter().all(|b| b.is_ascii_hexdigit())
        })
    {
        return false;
    }
    let Some(dir) = path.parent() else {
        return false;
    };
    (|| -> std::io::Result<()> {
        std::fs::create_dir_all(dir)?;
        let mut tmp = tempfile::NamedTempFile::new_in(dir)?;
        tmp.write_all(lrc.as_bytes())?;
        tmp.as_file().sync_all()?;
        tmp.persist(&path)?;
        Ok(())
    })()
    .is_ok()
}

#[derive(Default)]
pub(super) struct AndroidState {
    dir: PathBuf,
    cache: PathBuf,
    title: String,
    artist: String,
    album: String,
    player: String,
    media_id: String,
    has_player: bool,
    playing: bool,
    starting: bool,
    known: bool,
    clock: Clock,
    duration: f64,
    rate: f64,
    speed: i32,
    offset: f64,
    generation: u64,
    revision: u64,
    lyric_key: Option<(String, String, String, String)>,
    query: String,
    picker: bool,
    force: bool,
    local_running: bool,
    online_running: bool,
    online_finished: bool,
    duration_retry: bool,
    retry_count: usize,
    retry_at: Option<f64>,
    user_selected: bool,
    busy: bool,
    since: f64,
    status: String,
    source: String,
    reference_duration: f64,
    last_lyric_time: f64,
    lrc: String,
    lines: Vec<(f64, String)>,
    idx: i32,
    cur_index: i32,
    local: Vec<Candidate>,
    online: Vec<Candidate>,
    save_pending: bool,
    effects: Vec<Value>,
}

impl AndroidState {
    pub(super) fn position(&self, now: f64) -> f64 {
        self.clock
            .position(now)
            .min(if self.duration > 0.0 {
                self.duration
            } else {
                f64::INFINITY
            })
            .max(0.0)
    }

    fn lyric_clock(&self, now: f64) -> f64 {
        (self.position(now) + LEAD) * f64::from(self.speed) / 100.0
    }

    pub(super) fn tick(&mut self, now: f64) -> i32 {
        self.idx = if self.known {
            line_index(&self.lines, self.lyric_clock(now) + self.offset)
        } else {
            self.idx
        };
        self.idx
    }

    fn identity(&self) -> (String, String, String, String) {
        (
            self.player.clone(),
            self.artist.clone(),
            self.title.clone(),
            self.media_id.clone(),
        )
    }

    fn speed_key(&self) -> String {
        format!(
            "{}:{}{}:{}{}",
            len16(&self.player),
            self.player,
            len16(&self.artist),
            self.artist,
            self.title
        )
    }

    fn read_speed(&mut self, prefs: &Value) {
        self.speed = prefs[self.speed_key()]
            .as_i64()
            .unwrap_or(100)
            .clamp(i64::from(MIN_SPEED), i64::from(MAX_SPEED)) as i32;
    }

    // Keep picker state small across activity recreation. The generation also
    // rejects a switch away and back while the document picker was open.
    fn import_target(&self) -> Option<String> {
        if !self.has_player || self.title.trim().is_empty()
            || self.lyric_key.as_ref() != Some(&self.identity())
        {
            return None;
        }
        let key = json!([self.generation, self.lyric_key]).to_string();
        Some(format!("{:x}", Sha256::digest(key.as_bytes())))
    }

    fn editor_text(&self) -> String {
        with_offset(
            &with_length(&self.lrc, self.reference_duration),
            (self.offset * 1000.0).round() as i64,
        )
    }

    fn write_effect(&self, text: String) -> Value {
        if let Some((_, artist, title, _)) = &self.lyric_key {
            json!({"type":"write", "path":self.dir.join(filename(artist,title)), "text":text})
        } else {
            Value::Null
        }
    }

    fn save(&mut self) {
        self.save_pending = false;
        if !self.lrc.is_empty() && self.lyric_key.is_some() {
            self.effects.push(self.write_effect(self.editor_text()));
        }
    }

    fn flush_save(&mut self) {
        if self.save_pending {
            self.save()
        }
    }

    fn changed_payload(&mut self) {
        self.revision = self.revision.wrapping_add(1);
    }

    fn job(&self, id: &str) -> Value {
        json!({"type":id,"g":self.generation,"title":self.title,"artist":self.artist,
            "album":self.album,"duration":self.duration,"query":self.query,"speed":self.speed,
            "delayMs":if id == "local" && !self.force { 85 } else { 0 },
            "dir":self.dir,"cache":self.cache,"force":self.force})
    }

    fn online(&mut self) {
        if self.local_running
            || self.online_running
            || self.online_finished
            || self.title.is_empty()
            || !self.has_player
        {
            return;
        }
        self.online_running = true;
        self.busy = true;
        if self.lines.is_empty() {
            self.status = if self.query.is_empty() {
                "searching title segments…"
            } else {
                "searching online…"
            }
            .into();
        }
        self.effects.push(self.job("online"));
    }

    fn schedule_retry(&mut self, now: f64) {
        if !self.query.is_empty() || !self.lines.is_empty() || self.user_selected {
            return;
        }
        let Some(&base) = RETRY_DELAYS_MS.get(self.retry_count) else { return };
        let delay = base + ((now * 1000.0) as u64 % 701);
        self.retry_count += 1;
        self.retry_at = Some(now + delay as f64 / 1000.0);
        self.status = "lyric sources unavailable, retrying…".into();
        self.effects.push(json!({"type":"retryOnline","g":self.generation,"delayMs":delay}));
    }

    fn retry_if_due(&mut self, now: f64) {
        if !self.has_player || !(self.playing || self.starting || self.picker)
            || self.busy || !self.query.is_empty() || self.user_selected || !self.lines.is_empty()
            || !self.retry_at.is_some_and(|due| now + 0.002 >= due)
        {
            return;
        }
        self.retry_at = None;
        self.generation += 1;
        self.since = now;
        self.online_finished = false;
        self.force = true;
        self.online();
    }

    fn fetch(&mut self, force: bool, query: String, prefs: &Value, now: f64) {
        if self.title.is_empty() || (!force && self.lyric_key.as_ref() == Some(&self.identity())) {
            return;
        }
        let keep = (!query.is_empty() || self.user_selected || self.source == "Local")
            && self.lyric_key.as_ref() == Some(&self.identity())
            && !self.lines.is_empty();
        self.flush_save();
        self.lyric_key = Some(self.identity());
        self.read_speed(prefs);
        self.query = query;
        self.force = force;
        self.retry_at = None;
        self.retry_count = 0;
        self.duration_retry = false;
        if !keep {
            self.user_selected = false;
        }
        self.generation += 1;
        self.since = now;
        self.local.clear();
        self.online.clear();
        self.cur_index = -1;
        if !keep {
            self.lines.clear();
            self.lrc.clear();
            self.reference_duration = 0.0;
            self.last_lyric_time = 0.0;
            self.source.clear();
            self.offset = 0.0;
            self.idx = -1;
        }
        self.changed_payload();
        self.local_running = true;
        self.online_running = false;
        self.online_finished = false;
        self.busy = true;
        self.status = if keep { String::new() } else { "checking saved lyrics…".into() };
        self.effects.push(self.job("local"));
        self.effects
            .push(json!({"type":"watchdog","g":self.generation,"delayMs":30_000}));
    }

    fn on_media(&mut self, v: &Value, now: f64) {
        if !yes(v, "has") {
            self.no_player(now);
            return;
        }
        let prior = self.identity();
        let previous_known = self.known;
        let gained_album = self.album.is_empty() && !text(v, "album").trim().is_empty();
        self.has_player = true;
        self.title = text(v, "title").into();
        self.artist = text(v, "artist").into();
        self.player = text(v, "player").into();
        self.media_id = text(v, "mediaId").into();
        let changed = prior != self.identity();
        if changed || !text(v, "album").trim().is_empty() {
            self.album = text(v, "album").trim().into();
        }
        let duration = num(v, "duration").max(0.0);
        let late_duration = !changed
            && duration > 0.0
            && (self.duration == 0.0 || (duration - self.duration).abs() > 8.0);
        if changed || duration > 0.0 {
            self.duration = duration;
        }
        self.known = yes(v, "known");
        self.playing = yes(v, "playing");
        self.starting = yes(v, "starting");
        let new_rate = num(v, "rate");
        self.rate = if new_rate > 0.0 { new_rate } else { 1.0 };
        let pos = num(v, "position").max(0.0);
        if self.known {
            if changed || !previous_known {
                self.clock.anchor(pos, now, self.playing, self.rate);
            } else {
                self.clock
                    .reconcile(pos, now, self.playing, self.rate, 0.08);
            }
        } else {
            self.clock.anchor(
                if changed {
                    0.0
                } else {
                    self.clock.position(now)
                },
                now,
                false,
                self.rate,
            );
        }
        if changed {
            self.fetch(false, String::new(), &v["speeds"], now);
        } else {
            if late_duration || (gained_album && self.lines.is_empty()) {
                self.rerank_for_duration(now);
            }
            self.retry_if_due(now);
            self.tick(now);
        }
    }

    fn rerank_for_duration(&mut self, now: f64) {
        if self.local_running
            || !self.query.is_empty()
            || self.user_selected
            || (self.source == "Local"
                && !local_conflict(self.duration, self.reference_duration, self.speed))
            || (self.reference_duration > 0.0
                && (self.reference_duration * 100.0 / f64::from(self.speed.clamp(MIN_SPEED, MAX_SPEED)) - self.duration).abs() <= 8.0)
            || !(self.online_running || self.online_finished)
        {
            return;
        }
        self.generation += 1;
        self.since = now;
        self.online_running = false;
        self.online_finished = false;
        self.retry_at = None;
        // A compatible save or explicit choice never reaches here. If duration
        // arrived late, keep a conflicting local file in the picker, not on air.
        if self.source == "Local" {
            self.lines.clear();
            self.lrc.clear();
            self.reference_duration = 0.0;
            self.last_lyric_time = 0.0;
            self.source.clear();
            self.offset = 0.0;
            self.idx = -1;
            self.cur_index = -1;
            self.changed_payload();
        }
        self.duration_retry = !self.lines.is_empty();
        self.online();
        self.effects
            .push(json!({"type":"watchdog","g":self.generation,"delayMs":30_000}));
    }

    fn no_player(&mut self, now: f64) {
        self.flush_save();
        self.clock.anchor(self.position(now), now, false, 1.0);
        self.has_player = false;
        self.playing = false;
        self.starting = false;
        self.known = false;
        if self.busy {
            self.generation += 1;
            self.local_running = false;
            self.online_running = false;
            self.busy = false;
            // A transient detached controller should not erase a local
            // or selected lyric on reconnect.
            if self.lines.is_empty() {
                self.lyric_key = None;
                self.media_id.clear();
                self.player.clear();
            }
        }
    }

    fn apply(&mut self, idx: usize, save: bool, now: f64) -> bool {
        let Some(candidate) = self.local.iter().chain(&self.online).nth(idx).cloned() else {
            return false;
        };
        let (parsed, off) = parse_lrc(&candidate.lrc);
        if !parsed.iter().any(|(_, line)| !line.trim().is_empty()) {
            self.status = "that file has no timestamps".into();
            return false;
        }
        self.flush_save();
        self.retry_at = None;
        self.cur_index = idx as i32;
        self.lrc = candidate.lrc;
        let duration = tagged_duration(&self.lrc);
        self.reference_duration = if duration > 0.0 {
            duration
        } else {
            candidate.duration.max(0.0)
        };
        let mut timed_lines = parsed
            .iter()
            .filter(|(t, l)| t.is_finite() && !l.trim().is_empty())
            .map(|(t, _)| *t);
        self.last_lyric_time = match (timed_lines.next(), timed_lines.last()) {
            (Some(first), Some(last)) if last > first => last,
            _ => 0.0,
        };
        self.lines = parsed;
        self.offset = off as f64 / 1000.0;
        self.source = if candidate.source == "local" {
            "Local".into()
        } else {
            candidate.source
        };
        self.status.clear();
        self.idx = -1;
        self.tick(now);
        self.changed_payload();
        if save {
            self.user_selected = true;
            self.save();
        }
        true
    }

    fn remap_selection(&mut self) {
        self.cur_index = self.local.iter().chain(&self.online)
            .position(|c| c.lrc == self.lrc)
            .map_or(-1, |i| i as i32);
    }

    fn result(&mut self, v: &Value, now: f64, local: bool) {
        if v["g"].as_u64() != Some(self.generation) || !self.has_player
            || (local && !self.local_running) || (!local && !self.online_running)
        {
            return;
        }
        let parsed = serde_json::from_value::<SearchResult>(v["result"].clone());
        let failed = yes(v, "failed") || parsed.is_err();
        let SearchResult { candidates, net_errors } = parsed.unwrap_or_default();
        if local {
            self.local_running = false;
            self.local = candidates;
            self.changed_payload();
            if self.query.is_empty() && self.lines.is_empty() && !self.user_selected {
                if let Some(i) = self.local.iter().position(|c| {
                    !local_conflict(self.duration, recording_length(c), self.speed)
                }) {
                    self.apply(i, false, now);
                }
            } else if !self.lines.is_empty() {
                self.remap_selection();
            }
            self.online();
            return;
        }
        self.online_running = false;
        self.online_finished = true;
        self.busy = false;
        self.online = candidates;
        self.changed_payload();
        let reranking = std::mem::take(&mut self.duration_retry);
        if !self.lines.is_empty() {
            if reranking && self.query.is_empty() && !self.user_selected && self.source != "Local" {
                self.apply_top_online(now);
            }
            self.remap_selection();
            self.status.clear();
            return;
        }
        // Incompatible local edits remain selectable, but use the first
        // playable online result in ranked order for an automatic lookup.
        if self.query.is_empty() && !self.user_selected && self.apply_top_online(now) {
            return;
        }
        self.status = if !self.local.is_empty() || !self.online.is_empty() {
            format!("{} possible matches, tap ☰ to choose", self.candidate_count())
        } else if failed {
            "search failed, tap ↻ to retry".into()
        } else if net_errors > 0 {
            "no lyrics matched; some source requests failed, tap ↻ to retry".into()
        } else {
            "no lyrics found, tap ↻ to retry".into()
        };
        if failed || net_errors > 0 {
            self.schedule_retry(now);
        }
    }

    fn apply_top_online(&mut self, now: f64) -> bool {
        let start = self.local.len();
        (0..self.online.len()).any(|i| self.apply(start + i, false, now))
    }

    fn candidate_count(&self) -> usize {
        let total = self.local.len() + self.online.len();
        if self.query.is_empty() { total.min(crate::search::AUTO_PICKER_LIMIT) } else { total }
    }

    fn speed_estimate(&self) -> Value {
        if !self.has_player {
            Value::Null
        } else {
            super::samples::speed_estimate(
                self.reference_duration,
                self.last_lyric_time,
                self.duration,
            )
        }
    }

    fn snapshot(&mut self, v: &Value, outcome: Value) -> Value {
        let label = if self.source.is_empty() {
            String::new()
        } else if self.reference_duration <= 0.0 || self.duration <= 0.0 {
            format!("{} · Time match: N/A", self.source)
        } else {
            format!(
                "{} · Time match: {}%",
                self.source,
                (100.0 * self.duration.min(self.reference_duration)
                    / self.duration.max(self.reference_duration)) as i32
            )
        };
        let mut snapshot = json!({
            "has":self.has_player,"title":self.title,"artist":self.artist,"playing":self.playing,
            "starting":self.starting,"duration":self.duration,"known":self.known,"idx":self.idx,
            "curIndex":self.cur_index,"offset":self.offset,"speed":self.speed,"speedEstimate":self.speed_estimate(),
            "busy":self.busy,"status":self.status,"source":label,"query":self.query,"picker":self.picker,
            "g":self.generation,"rev":self.revision,"effects":std::mem::take(&mut self.effects),"outcome":outcome
        });
        if v["rev"].as_u64() != Some(self.revision) {
            snapshot["lines"] = json!(&self.lines);
            snapshot["candidates"] =
                json!(self.local.iter().chain(&self.online).take(self.candidate_count()).collect::<Vec<_>>());
        }
        snapshot
    }

    pub(super) fn action(&mut self, v: &Value) -> Value {
        let now = num(v, "now");
        let mut outcome = Value::Null;
        match text(v, "op") {
            "init" => {
                self.dir = PathBuf::from(text(v, "dir"));
                self.cache = PathBuf::from(text(v, "cache"));
                self.speed = 100;
                self.idx = -1;
                self.cur_index = -1;
            }
            "media" => self.on_media(v, now),
            "noPlayer" => self.no_player(now),
            "reload" if self.has_player => self.fetch(true, String::new(), &v["speeds"], now),
            "search" if self.has_player => {
                let query = text(v, "query").trim();
                if !query.is_empty() || !self.query.is_empty() || !self.busy {
                    self.fetch(true, query.into(), &v["speeds"], now);
                }
            }
            "localResult" => self.result(v, now, true),
            "onlineResult" => self.result(v, now, false),
            "retryOnline" if v["g"].as_u64() == Some(self.generation) => self.retry_if_due(now),
            "watchdog"
                if v["g"].as_u64() == Some(self.generation)
                    && self.busy
                    // Media generations still cancel obsolete JNI operations;
                    // each HTTP request is bounded. Do not cut hidden tails
                    // from a valid automatic title-segment batch at 30s.
                    && (self.local_running || (self.online_running && !self.query.is_empty()))
                    && now >= self.since + 29.9 =>
            {
                self.generation += 1;
                let stalled_local = std::mem::take(&mut self.local_running);
                self.online_running = false;
                self.busy = false;
                if stalled_local && self.query.is_empty() {
                    // Ignore the eventual local completion; its generation is obsolete.
                    self.online();
                } else if self.lines.is_empty() {
                    self.status = "search timed out, tap ↻ to retry".into();
                }
            }
            "picker" => {
                self.picker = yes(v, "open");
                if self.picker {
                    self.retry_if_due(now);
                    self.online();
                }
            }
            "pick" => {
                if let Some(idx) = v["i"].as_u64() {
                    outcome = json!(self.apply(idx as usize, true, now));
                }
            }
            "sync" => {
                if let Some(line) = v["i"]
                    .as_u64()
                    .filter(|_| self.known)
                    .and_then(|i| self.lines.get(i as usize))
                {
                    self.offset = line.0 - self.lyric_clock(now);
                    self.user_selected = true;
                    self.idx = v["i"].as_i64().unwrap_or(-1) as i32;
                    self.save_pending = true;
                    self.effects.push(json!({"type":"saveLater","delayMs":700}));
                }
            }
            "nudge" if !self.lines.is_empty() => {
                let delta = num(v, "delta") * f64::from(self.speed) / 100.0;
                self.offset = ((self.offset + delta) * 1000.0).round() / 1000.0;
                self.user_selected = true;
                self.save_pending = true;
                self.effects.push(json!({"type":"saveLater","delayMs":700}));
                self.tick(now);
            }
            "speed" | "useSpeed" if self.has_player && self.lyric_key.is_some() => {
                let want = if text(v, "op") == "useSpeed" {
                    self.speed_estimate()["percent"]
                        .as_i64()
                        .filter(|x| (50..=200).contains(x))
                } else {
                    v["value"].as_i64()
                };
                if let Some(want) = want {
                    self.user_selected = !self.lines.is_empty();
                    self.speed = want.clamp(i64::from(MIN_SPEED), i64::from(MAX_SPEED)) as i32;
                    self.effects
                        .push(json!({"type":"speed", "key":self.speed_key(), "value":self.speed}));
                    self.tick(now);
                }
            }
            "transport" if self.has_player => {
                let action = match text(v, "action") {
                    "toggle" if self.playing => "pause",
                    "toggle" => "play",
                    other => other,
                };
                let sec = num(v, "seconds").max(0.0);
                let sec = if self.duration > 0.0 {
                    sec.min(self.duration)
                } else {
                    sec
                };
                self.effects.push(json!({"type":"transport","action":action,"positionMs":(sec*1000.0).round() as i64}));
            }
            "savePending" | "flush" => self.flush_save(),
            "editorText" => return json!(self.editor_text()),
            "editorStamp" => {
                return if self.known && self.has_player {
                    json!(stamp(
                        self.lyric_clock(now) + parse_lrc(text(v, "text")).1 as f64 / 1000.0
                    ))
                } else {
                    Value::Null
                }
            }
            "importTarget" => return json!(self.import_target()),
            "editorPrepare" | "importPrepare"
                if self.has_player && self.lyric_key.as_ref() == Some(&self.identity()) =>
            {
                let lrc = text(v, "text");
                if lrc.len() <= MAX_LRC
                    && (text(v, "op") == "editorPrepare"
                        || (self.import_target().as_deref() == Some(text(v, "target")) && timed(lrc)))
                    && parse_lrc(lrc)
                        .0
                        .iter()
                        .any(|(_, line)| !line.trim().is_empty())
                {
                    self.flush_save();
                    outcome = self.write_effect(lrc.into());
                }
            }
            "editorDone"
                if self.has_player
                    && v["g"].as_u64() == Some(self.generation)
                    && self.lyric_key.as_ref() == Some(&self.identity())
                    && (v["target"].is_null()
                        || self.import_target().as_deref() == Some(text(v, "target"))) =>
            {
                self.generation += 1;
                self.local_running = false;
                self.online_running = false;
                self.online_finished = false;
                self.busy = false;
                self.user_selected = true;
                self.duration_retry = false;
                self.local = vec![self.user_candidate(text(v, "text"))];
                self.online.clear();
                self.changed_payload();
                outcome = json!(self.apply(0, false, now));
            }
            _ => {}
        }
        self.snapshot(v, outcome)
    }

    fn user_candidate(&self, lrc: &str) -> Candidate {
        Candidate {
            source: "local".into(),
            artist: self.artist.clone(),
            title: self.title.clone(),
            score: 2.0,
            lrc: lrc.into(),
            ..Default::default()
        }
    }
}

pub(super) fn parse_util(v: &Value) -> Option<Value> {
    let lrc = text(v, "text");
    Some(match text(v, "op") {
        "localConflict" => json!(local_conflict(
            num(v, "duration"), num(v, "length"), v["speed"].as_i64().unwrap_or(100) as i32,
        )),
        "parse" => json!(parse_lrc(lrc)),
        "synced" => json!(timed(lrc)),
        "taggedDuration" => json!(tagged_duration(lrc)),
        "withOffset" => json!(with_offset(lrc, v["ms"].as_i64().unwrap_or(0))),
        "filename" => json!(filename(text(v, "artist"), text(v, "title"))),
        "stamp" => json!(stamp(num(v, "seconds"))),
        "safeName" => {
            let raw = if text(v, "artist").is_empty() {
                text(v, "title").to_string()
            } else {
                format!("{} - {}", text(v, "artist"), text(v, "title"))
            };
            let clean: String = raw
                .chars()
                .map(|c| {
                    if c < ' ' || "\\/:*?\"<>|".contains(c) {
                        ' '
                    } else {
                        c
                    }
                })
                .collect();
            let mut name = clean
                .split_whitespace()
                .collect::<Vec<_>>()
                .join(" ")
                .trim_matches([' ', '.'])
                .to_owned();
            while name.len() > 200 {
                name.pop();
            }
            json!(if name.is_empty() {
                "untitled".into()
            } else {
                name
            })
        }
        _ => return None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    fn media(at: f64, title: &str, pos: f64, playing: bool) -> Value {
        json!({"op":"media","now":at,"has":true,"known":true,"title":title,"artist":"A",
            "player":"test","position":pos,"playing":playing,"duration":200.0,"rate":1.0})
    }
    fn fixture(cue: &str, duration: f64) -> Candidate {
        Candidate {
            source: "fixture".into(),
            score: 0.95,
            lrc: format!("[00:01]{cue}\n[00:05]two\n[00:08]three"),
            duration,
            ..Default::default()
        }
    }

    fn answer(op: &str, g: u64, now: f64, candidates: Vec<Candidate>, errors: usize) -> Value {
        json!({"op":op,"g":g,"now":now,"result":{"candidates":candidates,"net_errors":errors}})
    }

    fn start_auto(s: &mut AndroidState) -> u64 {
        s.action(&media(1.0, "test song", 0.0, true));
        let g = s.generation;
        s.action(&answer("localResult", g, 1.1, vec![], 0));
        g
    }

    #[test]
    fn first_playable_ranked_online_is_temporary_and_never_used_for_typed_search() {
        for query in ["", "typed query"] {
            let mut s = AndroidState::default();
            s.action(&media(1.0, "Track", 5.0, true));
            if !query.is_empty() {
                s.action(&json!({"op":"search","query":query,"now":1.1}));
            }
            let g = s.generation;
            s.action(&answer("localResult", g, 1.2, vec![], 0));
            let invalid = Candidate { source: "invalid".into(), lrc: "untimed fixture".into(), ..Default::default() };
            let mut first = fixture("first playable", 200.0);
            first.score = 0.47;
            let mut second = fixture("second playable", 200.0);
            second.score = 0.46;
            let output = s.action(&answer("onlineResult", g, 2.0, vec![invalid, first, second], 1));
            assert_eq!(s.online.len(), 3);
            assert_eq!(s.cur_index, if query.is_empty() { 1 } else { -1 });
            assert_eq!(s.lrc.contains("first playable"), query.is_empty());
            assert!(!s.user_selected);
            assert!(s.retry_at.is_none());
            assert!(!output["effects"].as_array().into_iter().flatten().any(|effect| effect["type"] == "write"));
        }
    }

    #[test]
    fn duration_rerank_uses_online_order_but_preserves_manual_or_local_lyrics() {
        for (source, manual) in [("online", false), ("online", true), ("Local", false)] {
            let mut s = AndroidState::default();
            let g = start_auto(&mut s);
            s.online = vec![fixture("previous lyrics", 145.0)];
            assert!(s.apply(0, false, 1.21));
            s.source = source.into();
            s.user_selected = manual;
            s.duration_retry = true;
            let mut first = fixture("ranked first", 194.0);
            first.score = 0.47;
            let mut second = fixture("ranked second", 200.0);
            second.score = 0.46;
            s.action(&answer("onlineResult", g, 2.0, vec![first, second], 0));
            assert_eq!(s.lrc.contains("ranked first"), source != "Local" && !manual);
        }
    }

    #[test]
    fn transient_retry_recovers_when_same_song_resumes_but_does_not_duplicate() {
        let mut s = AndroidState::default();
        let g = start_auto(&mut s);
        let err = s.action(&answer("onlineResult", g, 2.0, vec![], 1));
        assert_eq!(err["effects"][0]["type"], "retryOnline");
        assert!((3000..=3700).contains(&err["effects"][0]["delayMs"].as_u64().unwrap()));
        s.action(&media(3.0, "test song", 3.0, false));
        let alarm = json!({"op":"retryOnline","g":g,"now":6.0});
        assert_eq!(s.action(&alarm)["effects"], json!([]));
        let resumed = s.action(&media(8.0, "test song", 4.0, true));
        assert_eq!(resumed["effects"][0]["type"], "online");
        assert_eq!(resumed["effects"][0]["force"], true);
        assert_eq!(s.action(&alarm)["effects"], json!([]));
        s.action(&answer("onlineResult", g, 8.1, vec![fixture("old", 200.0)], 0));
        assert!(s.lines.is_empty());
        let current = s.generation;
        s.action(&answer("onlineResult", current, 8.2, vec![fixture("ok", 200.0)], 1));
        assert_eq!(s.lines[0].1, "ok");
        assert!(s.retry_at.is_none());
        assert_eq!(s.action(&media(90.0, "test song", 89.0, true))["effects"], json!([]));
    }

    #[test]
    fn retry_is_bounded_and_blank_search_restarts_a_finished_lookup() {
        let mut s = AndroidState::default();
        let mut g = start_auto(&mut s);
        for i in 0..2 {
            let at = 2.0 + 20.0 * i as f64;
            let failed = s.action(&json!({"op":"onlineResult","failed":true,"g":g,"now":at}));
            assert_eq!(failed["effects"][0]["type"], "retryOnline");
            assert!(failed["effects"][0]["delayMs"].as_u64().unwrap() >= RETRY_DELAYS_MS[i]);
            let retry = s.action(&json!({"op":"retryOnline","g":g,"now":at + 15.0}));
            assert_eq!(retry["effects"][0]["type"], "online");
            g = s.generation;
        }
        assert_eq!(s.action(&answer("onlineResult", g, 43.0, vec![], 1))["effects"], json!([]));
        assert_eq!(s.action(&media(140.0, "test song", 100.0, true))["effects"], json!([]));
        let reset = s.action(&json!({"op":"search","query":" ","now":142.0}));
        assert_eq!(reset["effects"][0]["type"], "local");
        assert_eq!(s.retry_count, 0);
        let g = s.generation;
        s.action(&answer("localResult", g, 143.0, vec![], 0));
        assert_eq!(s.action(&answer("onlineResult", g, 144.0, vec![], 0))["effects"], json!([]));
    }

    #[test]
    fn picker_selection_cancels_queued_retry_and_survives_reload() {
        let mut s = AndroidState::default();
        s.action(&media(1.0, "test song", 0.0, true));
        let g = s.generation;
        let mut alternate = fixture("chosen", 145.0);
        alternate.source = "local".into();
        s.action(&answer("localResult", g, 1.1, vec![alternate], 0));
        assert!(s.lines.is_empty());
        s.action(&answer("onlineResult", g, 2.0, vec![], 1));
        assert!(s.retry_at.is_some());
        s.action(&json!({"op":"pick","i":0,"now":3.0}));
        assert_eq!(s.action(&json!({"op":"retryOnline","g":g,"now":10.0}))["effects"], json!([]));
        s.action(&json!({"op":"reload","now":11.0}));
        let g = s.generation;
        s.action(&answer("localResult", g, 11.1, vec![fixture("other", 200.0)], 0));
        s.action(&answer("onlineResult", g, 11.2, vec![fixture("auto", 200.0)], 0));
        assert_eq!(s.lines[0].1, "chosen");
    }

    #[test]
    fn local_conflict_stays_in_picker_not_on_air_even_if_duration_arrives_late() {
        assert!(!local_conflict(330.0, 165.0, 50));
        for initial in [330.0, 0.0] {
            let mut s = AndroidState::default();
            let mut song = media(1.0, "version", 0.0, true);
            song["duration"] = json!(initial);
            s.action(&song);
            let mut edit = fixture("short", 165.0);
            edit.source = "local".into();
            let g = s.generation;
            s.action(&answer("localResult", g, 1.1, vec![edit], 0));
            if initial == 0.0 {
                assert_eq!(s.lines[0].1, "short");
                song["duration"] = json!(330.0);
                s.action(&song);
            }
            assert!(s.lines.is_empty());
            assert_eq!(s.local.len(), 1);
            let g = s.generation;
            let done = s.action(&answer("onlineResult", g, 3.0, vec![fixture("full", 330.0)], 0));
            assert_eq!(done["effects"], json!([]));
            assert_eq!(s.cur_index, 1);
            assert_eq!(s.lines[0].1, "full");
        }
    }

    #[test]
    fn timed_out_local_falls_back_online_and_ignores_stale_local() {
        let mut s = AndroidState::default();
        s.action(&media(1.0, "slow", 0.0, true));
        let g = s.generation;
        let timeout = s.action(&json!({"op":"watchdog","now":32.0,"g":g}));
        assert_eq!(timeout["effects"][0]["type"], "online");
        s.action(&answer("localResult", g, 33.0, vec![fixture("stale", 200.0)], 0));
        assert!(s.lines.is_empty() && s.online_running);
    }

    #[test]
    fn stale_results_and_debounced_persistence() {
        let mut s = AndroidState::default();
        s.action(&json!({"op":"init","dir":"/example"}));
        let a = s.action(&media(1.0, "old", 0.0, true))["g"]
            .as_u64()
            .unwrap();
        let b = s.action(&media(2.0, "new", 5.0, true))["g"]
            .as_u64()
            .unwrap();
        let candidate = Candidate {
            source: "local".into(),
            lrc: "[00:01.00]one\n[00:06.00]two".into(),
            score: 3.0,
            ..Default::default()
        };
        s.action(&json!({"op":"localResult","now":2.1,"g":a,"result":{"candidates":[candidate.clone()],"net_errors":0}}));
        assert!(s.lines.is_empty());
        s.action(&json!({"op":"localResult","now":2.2,"g":b,"result":{"candidates":[candidate],"net_errors":0}}));
        assert_eq!(s.tick(2.2), 0);
        assert_eq!(s.tick(3.0), 1);
        s.action(&json!({"op":"sync","now":3.0,"i":0}));
        let change = s.action(&media(4.0, "third", 0.0, true));
        assert_eq!(change["effects"][0]["type"], "write");
        assert!(change["effects"][0]["path"]
            .as_str()
            .unwrap()
            .ends_with(&filename("A", "new")));
        assert_eq!(change["effects"][1]["type"], "local");
    }
    #[test]
    fn late_duration_reranks_automatic_variant_but_preserves_a_user_pick() {
        let mut s = AndroidState::default();
        let mut first = media(1.0, "song", 1.0, true);
        first["duration"] = json!(0.0);
        let old = s.action(&first)["g"].as_u64().unwrap();
        s.action(&json!({"op":"localResult","g":old,"now":1.1,"result":{"candidates":[],"net_errors":0}}));
        let old_version = Candidate {
            source: "LRCLIB".into(),
            lrc: "[00:01]old".into(),
            duration: 175.0,
            score: 0.9,
            ..Default::default()
        };
        s.action(&json!({"op":"onlineResult","g":old,"now":1.5,"result":{"candidates":[old_version],"net_errors":0}}));
        assert_eq!(s.lines[0].1, "old");
        let next = s.action(&media(2.0, "song", 2.0, true));
        assert_eq!(next["effects"][0]["type"], "online");
        assert_eq!(next["effects"][0]["duration"], 200.0);
        assert_eq!(s.lines[0].1, "old");
        let g = next["g"].as_u64().unwrap();
        let correct = Candidate {
            source: "LRCLIB".into(),
            lrc: "[00:01]correct".into(),
            duration: 200.0,
            score: 0.91,
            ..Default::default()
        };
        s.action(&json!({"op":"onlineResult","g":g,"now":2.2,"result":{"candidates":[correct],"net_errors":0}}));
        assert_eq!(s.lines[0].1, "correct");
        s.action(&json!({"op":"pick","i":0,"now":2.3}));
        let mut newer = media(3.0, "song", 3.0, true);
        newer["duration"] = json!(250.0);
        let state = s.action(&newer);
        assert_eq!(state["g"], g);
        assert!(state["effects"].as_array().unwrap().is_empty());
        assert_eq!(s.lines[0].1, "correct");
    }

    #[test]
    fn automatic_batch_runs_behind_saved_lyrics_without_a_thirty_second_cutoff() {
        let mut s = AndroidState::default();
        let g = s.action(&media(1.0, "Song / Subtitle", 0.0, true))["g"]
            .as_u64()
            .unwrap();
        let cached = Candidate {
            source: "local".into(),
            score: 3.0,
            lrc: "[00:01]saved first\n[00:06]saved second".into(),
            ..Default::default()
        };
        let res = s.action(&json!({"op":"localResult", "g":g, "now":2.0,
            "result":{"candidates":[cached], "net_errors":0}}));
        let req = &res["effects"][0];
        assert_eq!(req["type"], "online");
        assert!(request(req).android);
        assert_eq!(request(req).query, "");
        assert_eq!(s.source, "Local");
        assert!(s.online_running);
        s.action(&json!({"op":"watchdog", "g":g, "now":31.0}));
        assert_eq!(s.generation, g);
        assert!(s.online_running);
        let online = Candidate {
            source: "LRCLIB".into(),
            score: 0.99,
            lrc: "[00:02]provider first\n[00:07]provider second".into(),
            ..Default::default()
        };
        s.action(&json!({"op":"onlineResult", "g":g, "now":35.0,
            "result":{"candidates":[online],"net_errors":0}}));
        assert_eq!(s.source, "Local");
        assert_eq!(s.lines[0].1, "saved first");
        assert_eq!(s.online.len(), 1);
    }

    #[test]
    fn typed_search_still_reuses_legacy_automatic_selection_guard_and_timeout() {
        let mut s = AndroidState::default();
        s.action(&media(1.0, "Song", 0.0, true));
        let begin = s.action(&json!({"op":"search","query":"User typed a query","now":2.0}));
        let g = begin["g"].as_u64().unwrap();
        let res = s.action(&json!({"op":"localResult", "g":g, "now":2.5,
            "result":{"candidates":[], "net_errors":0}}));
        let request_effect = &res["effects"][0];
        assert_eq!(request_effect["type"], "online");
        assert_eq!(request(request_effect).query, "User typed a query");
        assert!(s.online_running);
        s.action(&json!({"op":"watchdog","g":g,"now":32.0}));
        assert_eq!(s.generation, g + 1);
        assert!(!s.online_running);
        assert!(s.status.contains("timed out"));
    }

    #[test]
    fn clock_reconciles_pause_and_seek_without_accumulating_jitter() {
        let mut s = AndroidState::default();
        s.action(&media(1.0, "song", 30.0, true));
        s.action(&media(2.0, "song", 30.95, true));
        assert!((s.position(3.0) - 32.0).abs() < 0.001);
        s.action(&media(3.0, "song", 10.0, false));
        assert_eq!(s.position(6.0), 10.0);
        s.action(&media(6.0, "song", 0.0, true));
        assert_eq!(s.position(7.0), 1.0);
    }

    const IMPORT: &str = "[00:10.00]one\n[00:12.00]two\n[00:14.00]three";

    #[test]
    fn import_rejects_stale_picker_and_stale_completion() {
        let mut s = AndroidState::default();
        let mut first = media(0.0, "same", 0.0, false);
        first["mediaId"] = json!("a");
        let g = s.action(&first)["g"].clone();
        let target = s.action(&json!({"op":"importTarget"}));
        assert!(target.is_string());
        let prepare = json!({"op":"importPrepare","target":target,"text":IMPORT});
        let write = s.action(&prepare)["outcome"].clone();
        assert_eq!(write["path"], filename("A", "same"));
        assert!(s.lines.is_empty());
        first["mediaId"] = json!("b");
        s.action(&first);
        let denied = s.action(&prepare);
        assert!(denied["outcome"].is_null());
        assert_eq!(denied["effects"], json!([]));
        s.action(&json!({"op":"editorDone","g":g,"target":target,"text":IMPORT}));
        assert!(s.lines.is_empty());
        assert!(s.busy);
    }

    #[test]
    fn import_applies_only_after_write_and_survives_late_results() {
        let dir = tempfile::tempdir().unwrap();
        let mut s = AndroidState::default();
        s.action(&json!({"op":"init","dir":dir.path()}));
        let g = s.action(&media(0.0, "song", 0.0, false))["g"].clone();
        let target = s.action(&json!({"op":"importTarget"}));
        let mut prepare = json!({"op":"importPrepare","target":target,"text":"[00:01]one"});
        assert!(s.action(&prepare)["outcome"].is_null());
        prepare["text"] = json!(IMPORT);
        let write = s.action(&prepare)["outcome"].clone();
        assert!(!write_edit(&json!({"path":dir.path(),"text":IMPORT})));
        assert!(s.lines.is_empty());
        assert!(write_edit(&write));
        assert_eq!(std::fs::read_to_string(dir.path().join(filename("A","song"))).unwrap(), IMPORT);
        assert!(s.lines.is_empty());
        s.action(&json!({"op":"editorDone","g":g,"target":target,"text":IMPORT}));
        let old = s.user_candidate("[00:01.00]wrong");
        for op in ["localResult", "onlineResult"] {
            s.action(&json!({"op":op,"g":g,"result":{"candidates":[old],"net_errors":0}}));
        }
        assert_eq!(s.lrc, IMPORT);
        assert!(s.user_selected && !s.busy);
    }

    #[test]
    fn nudge_moves_song_time_by_half_a_second_at_each_speed() {
        let mut s = AndroidState::default();
        s.action(&media(0.0, "song", 0.0, false));
        s.local = vec![s.user_candidate(IMPORT)];
        assert!(s.apply(0, false, 0.0));
        for percent in [50, 100, 200] {
            s.action(&json!({"op":"speed","value":percent}));
            let rate = f64::from(percent) / 100.0;
            for delta in [0.5, -0.5] {
                let before = (s.lines[0].0 - s.offset) / rate - LEAD;
                s.action(&json!({"op":"nudge","delta":delta}));
                let after = (s.lines[0].0 - s.offset) / rate - LEAD;
                assert!((before - after - delta).abs() < 0.0001);
            }
        }
    }
}
