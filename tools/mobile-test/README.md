# Mobile test harness (emulator + opencode)

Runs Katsumi on a local Android emulator and lets a free opencode model explore
it like a user, then report bugs. This is the opencode/free-model counterpart of
[pierridotite/mobile-agent-testers](https://github.com/pierridotite/mobile-agent-testers)
(which drives Claude Code agents on GitHub Actions).

## One-time setup

```bash
# emulator + system image (needs ~2 GB download, /dev/kvm for speed)
$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/sdkmanager "emulator" "system-images;android-34;google_apis;x86_64"
tools/mobile-test/emulator.sh create
```

## Run

```bash
tools/mobile-test/run-agent.sh                  # default free model
MODEL=opencode/flint-v1.1-free tools/mobile-test/run-agent.sh
```

It boots the emulator headless, installs the debug APK, seeds
`/sdcard/Download/Anime` with the bundled sample video under realistic anime
folder names, launches the app, and hands the brief in `brief.md` to
`opencode run --auto`.

Free models are cheap but weak: treat findings as leads, not verdicts. The
agent's final report is printed to the terminal.

## Deterministic alternative (no model)

The device-side Keystore test proves the AniList sign-in fix on a real
AndroidKeyStore (it fails on the pre-fix code):

```bash
JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./gradlew :app:connectedDebugAndroidTest
```

## Scripts

| Script | Purpose |
|---|---|
| `emulator.sh` | `create`/`start`/`wait`/`stop`/`status` the headless AVD |
| `ui.sh` | current screen as text (labels, ids, bounds, clickable) |
| `tap.sh` | tap by visible text |
| `type.sh` | type into the focused field (ASCII) |
| `key.sh` | back/home/enter key events |
| `shot.sh` | screenshot to `/tmp/mobile-test-shots/` |
| `seed-media.sh` | push sample videos + launch the app on that folder |
| `run-agent.sh` | the full agent run |
