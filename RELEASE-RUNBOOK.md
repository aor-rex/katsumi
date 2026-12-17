# Katsumi — CI + GitHub Releases runbook

Repo: `aor-rex/katsumi` (public) · owner of this document: kim (DevOps) · updated 2026-12-17
Scope confirmed by REX: **GitHub Releases only**. No paid resources, no cloud accounts, no domain.

## 1. Workflows on `main`

`.github/workflows/` holds two workflows.

**`build.yml` ("dev build")** — runs on `pull_request` (any base), `push` to `main`, and
`workflow_dispatch`. Jobs:
- `check-parser-eval` — detects whether `parser-eval/` exists in the tree.
- `parser-gate` — only when `parser-eval/` exists: `./gradlew -p parser-eval parserEval --no-daemon`
  on JDK 17. Fails on any non-zero exit (Gradle's exit code under `pipefail` decides red; the
  `Summary: N/N passed, 0 failed, 0 review` / `RESULT: PASS` lines are logged, not parsed).
  Uploads `parser-gate-log` artifact.
- `unit-test` — `./gradlew :app:testDebugUnitTest --no-daemon` on JDK 17; uploads
  `unit-test-report` (log + HTML/XML) only when it fails. Robolectric's `android-all` jar is
  downloaded on the runner; no cache needed. `NO-SOURCE` (green) on branches with no `app/src/test`.
- `build` — `assembleDebug --no-daemon`, uploads artifact `katsumi-debug`
  (`app/build/outputs/apk/debug/app-debug.apk`). Debug-signed, not shippable as a release.

**`release.yml` ("release")** — runs on `push` of a tag `v*`, or `workflow_dispatch` with inputs
`tag` and `create_draft`. See sections 4–7 below.

## 2. Signing key and secrets (one-time setup — DONE 2026-12-17)

- The release keystore **lives on Chief's (Eugene's) computer** at
  `/home/rakazo/katsumi-signing/katsumi-release.jks` — 4096-bit RSA, alias `katsumi`,
  validity ~27 years (expires 2054).
- Its passwords are stored as **masked credentials in the Rakazo secret vault** (never in chat,
  never in the repo, never in a workflow file).
- Four repository secrets are set on `aor-rex/katsumi` (Settings → Secrets and variables →
  Actions): `KATSUMI_KEYSTORE_BASE64`, `KATSUMI_KEYSTORE_PASSWORD`, `KATSUMI_KEY_ALIAS`
  (value: `katsumi`), `KATSUMI_KEY_PASSWORD`. Set 2026-12-17.
- **Backup is mandatory.** Android only updates an installed app when the new APK is signed with
  the same key. If `katsumi-release.jks` or its passwords are lost, installed apps can never be
  updated again (uninstall/reinstall only). Chief/Rex must keep an offline backup.
- The workflow never falls back to a debug key: if `KATSUMI_KEYSTORE_BASE64` is missing it fails
  at the step `Decode release keystore`.

## 3. Version convention

- Tag is `v<versionName>` — e.g. `v0.1.0-alpha`. The workflow strips the leading `v` →
  `versionName`; `versionCode` comes from the run number passed in as `-Pkatsumi.versionCode`
  (monotonic).
- A tag containing a hyphen (`-alpha`) is created as a **prerelease** (`--prerelease`).
- The tag must be on `main` history — the workflow verifies this and fails otherwise.
- The app's signingConfig and the `-Pkatsumi.versionName/versionCode` block live in
  `app/build.gradle.kts` (merged to `main` with PR #1).

## 4. Cutting a pre-release (draft)

1. Confirm `main` CI ("dev build") is green on the commit to ship.
2. Create the tag on that commit and push it:
   ```
   git tag -a v0.1.0-alpha <sha> -m "Katsumi pre-release"
   git push origin v0.1.0-alpha
   ```
   The tag push triggers `release.yml`.
   Alternative (manual): Actions → **release** → Run workflow on `main`, input `tag` =
   `v0.1.0-alpha`, `create_draft` = true.
3. The job: decodes the keystore → `assembleRelease` with `-Pkatsumi.versionName/versionCode` →
   verifies with `apksigner verify` and checks the package name and version match the tag →
   uploads artifact `katsumi-release-<version>` (APK + `.sha256`) → creates or updates a
   **DRAFT** GitHub Release for the tag with the APK and its sha256 attached.
4. Expected green output: `apksigner verify` success, `package: name='dev.katsumi'
   versionName='0.1.0-alpha' versionCode='N'`.

## 5. Publishing (manual — only after REX's explicit OK via Chief)

The workflow **never publishes**. A draft is not public and is ignored by GitHub's
"latest release" endpoint. To publish: GitHub → Releases → the draft → **Publish release**
(or `gh release edit v0.1.0-alpha --draft=false`). Publishing is Rex's click, passed through Chief.

## 6. Re-running / updating a draft

Re-run `release.yml` on the same tag — the asset on the draft is replaced (`--clobber`). Do not
delete or re-tag once a release exists; do not rename or republish existing release assets
without Rex's call.

## 7. Rollback

- **Before publish:** delete the draft release and the tag; nothing is public.
- **After publish, bug found:** do NOT move or reuse the tag. Cut a new tag with a higher
  versionCode (e.g. `v0.1.0-alpha2`) and publish that. Optionally delete the bad release on
  GitHub (does not uninstall it from devices).
- **CI red on main:** revert the offending commit on `main`; the push re-runs the workflow.

## 8. Known issues (logged, not fixed)

1. The in-app updater compares raw `tagName` to `BuildConfig.VERSION_NAME`; tags carry a leading
   `v`, `versionName` does not. The updater must strip a leading `v`.
2. GitHub `/releases/latest` ignores prereleases and drafts. This project's first release is a
   draft prerelease (`v0.1.0-alpha`); the updater must list releases (or the release must be
   non-prerelease and published).
3. AGP 8 disables `BuildConfig` by default; enable `buildFeatures { buildConfig = true }` when
   the updater reads `BuildConfig.VERSION_NAME`.
4. Actions artifacts expire after 90 days; only published Release assets are durable.
5. Release APK is built with `isMinifyEnabled = false`.

## 9. Existing releases (untouched)

`apk-transfer-20261216` (created 2026-11-06, tag on `f9463bc`) is the old debug-APK transfer
release. It is not a Katsumi product release. Do not rename, delete or republish its assets
without Rex's explicit call.
