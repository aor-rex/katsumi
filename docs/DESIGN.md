# Design System

Draft from Phases 2 and 4 of `improve-app`. Findings come from real emulator
walkthroughs (API 34) and the exploratory agent run, not from opinion.

## Design Direction

Content-first: the user's covers and video are the colour; the chrome stays
quiet. Dark UI by default, Material You palette when the phone provides one,
edge-to-edge with the hero content under the status bar. The signature moment
is the player overlay appearing/disappearing over the video, not a decorative
animation.

## Typography

Material 3 default type scale. Screen titles `headlineSmall`/`headlineMedium`,
section rows `titleMedium`, supporting text `bodySmall` in
`onSurfaceVariant`. Long synopsis text collapses to 3 lines behind a
`more`/`less` toggle. No custom typeface yet (open: a display face for the
show title on the detail hero).

## Tokens

- **Spacing:** M3 defaults plus the app's 20 dp screen gutter; 8/12/16 dp inside
  cards. Adopt the 4/8/16/24/32/48 scale explicitly when custom components grow.
- **Palette:** `dynamicDarkColorScheme` on Android 12+, `darkColorScheme` below.
  Surface `#0B0E14`-family is currently hard-coded in the hero gradient
  (`Screens.kt`) and should become a token.
- **Shapes:** 14 dp cards (`RoundedCornerShape(14.dp)`), 10 dp chips/media
  thumbs, 8 dp pills. Rounded-corner consistency is good; keep it.
- **Elevation:** flat ElevatedCards on a near-black surface; no shadows needed.

## Components

| Component | Decision | Status |
|---|---|---|
| Show card | 2-column grid, cover + gradient overlay title + `EP x/y` + progress bar | done (2026-12-21) |
| Episode row | number chip · title · banner · synopsis · file line | done |
| Review card | file name · parse line · two candidate tiles · manual search panel | done |
| Player overlay | top bar (back/title) · seek slider · −10/play/+10/CC | done |
| Player settings sheet | Appearance / Subtitles / Playback sections | draft only (`docs/player-settings-draft.md`) |
| Empty states | plain text; no illustration or action | needs work |

## UX Audit Findings

| Issue | Heuristic | Severity (0-4) | Fix | Status |
|---|---|---|---|---|
| In-app update download hung at 0 % forever with no file written | Feedback / visibility of system status | 4 | Stream via `prepareGet().execute { copyTo }` + HTTP timeouts | done |
| Scan could be silently dropped when a settings emission cancelled it | Visibility of system status | 4 | Mark a source scanned only after the scan completes | done |
| Episode title/banner/synopsis fetch fails silently on first open and never retries while the show controller is cached for the session | Feedback / error recovery | 3 | Retry `refreshDetailsIfStale` whenever the detail screen reopens | done |
| Review row for `S02E01` shows `ep 1` with no season, so the user cannot tell which season the file belongs to | Match between system and real world | 2 | Show `S<n> · ep <n>` in the parse line when season is known | done |
| "Install update" can land on the system "Install unknown apps" screen with no explanation of why | Help users recognise and recover from errors | 2 | One-line message before opening the settings screen | done |
| Continue tab shows "Nothing in progress yet" while a show reads `WATCHING · EP 2/28` | Consistency / user control | 2 | Clarify the copy ("episodes you started but didn't finish") or list next-to-watch | open |
| Player controls never auto-hide; the overlay stays until tapped | Aesthetic and minimalist design | 2 | Auto-hide after 3 s while playing (draft in `docs/player-settings-draft.md`) | done |
| Local-only mode leaves unmatched files in Review with manual search disabled (dead end) | User control and freedom | 3 | Keep candidate picking from stored data, or offer "turn local-only off" inline | done |
| `AUTO-MATCHED N FILES ✓` shouts in uppercase with no action attached | Aesthetic and minimalist design | 1 | Sentence case, and make it a link to the matched shows | done |
| Review badge count and library subtitle can disagree after a match resolution if the flow is stale | Consistency | 1 | Both come from `observeCounts`; verify one source after the next refactor | open |

Statuses: open · in-progress · done · wontfix: reason

## Microinteraction Inventory

| Interaction | Trigger/Rules/Feedback/Loops | Fix | Status |
|---|---|---|---|
| Play/pause | tap → engine flips → icon changes next state; no press feedback on the button | ripple + optimistic icon swap | open |
| Seek (slider) | drag → seek on every change event → progress write each time | seek once on release, show the target time while dragging | done |
| Hold for 2× | long-press → speed 2× + "2×" chip → release restores | add a progress ring for the hold delay | open |
| Swipe brightness/volume | vertical drag → overlay dims / volume changes; no HUD value | show a small percentage HUD while swiping (900 ms) | done |
| Review pick | tap candidate → row disappears when Room re-emits | immediate tile check + disable while saving | open |
| Pull to refresh | drag down → indicator while `syncing` | indicator only spins while the re-pull runs (works) | done |
