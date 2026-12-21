# Improve App Plan

## Context
First draft, 2026-12-21. Driven by the `improve-app` skill; artifacts in this folder are resumable.

Intake (drafted from the project context — **confirm before Phase 1 is signed off**):
1. **App and job:** Katsumi, a local anime library/player for Android. Users hire it to watch
   episodes they already own without doing file bookkeeping.
2. **Roughest:** visual polish and UX of the existing screens (Rex, this session).
3. **Evidence:** none yet (no analytics, reviews or tickets wired) — *assumed*; emulator
   walkthroughs and the exploratory agent run are the only observations so far.
4. **Platform:** native Android (Kotlin, Jetpack Compose). No web surface.
5. **Selling/upsell surfaces:** none (no paywall or upgrade prompt) → Phase 7 candidate for skip.
6. **Leakiest flow:** first run — folder pick → scan → match → review → library (*assumed*).
7. **Existing docs:** `docs/spec.md` plus the per-wave notes; no POSITIONING/DESIGN/CUSTOMER
   before this draft.

## Phase Status
| Phase | Skill | Status | Artifact | Date |
|---|---|---|---|---|
| 1 | jobs-to-be-done | in-progress (draft) | CUSTOMER.md | 2026-12-21 |
| 2 | ux-heuristics | in-progress (S3/S2 fixes landed, awaiting review) | DESIGN.md, EXPERIMENTS.md | 2026-12-21 |
| 3 | design-everyday-things | pending | DESIGN.md, EXPERIMENTS.md | |
| 4 | refactoring-ui | in-progress (draft) | DESIGN.md, EXPERIMENTS.md | 2026-12-21 |
| 5 | microinteractions | pending | DESIGN.md, EXPERIMENTS.md | |
| 6 | made-to-stick | pending | POSITIONING.md, EXPERIMENTS.md | |
| 7 | influence-psychology | deferred: no in-app upsell surfaces | POSITIONING.md, EXPERIMENTS.md | |
| 8 | high-perf-browser | deferred: native app, no browser surface | DESIGN.md, EXPERIMENTS.md | |
| 9 | steve-jobs-design-review | pending | PRODUCT.md, DESIGN.md, EXPERIMENTS.md | |

Statuses: pending · in-progress · awaiting-evidence · done · deferred: <reason> · skipped: <reason>

## Key Decisions
| Date | Phase | Decision | Rationale |
|---|---|---|---|
| 2026-12-21 | Intake | Treat the first-run flow as the leakiest until evidence says otherwise | Every emulator run so far needed manual review work before the library filled |
| 2026-12-21 | 2/4 | Audit from real emulator screenshots and walkthroughs, not opinions | They are the only evidence available; each finding links to an observed screen |
| 2026-12-21 | 4 | Adopt Material You + edge-to-edge + 2-column grid as the first visual step | Implemented and verified on the emulator; further visual work builds on it |
| 2026-12-21 | 7/8 | Defer phases with no surface (no upsell, no browser) | The skill allows deferral, never silent skipping |

## Next Actions
- [ ] Rex confirms the intake assumptions (evidence, leakiest flow) and the phase plan (owner: Rex)
- [ ] Phase 1 sign-off: job statement and the worst-underdelivered dimension (owner: Rex + agent)
- [x] Phase 2: fix severity-4/3 findings from the audit (owner: agent)
- [ ] Phase 4: continue visual pass after Phase 2 sign-off (owner: agent)
- [ ] Phases 3, 5, 6, 9 after the above (owner: agent)
