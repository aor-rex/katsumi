# Experiments

Draft backlog from the `improve-app` first pass. Metrics are pre-committed per
card once the change is built; nothing here has run yet.

## Experiment Cards

### EXP-001 — Retry episode details when the show page reopens
- Hypothesis: We believe blank episode metadata disappears if returning users reopen a show because the fetch currently retries only when the controller is first created.
- Type: smoke test (emulator + manual refresh comparison)
- Primary metric & threshold (pre-committed): episode rows with a title/banner after reopening, ≥ 95 % of shows whose AniList detail exists
- Guardrail metric: extra AniList requests per session (should be ≤ 1 per show open; cache freshness must prevent calls when fresh)
- Decision rule (pivot / persevere / iterate): keep if blank rows drop to ~0 and request count stays flat; iterate if only one screen improves
- Result & verdict: not run

### EXP-002 — Season in the review parse line
- Hypothesis: We believe users pick the right candidate faster if the parse line shows the season, because two entries of the same franchise look identical today.
- Type: smoke test (5 real filenames with S02E01-style names)
- Primary metric & threshold: correct show picked without manual search in ≥ 4/5 rows
- Guardrail metric: review row height (no wrap on a 1080p phone)
- Decision rule: keep if 4/5 pick the right show; drop otherwise
- Result & verdict: not run

## Experiment Backlog

| Idea | ICE (impact/confidence/ease) | Status |
|---|---|---|
| Retry detail fetch when the show page reopens | 7/8/6 | shipped |
| Season in the review parse line | 6/9/9 | shipped |
| Explain the install-permission screen before opening it | 4/9/8 | shipped |
| Player controls auto-hide after 3 s | 6/7/5 | shipped |
| Clarify Continue tab copy ("started but not finished") | 4/7/9 | queued |
| Local-only dead end: allow candidate picking / inline switch-off | 6/6/5 | shipped |
| Sentence-case auto-matched footer | 3/9/9 | shipped |
| Player swipe HUD (brightness/volume percent) | 5/7/4 | queued |
| Debounce seek writes while dragging | 5/6/6 | queued |
