# Create Website Plan

## Context
First draft, 2026-12-22. Intro/landing site for Katsumi, built with the `create-website` skill and
rendered in `website/` (static HTML + CSS, no build step, no webfonts).

Intake (drafted from the project context — **confirm before later phases**):
1. **Product and audience:** Katsumi, a local-first anime library/player for Android; for anime
   fans who keep their own files (and anyone curious about the project).
2. **Existing docs:** `docs/CUSTOMER.md` exists (improve-app pass); `docs/POSITIONING.md` does not
   yet.
3. **Primary conversion goal:** download the APK from GitHub Releases (there is nothing to buy,
   book or trial).
4. **Scope:** single landing page (intro to the app), not a multi-page site.
5. **Stack:** static HTML/CSS in `website/`; deployable to GitHub Pages as-is.
6. **Proof assets:** real emulator screenshots (`website/assets/`), a public GitHub repository and
   real releases. No testimonials or invented numbers.
7. **Craft:** matters (public-facing app page) but the page is small; the visual phases run
   lightly.

## Phase Status
| Phase | Skill | Status | Artifact | Date |
|---|---|---|---|---|
| 1 | one-page-marketing | in-progress (draft) | MARKETING.md | 2026-12-22 |
| 2 | storybrand-messaging | in-progress (draft: page copy) | POSITIONING.md, WEBSITE.md | 2026-12-22 |
| 3 | made-to-stick | pending | POSITIONING.md, WEBSITE.md | |
| 4 | top-design | in-progress (hero + palette drafted) | DESIGN.md | 2026-12-22 |
| 5 | web-typography | pending (system stack for now) | DESIGN.md | |
| 6 | refactoring-ui | pending | DESIGN.md | |
| 7 | ux-heuristics | pending | DESIGN.md | |
| 8 | cro-methodology | pending | WEBSITE.md, EXPERIMENTS.md | |
| 9 | scorecard-marketing | deferred: one direct download CTA; no nurture motion yet | WEBSITE.md, MARKETING.md | |
| 10 | steve-jobs-design-review | pending — GATE | WEBSITE.md | |

Statuses: pending · in-progress · awaiting-evidence · done · deferred: <reason> · skipped: <reason>

## Key Decisions
| Date | Phase | Decision | Rationale |
|---|---|---|---|
| 2026-12-22 | 2 | Customer is the hero: "Your anime library, finally in order." | StoryBrand: never open with "We…" |
| 2026-12-22 | 2 | Primary CTA is the APK download; secondary is the source | There is no trial/purchase |
| 2026-12-22 | 4 | Dark page echoing the app, one warm amber accent, real phone screenshots in the hero | Matches the product; no template gradient |
| 2026-12-22 | 5 | System font stack, zero webfont payload | Performance over personality for a first draft |

## Next Actions
- [ ] Pick the one-liner (see WEBSITE.md) (owner: Rex)
- [ ] Decide hosting: GitHub Pages from `website/` via Actions, or keep local (owner: Rex)
- [ ] Link the site from the README and the GitHub repo "Website" field once hosted (owner: agent)
- [ ] Phases 3, 5-8, then the Phase 10 review (owner: agent + Rex)
