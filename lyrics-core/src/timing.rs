//! Clock interpolation is driven by monotonic host time, not render tick counts.
#[derive(Clone, Debug, Default)]
pub struct Clock {
    position: f64,
    at: f64,
    rate: f64,
    playing: bool,
}

impl Clock {
    pub fn position(&self, now: f64) -> f64 {
        self.position
            + if self.playing {
                (now - self.at).max(0.0) * self.rate
            } else {
                0.0
            }
    }

    pub fn anchor(&mut self, position: f64, now: f64, playing: bool, rate: f64) {
        self.position = if position.is_finite() {
            position.max(0.0)
        } else {
            0.0
        };
        self.at = now;
        self.playing = playing;
        self.rate = rate_or_one(rate);
    }

    pub fn reconcile(&mut self, position: f64, now: f64, playing: bool, rate: f64, tolerance: f64) {
        let predicted = self.position(now);
        let corrected = if position.is_finite() && (position - predicted).abs() > tolerance {
            position
        } else {
            predicted
        };
        self.anchor(corrected, now, playing, rate);
    }
}

pub fn rate_or_one(rate: f64) -> f64 {
    if rate.is_finite() && rate > 0.0 {
        rate
    } else {
        1.0
    }
}

pub fn line_index(lines: &[(f64, String)], lyric_position: f64) -> i32 {
    lines.partition_point(|line| line.0 <= lyric_position + 1e-8) as i32 - 1
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn interpolates_with_rate_and_handles_backward_seek() {
        let mut c = Clock::default();
        c.anchor(10.0, 0.0, true, 1.5);
        assert_eq!(c.position(4.0), 16.0);
        c.reconcile(4.0, 4.0, true, 1.5, 0.15);
        assert_eq!(c.position(5.0), 5.5);
    }

    #[test]
    fn keeps_small_jitter_out_and_freezes_on_pause() {
        let mut c = Clock::default();
        c.anchor(10.0, 0.0, true, 1.0);
        c.reconcile(11.01, 1.0, false, 1.0, 0.15);
        assert_eq!(c.position(60.0), 11.0);
        c.anchor(11.0, 60.0, true, 1.0);
        assert_eq!(c.position(62.0), 13.0);
    }

    #[test]
    fn duplicate_timestamp_resolves_to_last_visible_line() {
        let v = vec![(2.0, "first".into()), (2.0, "second".into())];
        assert_eq!(line_index(&v, 1.5), -1);
        assert_eq!(line_index(&v, 2.0), 1);
    }
}
