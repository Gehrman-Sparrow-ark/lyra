# Lyra 1.1.2 QA candidate

Base: the Android 1.1.1 release tag (169bc7ad56906473d1112214016c4af3544569f0).
Only the Android implementation from Player Test 3 was ported. The public
application ID remains unchanged. A debug build uses the separate .qa
application ID and installs as Lyra QA, so it does not modify either existing app.

- Songs → ⋯ → Preferred player: tap to toggle playback preferences. Number 1
  is the most recently added choice. A usable active session is used before
  launching a player. Long-press an added player to enter separate delete mode.
  If no preferences are selected, Lyra tries the original players.
- Style → Presets → Lyrics only or Style → Card contents → Lyrics only:
  the floating card hides title, art, grip, search, refresh, close, progress,
  and playback buttons, and does not display loading text. Turning the switch
  off restores the prior widget settings. Existing app settings remain intact.
- Songs → ⋯ → Reload all covers: cover search removes labels such as
  "(Official Visualizer)" without changing actual track names or playback IDs.
  Existing art stays when matching is uncertain or the provider declines
  the request. MusicBrainz and Cover Art Archive are still used over HTTPS.
  A newly linked audio file can supply embedded artwork.
- Track changes coalesce queued searches; history artwork and backup/lyrics
  writes no longer share one work queue. Media notifications with a session
  token can prompt detection sooner. Widget style updates are batched and no
  longer rebuild the overlay when player preferences change.
- Retained the 1.1.1 saved-lyrics search and duration-based Time Match changes.
  No Android KuGou/cleartext lookup and no changes to Windows/Linux.

## QA before release

Test rapid skips with REX, YMusic, and one other player. Compare the time
from each player's metadata update to Lyra's title and first lyric line,
separately for local and online lyrics. Android cannot display metadata a
player hasn't published yet. Check that toggling Lyrics only on/off doesn't
overwrite the original styling. Verify two selected players and long-press
delete mode separately. Verify one catalog track with a 500px cover, a
linked file with embedded artwork, and one deliberately ambiguous title.
Test an in-place update signed with the matching authorized key on a
disposable device and check settings, history and saved LRC files before
distributing. Never replace a production build with the QA APK.

Style settings use the bottom slider from the supplied gradient reference:
teal-to-blue fill, dark rounded track, and a tall outlined thumb. Drawn in
code on the native Material Slider so keyboard, TalkBack, and touch still
use the existing control.

Gradient is the default app palette on a fresh install and is selectable in
Style → App appearance → App colour. It carries the reference palette through
Songs, Style, Lyrics, System, and the lyrics picker. It has light and dark
variants. Existing wallpaper and floating-widget options remain independent.
