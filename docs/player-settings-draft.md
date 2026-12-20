# Player settings — draft

Status: **draft for review, nothing implemented.** Source of truth for
behaviour stays `docs/spec.md` (Player). This document only proposes the
settings surface, the persisted keys and the rollout order.

## Where it lives

A gear button in the player overlay's top row (next to back), opening a
bottom sheet with three sections:

```
┌────────────────────────────────────────────┐
│  Sousou no Frieren                EP 1      │
│  [gear]                                     │
│                                             │
│            (video surface)                  │
│                                             │
│  0m 12s ────────●──────────────── 0m 24s    │
│   −10s        ▶        +10s        CC       │
└────────────────────────────────────────────┘
        gear →  ┌──────────────────────────┐
                │ Appearance │ Subtitles │ Playback │
                │                          │
                │  (section content)       │
                └──────────────────────────┘
```

The sheet pauses auto-hide while open and keeps playback running behind it.

## Appearance

| Setting | Control | Default | Notes |
|---|---|---|---|
| Controls auto-hide | 2 s / 3 s / 5 s / never | 3 s | While playing and untouched |
| Dim the video | 0–40 % | 0 % | Overlay behind the controls, AMOLED-friendly |
| Double-tap seek step | 5 s / 10 s / 30 s | 10 s | Per zone, left = back, right = forward |
| Hold-for-2× speed | 1.5× / 2× / 3× | 2× | The hold gesture's speed |
| Swipe sensitivity | low / normal / high | normal | Brightness and volume step per swipe |
| Time display | total / remaining | total | Right-hand label on the seek bar |
| Keep screen on | on / off | on | While the player is in the foreground |
| Gesture HUD | on / off | on | The brightness/volume/2× indicators |

## Subtitles

| Setting | Control | Default | Notes |
|---|---|---|---|
| Subtitles | on / off | on | mpv `sub-visibility` |
| Default language | text, e.g. `en` | empty | Preferred track when several are embedded |
| Auto-load sidecar | on / off | on | `Show.en.srt` next to the video |
| Font size | 80–160 % | 100 % | mpv `sub-font-size` |
| Font | system / rounded / serif / mono | system | mpv `sub-font` |
| Bold | on / off | off | mpv `sub-bold` |
| Text colour | white / yellow / custom | white | mpv `sub-color` |
| Background | none / box / outline / shadow | outline | mpv `sub-border-style`, `sub-back-color` |
| Vertical position | 0–100 | 90 | mpv `sub-pos` (100 = very bottom) |
| Delay | −5 s … +5 s in 0.1 steps | 0 | mpv `sub-delay`, live-tunable |
| Pick subtitle file… | button | — | Opens the system picker (already in the player) |
| Remember per show | on / off | off | Reuse the picked track for the series |

## Playback (the "others")

| Setting | Control | Default | Notes |
|---|---|---|---|
| Default speed | 0.5× … 2× | 1× | Applied on open, remembered |
| Auto-play next | on / off | on | Load the next mapped episode at end of file |
| Resume behaviour | resume / restart | resume | Near-end (>95 %) already restarts |
| Audio track | in-file list | first | mpv `aid` |
| Aspect | fit / crop / stretch | fit | mpv `video-aspect-override` |
| Hardware decoding | on / off | on | mpv `hwdec=mediacodec` vs `no`; restart needed |
| Sleep timer | off / 15 / 30 / 60 min / end of episode | off | Pauses playback when it fires |
| Picture-in-picture | on / off | off | Android PiP entry |

`Skip intro` is deliberately absent: it needs chapter or timestamp data we
do not have yet.

## Data model

Persisted in the existing DataStore (`katsumi`) through `SettingsRepository`,
grouped under one `PlayerPrefs` object so the player reads one flow:

```
player_controls_hide_ms     long    3000
player_dim_percent         int     0
player_seek_step_ms        long    10000
player_hold_speed          float   2.0
player_swipe_sensitivity   string  "normal"
player_time_remaining      bool    false
player_keep_screen_on      bool    true
player_gesture_hud         bool    true

sub_visible                bool    true
sub_language               string  ""
sub_autoload_sidecar       bool    true
sub_font_size_percent      int     100
sub_font                   string  "system"
sub_bold                   bool    false
sub_color                  string  "#FFFFFFFF"
sub_background             string  "outline"
sub_position               int     90
sub_delay_ms               long    0
sub_remember_per_show      bool    false

player_speed               float   1.0
player_auto_next           bool    true
player_resume_mode         string  "resume"
player_aspect              string  "fit"
player_hwdec               bool    true
```

`PlayerController` takes these as constructor params (pure, testable); the
activity reads them from `SettingsRepository` and writes changes back.

## Rollout

1. **v1 (smallest useful):** auto-hide delay, seek step, hold speed,
   subtitle font size + background + position, subtitles on/off, auto-play
   next, default speed. Everything stored, section UI in one bottom sheet.
2. **v2:** subtitle colour/delay/language, remember per show, dim + HUD,
   swipe sensitivity, time remaining.
3. **v3:** audio track, aspect, hardware decoding, sleep timer, PiP.

Every setting is a pure `PlayerPrefs` field with a unit test on the
controller side; the mpv property wiring stays in `MpvEngine`.

## Open questions

- Global defaults or per-show overrides for subtitle style? (Draft assumes
  global, with an optional per-show memory for the picked track.)
- Should the settings sheet be reachable from the player only, or also from
  Settings → Player? (Draft: player only, to keep Settings small.)
- Keep-for-later: does the sheet survive rotation (it should reopen)?
