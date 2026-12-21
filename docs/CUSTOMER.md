# Customer

Draft from Phase 1 of `improve-app` (jobs-to-be-done). Confirm before it gates later phases.

## Job Statement

> When I have a folder of anime episodes and a free evening, I want to find the next
> episode and pick up exactly where I stopped, so I can watch without keeping track of
> anything myself.

(Deliberately names no product.)

## Job Dimensions

| Dimension | What the user wants | Where Katsumi underdelivers today |
|---|---|---|
| Functional | Find the right episode fast; resume at the right second; progress is remembered | Matching is conservative: ambiguous AniList hits dump whole seasons into the review queue. Episode detail metadata (title/banner/synopsis) can stay blank after a silent fetch failure until a manual refresh. |
| Emotional | Trust: "it knows where I am" and "it won't lose my stuff" | Silent failures (updater stuck at 0 %, details not retrying, empty Continue tab while a show says WATCHING) read as unreliability. The default Material look feels unpolished next to the cover art. |
| Social | Look in control of a tidy collection; share progress on AniList | AniList sign-in failed on a real phone until the Keystore fix (now proven on-device). No identity or sharing surface beyond the AniList list. |

## Competing Alternatives

| Alternative | Why users hire it | Weakness |
|---|---|---|
| VLC / mpv directly | Zero setup, plays anything | No library, no tracking, no resume bookkeeping |
| Aniyomi | Streaming + local anime with tracking | Heavier, extension/store ecosystem, not local-first |
| Jellyfin / Plex | Server library, metadata, multi-device | Needs a server and network; overkill for one phone |
| Renamed folders + memory | Free, no trust needed | Breaks at scale; the user is the database |
| Non-consumption (scroll the folder) | No commitment | Exactly the bookkeeping the job wants removed |

Big Hire (first run: folder → scan → match → review → library) vs Little Hire (daily: resume an
episode) split: the draft treats **Big Hire as the leak** (decision in the tracker), and the
emotional trust gap as the worst underdelivered dimension **pending Rex's confirmation**.
