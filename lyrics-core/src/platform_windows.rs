//! Windows system-media and global shortcuts for the Rust backend.
//! Event wakeups plus a reconciliation poll are inspired by mgtaco/terminal-lyrics:
//! https://github.com/mgtaco/terminal-lyrics/blob/main/src/player/windows.rs

use std::sync::Arc;
use std::thread;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::sync::Notify;
use windows::Foundation::TypedEventHandler;
use windows::Media::Control::{
    GlobalSystemMediaTransportControlsSession as Session,
    GlobalSystemMediaTransportControlsSessionManager as Manager,
    GlobalSystemMediaTransportControlsSessionPlaybackStatus as Status,
};
use windows::Win32::System::Com::{CoInitializeEx, CoUninitialize, COINIT_MULTITHREADED};
use windows::Win32::UI::Input::KeyboardAndMouse::{
    RegisterHotKey, UnregisterHotKey, HOT_KEY_MODIFIERS, MOD_ALT, MOD_CONTROL, MOD_NOREPEAT,
};
use windows::Win32::UI::WindowsAndMessaging::{GetMessageW, MSG, WM_HOTKEY};

const PROBE_INTERVAL: Duration = Duration::from_secs(1);
const EVENT_SETTLE: Duration = Duration::from_millis(120);
const OP_TIMEOUT: Duration = Duration::from_secs(3);
const PROPS_TIMEOUT: Duration = Duration::from_millis(500);
const MAX_SESSIONS: u32 = 32;
const MISSES_BEFORE_RESET: u8 = 3;
const UNIX_TICKS: i64 = 116_444_736_000_000_000;
const PER_SECOND: f64 = 10_000_000.0;

#[derive(Clone, Debug, PartialEq)]
pub struct MediaSample {
    pub player: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub position: Option<f64>,
    pub duration: f64,
    pub playing: bool,
    pub rate: f64,
    pub stamp_ms: Option<u64>,
    pub sampled_ms: u64,
}

pub fn start(
    media: impl Fn(Option<MediaSample>) + Send + 'static,
    hotkey: impl Fn(&'static str) + Send + 'static,
) {
    let _ = thread::Builder::new()
        .name("lyra-windows-media".into())
        .spawn(move || {
            // This dedicated thread, not the Qt thread, owns the apartment. The
            // current-thread Tokio runtime also keeps async WinRT operations here.
            if unsafe { CoInitializeEx(None, COINIT_MULTITHREADED) }.is_err() {
                return;
            }
            if let Ok(runtime) = tokio::runtime::Builder::new_current_thread()
                .enable_time()
                .build()
            {
                runtime.block_on(media_loop(media));
            }
            unsafe { CoUninitialize() };
        });
    let _ = thread::Builder::new()
        .name("lyra-windows-hotkeys".into())
        .spawn(move || hotkeys(hotkey));
}

fn unix_millis() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or_default()
}

fn windows_to_unix_ms(ticks: i64) -> Option<u64> {
    let delta = ticks.checked_sub(UNIX_TICKS)?;
    (delta > 0).then_some((delta.max(0) as u64) / 10_000)
}

fn signal<T: windows::core::RuntimeType + 'static, A: windows::core::RuntimeType + 'static>(
    notify: &Arc<Notify>,
) -> TypedEventHandler<T, A> {
    let notify = Arc::clone(notify);
    TypedEventHandler::new(move |_, _| {
        notify.notify_one();
        Ok(())
    })
}

struct ManagerEvents {
    manager: Manager,
    sessions: Option<i64>,
    current: Option<i64>,
}
impl ManagerEvents {
    fn new(manager: Manager, notify: &Arc<Notify>) -> Self {
        Self {
            sessions: manager.SessionsChanged(&signal(notify)).ok(),
            current: manager.CurrentSessionChanged(&signal(notify)).ok(),
            manager,
        }
    }
}
impl Drop for ManagerEvents {
    fn drop(&mut self) {
        if let Some(t) = self.sessions {
            let _ = self.manager.RemoveSessionsChanged(t);
        }
        if let Some(t) = self.current {
            let _ = self.manager.RemoveCurrentSessionChanged(t);
        }
    }
}

struct SessionEvents {
    session: Session,
    timeline: Option<i64>,
    playback: Option<i64>,
    metadata: Option<i64>,
}
impl SessionEvents {
    fn new(session: Session, notify: &Arc<Notify>) -> Self {
        Self {
            timeline: session.TimelinePropertiesChanged(&signal(notify)).ok(),
            playback: session.PlaybackInfoChanged(&signal(notify)).ok(),
            metadata: session.MediaPropertiesChanged(&signal(notify)).ok(),
            session,
        }
    }
}
impl Drop for SessionEvents {
    fn drop(&mut self) {
        if let Some(t) = self.timeline {
            let _ = self.session.RemoveTimelinePropertiesChanged(t);
        }
        if let Some(t) = self.playback {
            let _ = self.session.RemovePlaybackInfoChanged(t);
        }
        if let Some(t) = self.metadata {
            let _ = self.session.RemoveMediaPropertiesChanged(t);
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
struct Rank {
    playing: bool,
    system_current: bool,
    previously_selected: bool,
}

fn normalized_timeline(position: i64, start: i64, end: i64) -> (Option<f64>, f64) {
    let span = end.saturating_sub(start).max(0);
    let duration = span as f64 / PER_SECOND;
    let position = if position < 0 || (position == 0 && span == 0) {
        None // e.g. Firefox has no Media Session position information.
    } else {
        // StartTime and Position are on the media item's timeline.
        // Keep this mapping continuous even if a transition momentarily
        // reports a position outside the advertised start/end bounds.
        let used = if span > 0 {
            position.saturating_sub(start).clamp(0, span)
        } else {
            position
        };
        let value = used as f64 / PER_SECOND;
        Some(if span > 0 { value.min(duration) } else { value })
    };
    (position, duration)
}

// None (outer) means a transient read failure; Some(None) means no usable song.
async fn sample(
    manager: &Manager,
    subscriptions: &mut Vec<SessionEvents>,
    notify: &Arc<Notify>,
    previous: Option<&Session>,
) -> Option<Option<(Session, MediaSample)>> {
    let current = manager.GetCurrentSession().ok();
    let view = manager.GetSessions().ok()?;
    let count = view.Size().ok()?.min(MAX_SESSIONS);
    let sessions: Vec<_> = (0..count).filter_map(|i| view.GetAt(i).ok()).collect();
    if count != 0 && sessions.is_empty() {
        return None;
    }
    subscriptions.retain(|watch| sessions.contains(&watch.session));
    for session in &sessions {
        if !subscriptions.iter().any(|watch| watch.session == *session) {
            subscriptions.push(SessionEvents::new(session.clone(), notify));
        }
    }
    let mut had_errors = false;
    let mut candidates: Vec<_> = sessions
        .into_iter()
        .filter_map(|session| {
            let Ok(info) = session.GetPlaybackInfo() else {
                had_errors = true;
                return None;
            };
            let Ok(status) = info.PlaybackStatus() else {
                had_errors = true;
                return None;
            };
            let rank = Rank {
                playing: status == Status::Playing,
                system_current: current.as_ref() == Some(&session),
                previously_selected: previous == Some(&session),
            };
            Some((rank, session))
        })
        .collect();
    candidates.sort_by_key(|(rank, _)| std::cmp::Reverse(*rank));

    for (_, session) in candidates {
        let props = match session.TryGetMediaPropertiesAsync() {
            Ok(op) => match tokio::time::timeout(PROPS_TIMEOUT, op).await {
                Ok(Ok(value)) => Some(value),
                _ => None,
            },
            Err(_) => None,
        };
        let Some((p, title)) = props.and_then(|p| p.Title().ok().map(|title| (p, title))) else {
            // A temporarily unreadable active session must not switch the
            // display to the less preferred sessions ranked below it.
            if previous == Some(&session) {
                return None;
            }
            had_errors = true;
            continue;
        };
        let title = title.to_string().trim().to_owned();
        if title.is_empty() {
            continue; // Browser media without a track should not mask another player.
        }
        // Sample position after the async metadata call. Otherwise a slow
        // album/title lookup adds an artificial delay to the playback anchor.
        let Ok(info) = session.GetPlaybackInfo() else {
            had_errors = true;
            continue;
        };
        let Ok(status) = info.PlaybackStatus() else {
            had_errors = true;
            continue;
        };
        let timeline = session.GetTimelineProperties().ok();
        let (position, duration, stamp_ms) = timeline
            .as_ref()
            .map(|tl| {
                let (position, duration) = normalized_timeline(
                    tl.Position().map(|p| p.Duration).unwrap_or(-1),
                    tl.StartTime().map(|p| p.Duration).unwrap_or(0),
                    tl.EndTime().map(|p| p.Duration).unwrap_or(0),
                );
                let stamp = tl
                    .LastUpdatedTime()
                    .ok()
                    .and_then(|dt| windows_to_unix_ms(dt.UniversalTime));
                (position, duration, stamp)
            })
            .unwrap_or((None, 0.0, None));
        let sampled_ms = unix_millis();
        let rate = info
            .PlaybackRate()
            .ok()
            .and_then(|r| r.Value().ok())
            .filter(|r| r.is_finite() && *r > 0.0)
            .unwrap_or(1.0);
        let player = session
            .SourceAppUserModelId()
            .map(|s| s.to_string())
            .unwrap_or_default();
        let artist = p
            .Artist()
            .map(|s| s.to_string().trim().to_owned())
            .unwrap_or_default();
        let album = p
            .AlbumTitle()
            .map(|s| s.to_string().trim().to_owned())
            .unwrap_or_default();
        return Some(Some((
            session,
            MediaSample {
                player,
                title,
                artist,
                album,
                position,
                duration,
                playing: status == Status::Playing,
                rate,
                stamp_ms: stamp_ms.filter(|stamp| *stamp <= sampled_ms),
                sampled_ms,
            },
        )));
    }
    if had_errors {
        None
    } else {
        Some(None)
    }
}

async fn start_manager(notify: &Arc<Notify>) -> Option<ManagerEvents> {
    let op = Manager::RequestAsync().ok()?;
    let manager = tokio::time::timeout(OP_TIMEOUT, op).await.ok()?.ok()?;
    Some(ManagerEvents::new(manager, notify))
}

async fn media_loop(media: impl Fn(Option<MediaSample>)) {
    let notify = Arc::new(Notify::new());
    let mut subscriptions = Vec::new();
    let mut selected = None;
    let mut misses = 0;
    let mut manager = None;
    loop {
        if manager.is_none() {
            manager = start_manager(&notify).await;
        }
        if let Some(active) = manager.as_ref() {
            let frame = tokio::time::timeout(
                OP_TIMEOUT,
                sample(
                    &active.manager,
                    &mut subscriptions,
                    &notify,
                    selected.as_ref(),
                ),
            )
            .await
            .ok()
            .flatten();
            match frame {
                Some(Some((session, value))) => {
                    selected = Some(session);
                    misses = 0;
                    media(Some(value));
                }
                Some(None) => {
                    if selected.take().is_some() {
                        media(None);
                    }
                    misses = 0;
                }
                None => {
                    misses += 1;
                    if misses >= MISSES_BEFORE_RESET {
                        if selected.take().is_some() {
                            media(None);
                        }
                        subscriptions.clear();
                        manager = None;
                        misses = 0;
                    }
                }
            }
        }
        tokio::select! {
            _ = tokio::time::sleep(PROBE_INTERVAL) => {}
            _ = notify.notified() => tokio::time::sleep(EVENT_SETTLE).await,
        }
    }
}

fn hotkeys(activate: impl Fn(&'static str)) {
    let shortcuts = [
        ("toggle", 0x4C, true), // Ctrl + Alt + L
        ("picker", 0x50, true), // Ctrl + Alt + P
        ("reload", 0x52, true), // Ctrl + Alt + R
        ("earlier", 0xBB, false),
        ("later", 0xBD, false),
    ];
    let active: Vec<_> = shortcuts
        .iter()
        .enumerate()
        .filter_map(|(i, &(name, key, no_repeat))| {
            let modifiers = MOD_CONTROL.0 | MOD_ALT.0 | if no_repeat { MOD_NOREPEAT.0 } else { 0 };
            let id = (i + 1) as i32;
            unsafe { RegisterHotKey(None, id, HOT_KEY_MODIFIERS(modifiers), key) }.ok()?;
            Some((id, name))
        })
        .collect();
    if active.is_empty() {
        return;
    }
    let mut msg = MSG::default();
    // Only react to this process's registered hotkey messages. Unlike a global
    // keyboard hook, RegisterHotKey never hands us unrelated keys.
    while unsafe { GetMessageW(&mut msg, None, 0, 0) }.0 > 0 {
        if msg.message == WM_HOTKEY {
            if let Some((_, name)) = active.iter().find(|(id, _)| *id as usize == msg.wParam.0) {
                activate(name);
            }
        }
    }
    for (id, _) in active {
        let _ = unsafe { UnregisterHotKey(None, id) };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn start_at_zero_is_valid_when_media_has_length() {
        assert_eq!(
            normalized_timeline(0, 0, 200 * 10_000_000),
            (Some(0.0), 200.0)
        );
        assert_eq!(normalized_timeline(0, 0, 0), (None, 0.0));
        assert_eq!(normalized_timeline(-1, 0, 0), (None, 0.0));
    }

    #[test]
    fn timeline_with_nonzero_start_maps_to_track_time() {
        assert_eq!(
            normalized_timeline(30_000_000, 10_000_000, 80_000_000),
            (Some(2.0), 7.0)
        );
        assert_eq!(
            normalized_timeline(85_000_000, 10_000_000, 80_000_000),
            (Some(7.0), 7.0)
        );
    }

    #[test]
    fn nonzero_start_never_causes_a_backward_jump() {
        assert_eq!(
            normalized_timeline(9_000_000, 10_000_000, 80_000_000),
            (Some(0.0), 7.0)
        );
        assert_eq!(
            normalized_timeline(10_000_000, 10_000_000, 80_000_000),
            (Some(0.0), 7.0)
        );
        assert_eq!(
            normalized_timeline(11_000_000, 10_000_000, 80_000_000),
            (Some(0.1), 7.0)
        );
    }

    #[test]
    fn winrt_time_is_unix_ms() {
        assert_eq!(windows_to_unix_ms(0), None);
        assert_eq!(windows_to_unix_ms(UNIX_TICKS + 5_500_000), Some(550));
    }

    #[test]
    fn preferred_session_order() {
        assert!(
            Rank {
                playing: true,
                system_current: false,
                previously_selected: false
            } > Rank {
                playing: false,
                system_current: true,
                previously_selected: true
            }
        );
        assert!(
            Rank {
                playing: true,
                system_current: true,
                previously_selected: false
            } > Rank {
                playing: true,
                system_current: false,
                previously_selected: true
            }
        );
    }
}
