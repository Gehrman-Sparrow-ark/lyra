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
            "album":self.album,"duration":self.duration,"query":self.query,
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

    fn fetch(&mut self, force: bool, query: String, prefs: &Value, now: f64) {
        if self.title.is_empty() || (!force && self.lyric_key.as_ref() == Some(&self.identity())) {
            return;
        }
        let keep = !query.is_empty()
            && self.lyric_key.as_ref() == Some(&self.identity())
            && !self.lines.is_empty();
        self.flush_save();
        self.lyric_key = Some(self.identity());
        self.read_speed(prefs);
        self.query = query;
        self.force = force;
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
        self.status = "checking saved lyrics…".into();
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
        self.has_player = true;
        self.title = text(v, "title").into();
        self.artist = text(v, "artist").into();
        self.album = text(v, "album").into();
        self.player = text(v, "player").into();
        self.media_id = text(v, "mediaId").into();
        let changed = prior != self.identity();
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
            if late_duration {
                self.rerank_for_duration(now);
            }
            self.tick(now);
        }
    }

    fn rerank_for_duration(&mut self, now: f64) {
        if self.local_running
            || !self.query.is_empty()
            || self.user_selected
            || self.source == "Local"
            || (self.reference_duration > 0.0
                && (self.reference_duration - self.duration).abs() <= 8.0)
            || !(self.online_running || self.online_finished)
        {
            return;
        }
        self.generation += 1;
        self.since = now;
        self.online_running = false;
        self.online_finished = false;
        self.duration_retry = true;
        // Keep the existing lyrics visible while checking for the correct
        // recording. The playback clock and local/edited offsets are untouched.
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
            // Reconnect must retry a cancelled search.
            self.lyric_key = None;
            self.media_id.clear();
            self.player.clear();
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

    fn result(&mut self, v: &Value, now: f64, local: bool) {
        if v["g"].as_u64() != Some(self.generation) || !self.has_player {
            return;
        }
        let SearchResult {
            candidates,
            net_errors,
            ..
        } = serde_json::from_value(v["result"].clone()).unwrap_or_default();
        if local {
            self.local_running = false;
            self.local = candidates;
            self.changed_payload();
            // Like the desktop backend, render a saved local lyric immediately
            // and still collect automatic alternatives in the background.
            if self.query.is_empty() && !self.local.is_empty() {
                self.apply(0, false, now);
            }
            self.online();
        } else {
            self.online_running = false;
            self.online_finished = true;
            self.busy = false;
            self.online = candidates;
            self.changed_payload();
            if std::mem::take(&mut self.duration_retry) && !self.lines.is_empty() {
                let close = self.online.iter().position(|c| {
                    let tagged = tagged_duration(&c.lrc);
                    let length = if tagged > 0.0 { tagged } else { c.duration };
                    c.score >= 0.55 && length > 0.0 && (length - self.duration).abs() <= 8.0
                });
                if let Some(i) = close.filter(|_| !self.user_selected) {
                    self.apply(self.local.len() + i, false, now);
                } else {
                    self.cur_index = self
                        .local
                        .iter()
                        .chain(&self.online)
                        .position(|c| c.lrc == self.lrc)
                        .map_or(-1, |i| i as i32);
                }
                return;
            }
            if self.lines.is_empty() {
                if self.local.is_empty() && self.online.is_empty() {
                    self.status = if yes(v, "failed") {
                        "search failed, tap ↻ to retry"
                    } else if net_errors > 0 {
                        "couldn't reach the lyric sources, tap ↻ to retry"
                    } else {
                        "no lyrics found, tap ↻ to retry"
                    }
                    .into();
                } else if self.query.is_empty()
                    && self
                        .local
                        .iter()
                        .chain(&self.online)
                        .next()
                        .is_some_and(|c| c.score >= 0.55)
                {
                    self.apply(0, false, now);
                } else {
                    self.status = format!(
                        "{} possible matches, tap ☰ to choose",
                        self.local.len() + self.online.len()
                    );
                }
            }
        }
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
                json!(self.local.iter().chain(&self.online).collect::<Vec<_>>());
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
                if !query.is_empty() || !self.query.is_empty() {
                    self.fetch(true, query.into(), &v["speeds"], now);
                }
            }
            "localResult" => self.result(v, now, true),
            "onlineResult" => self.result(v, now, false),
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
                self.local_running = false;
                self.online_running = false;
                self.busy = false;
                if self.lines.is_empty() {
                    self.status = "search timed out, tap ↻ to retry".into();
                }
            }
            "picker" => {
                self.picker = yes(v, "open");
                if self.picker {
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
                self.offset = ((self.offset + num(v, "delta")) * 1000.0).round() / 1000.0;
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
                    self.user_selected = true;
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
            "editorPrepare" if self.has_player && self.lyric_key.is_some() => {
                let lrc = text(v, "text");
                if lrc.len() <= MAX_LRC
                    && parse_lrc(lrc)
                        .0
                        .iter()
                        .any(|(_, line)| !line.trim().is_empty())
                {
                    self.flush_save();
                    outcome = self.write_effect(lrc.into());
                }
            }
            "editorDone" if self.has_player && v["g"].as_u64() == Some(self.generation) => {
                self.generation += 1;
                self.local_running = false;
                self.online_running = false;
                self.online_finished = false;
                self.busy = false;
                self.local = vec![self.user_candidate(text(v, "text"))];
                self.online.clear();
                self.changed_payload();
                outcome = json!(self.apply(0, false, now));
            }
            "import"
                if self.has_player
                    && self.lyric_key.is_some()
                    && text(v, "text").len() <= MAX_LRC
                    && timed(text(v, "text")) =>
            {
                self.local.insert(0, self.user_candidate(text(v, "text")));
                self.changed_payload();
                outcome = json!(self.apply(0, true, now));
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
}
