# Website

## Sitemap
- `/` — single intro page (`website/index.html`): hero, features, how it works, screenshots,
  philosophy, FAQ, final CTA, footer. No pricing, no signup, no account pages.

## Page Briefs

### Home
- **Job of the page:** in five seconds, a visitor knows what Katsumi is (a local anime library
  and player for Android), who it is for (people who keep their own files) and what to do next
  (download the APK).
- **Hero:** eyebrow (category), headline (customer's outcome), lede (what it does in one
  breath), primary CTA (Download the APK), secondary CTA (View source), fine print
  (Android 8+, free and open source, no Play Store).
- **Proof:** real app screenshots only. No testimonials, no metrics we cannot cite.
- **Features (six):** scans any folder · knows what you're watching · matches AniList
  automatically · plays, resumes, remembers · syncs when you want it to (or local-only) ·
  updates itself.
- **How it works:** point it at a folder → confirm the odd matches → watch and resume.
- **Philosophy:** local-first, no server, no account of its own; the local-only switch turns
  every network call off.
- **FAQ (honest answers only):** Play Store? no. Streaming? no. Formats. AniList account?
  optional. Android version? 8+. Data location? on the phone. Free? yes.

### One-liner candidates (pick one)
1. **Katsumi: your anime library, finally in order.** (used in the draft)
2. Katsumi turns a folder of anime into a library that remembers where you are.
3. Your anime files, organised, tracked and playing — without leaving your phone.

Recommendation: 1 for the hero (short, repeatable), 2 for the store/README description.

## Conversion Elements
| Objection | Counter | Placement | Status |
|---|---|---|---|
| "Is this safe / where does my data go?" | Local-first philosophy section + FAQ data answer + local-only switch mention | below screenshots | drafted |
| "Will it work on my phone?" | Fine print: Android 8+, APK via GitHub Releases | hero + FAQ | drafted |
| "Is it really free?" | Open-source GitHub link in the footer + FAQ | footer | drafted |
| "Will it stream or does it need a subscription?" | FAQ: no streaming, no account needed | FAQ | drafted |

## Lead Capture
Not in scope for the draft (one direct CTA). Revisit if a nurture motion is ever wanted.

## Audit Findings
| Issue | Severity | Fix | Status |
|---|---|---|---|
| Hero entrance animation can leave content invisible if it never runs (observed in a headless screenshot) | 2 | Keep the animation short and respect reduced motion (already), or add a no-JS fallback | open |
| Screenshots in the site were stale once already | 2 | Regenerate `website/assets/` whenever the app UI changes | open |
| No favicon / social image beyond a screenshot | 1 | Add a small icon + a proper og image | open |
