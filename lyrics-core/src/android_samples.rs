// MediaSession source timing lives here. Kotlin only passes snapshots and
// schedules the next read/settling window when the platform says to.
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

fn integer(v: &Value, k: &str) -> i64 {
    v[k].as_i64().unwrap_or(0)
}
fn number(v: &Value, k: &str) -> f64 {
    v[k].as_f64().filter(|x| x.is_finite()).unwrap_or(0.0)
}
fn flag(v: &Value, k: &str) -> bool {
    v[k].as_bool().unwrap_or(false)
}

#[derive(Debug, Default, Serialize, Deserialize)]
struct YMusic {
    anchor: Option<f64>,
    at: i64,
    advancing: bool,
    rate: f64,
    previous_position: Option<i64>,
    previous_stamp: i64,
}

fn estimate(pos: i64, updated: i64, now: i64, playing: bool, rate: f64) -> f64 {
    let elapsed = if playing && updated > 0 && updated <= now {
        now - updated
    } else {
        0
    };
    (pos as f64 + elapsed as f64 * rate) / 1000.0
}

impl YMusic {
    fn observe(
        &mut self,
        pos: i64,
        stamp: i64,
        now: i64,
        playing: bool,
        buffering: bool,
        rate: f64,
    ) -> Option<f64> {
        let advancing = playing && !buffering;
        let predicted = self.anchor.map(|p| {
            p + if self.advancing {
                now.saturating_sub(self.at).max(0) as f64 * self.rate / 1000.0
            } else {
                0.0
            }
        });
        let stamp_valid = stamp > 0 && stamp <= now;
        let timestamp_back = stamp_valid && self.previous_stamp > stamp;
        let repeated_position = self.previous_position == Some(pos);
        // Identical, old MediaSession data is not new truth just because the
        // playback *status* changed before the player's position refreshed.
        let repeated = repeated_position
            && (!stamp_valid
                || self.previous_stamp == stamp
                || (pos == 0 && self.advancing == advancing));
        let transient_zero = pos == 0
            && predicted.is_some_and(|p| p > 1.0)
            && (buffering || (playing && !stamp_valid));
        let sampled = if pos >= 0 && !timestamp_back && !repeated && !transient_zero {
            self.previous_position = Some(pos);
            self.previous_stamp = if stamp_valid { stamp } else { 0 };
            Some(estimate(pos, stamp, now, advancing, rate))
        } else {
            None
        };
        let position = match (sampled, predicted) {
            (Some(sample), Some(pred))
                if advancing
                    && self.advancing
                    && self.rate == rate
                    && pos != 0
                    && (sample - pred).abs() < 0.08 =>
            {
                Some(pred)
            }
            (sample, pred) => sample.or(pred),
        };
        self.anchor = position;
        self.at = now;
        self.advancing = advancing;
        self.rate = rate;
        position
    }
}

#[derive(Debug, Default, Serialize, Deserialize)]
struct TrackGate {
    track: Option<Vec<String>>,
    last: Option<(i64, i64, i64)>,
    held: Option<(i64, i64, i64)>,
    until: i64,
}
impl TrackGate {
    fn observe(
        &mut self,
        key: Vec<String>,
        sample: Option<(i64, i64, i64)>,
        now: i64,
        grace: i64,
    ) -> bool {
        if self.track.as_ref().is_some_and(|k| *k != key) {
            self.held = self.last.filter(|x| Some(*x) == sample);
            self.until = now.saturating_add(grace.max(0));
        }
        self.track = Some(key);
        self.last = sample;
        if sample.is_none() || (sample == self.held && now < self.until) {
            return false;
        }
        self.held = None;
        true
    }
}

pub(super) fn android_samples(v: &Value) -> Option<Value> {
    let now = integer(v, "nowMs");
    let rate = crate::timing::rate_or_one(number(v, "rate"));
    Some(match v["op"].as_str()? {
        "estimatePosition" => json!(estimate(
            integer(v, "positionMs"),
            integer(v, "stampMs"),
            now,
            flag(v, "playing"),
            rate
        )),
        "isYMusic" => json!(matches!(
            v["package"].as_str(),
            Some("io.ymusic.android" | "io.ymusic.android.debug" | "com.kapp.youtube.final")
        )),
        "yMusicSample" => {
            let mut m: YMusic = serde_json::from_value(v["memory"].clone()).unwrap_or_default();
            let pos = m.observe(
                integer(v, "positionMs"),
                integer(v, "stampMs"),
                now,
                flag(v, "playing"),
                flag(v, "buffering"),
                rate,
            );
            json!({"position":pos,"memory":m,"rate":m.rate})
        }
        "trackTransition" => {
            let mut m: TrackGate = serde_json::from_value(v["memory"].clone()).unwrap_or_default();
            let sample = serde_json::from_value(v["sample"].clone()).ok();
            let key = serde_json::from_value(v["key"].clone()).unwrap_or_default();
            let usable = m.observe(key, sample, now, integer(v, "graceMs"));
            json!({"usable":usable,"memory":m})
        }
        "pickSession" => {
            let choices = v["choices"].as_array().map(Vec::as_slice).unwrap_or(&[]);
            let candidate = choices
                .iter()
                .enumerate()
                .filter_map(|(index, it)| {
                    let local = flag(it, "local");
                    let rank = match (
                        local,
                        flag(it, "playing"),
                        flag(it, "starting"),
                        flag(it, "attached"),
                    ) {
                        (true, true, _, _) => 0,
                        (false, true, _, _) => 1,
                        (true, _, _, _) => 2,
                        (false, false, true, _) => 3,
                        (false, false, false, true) => 4,
                        _ => return None,
                    };
                    // Never let an empty playing session mask another one
                    // with usable metadata. Keep one attached while awaiting
                    // callbacks if no eligible session has a title yet.
                    let untitled = it["titled"].as_bool() == Some(false);
                    Some((untitled, rank, !flag(it, "attached"), index))
                })
                .min();
            json!(candidate.map(|(_, _, _, i)| i))
        }
        "lyricClock" => {
            json!((number(v, "position") + number(v, "lead")) * number(v, "percent") / 100.0)
        }
        "speedEstimate" => speed_estimate(
            number(v, "reference"),
            number(v, "lastLine"),
            number(v, "song"),
        ),
        _ => return None,
    })
}

pub(super) fn speed_estimate(reference: f64, last_line: f64, song: f64) -> Value {
    let approximate = reference <= 0.0;
    let lyric = if approximate { last_line } else { reference };
    let ratio = 100.0 * lyric / song;
    if song <= 0.0 || !(0.5..=10000.0).contains(&ratio) {
        Value::Null
    } else {
        json!({"percent":ratio.round() as i32,"lyric":lyric,"song":song,"approximate":approximate})
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn session_prefers_titled_then_attached_and_still_waits_for_a_title() {
        let pick = |choices: Value| android_samples(&json!({"op":"pickSession","choices":choices})).unwrap();
        let blank = json!({"local":true,"playing":true,"titled":false});
        let active = json!({"playing":true,"titled":true});
        let current = json!({"playing":true,"titled":true,"attached":true});
        assert_eq!(pick(json!([blank,active])), 1);
        assert_eq!(pick(json!([active,current])), 1);
        assert_eq!(pick(json!([blank])), 0);
        assert_eq!(pick(json!([{"titled":true}])), Value::Null);
    }

    #[test]
    fn y_music_ignores_stale_snapshots_freezes_on_pause_and_applies_seek_to_zero() {
        let mut y = YMusic::default();
        let cases = [
            (20_000, 1000, 1000, true, false, 20.0),
            (20_000, 1000, 1500, true, false, 20.5),
            (20_000, 0, 2000, true, false, 21.0),
            (0, 0, 2500, true, false, 21.5),
            (0, 2500, 2600, false, true, 21.6),
            (0, 2500, 3000, false, true, 21.6),
            (0, 3000, 3000, true, false, 0.0),
            (12_000, 3500, 3500, true, false, 12.0),
            (12_000, 3500, 4000, false, false, 12.5),
            (12_000, 3500, 4500, false, false, 12.5),
        ];
        for (pos, stamp, now, playing, buffering, want) in cases {
            let actual = y.observe(pos, stamp, now, playing, buffering, 1.0).unwrap();
            assert!((actual - want).abs() < 0.001, "{actual} != {want}");
        }
    }
    #[test]
    fn track_gate_waits_for_updated_track_clock() {
        let mut gate = TrackGate::default();
        let s = Some((100, 10_000, 3));
        let t = Some((210, 0, 3));
        assert!(gate.observe(vec!["a".into()], s, 100, 350));
        assert!(!gate.observe(vec!["b".into()], s, 110, 350));
        assert!(!gate.observe(vec!["c".into()], s, 130, 350));
        assert!(gate.observe(vec!["c".into()], t, 210, 350));
    }
}
