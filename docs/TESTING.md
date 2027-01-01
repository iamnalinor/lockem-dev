# lockem — testing guide

Two tracks: a rooted emulator (functional logic) and a real rooted device (things the
VM can't be trusted for). Plus host unit tests that need neither.

> lockem is meant to run on any rooted Android device. So far it has only been tested
> on a **Pixel 9a / Android 17**, which is the reference device named under Track B —
> substitute your own device there.

The minimum is **Android 8.0 (API 26)** on arm64 or x86_64, the binary target in `src/jni/Application.mk`.
**Android 10+ (API 29)** is recommended for `cmd role` and `cmd lock_settings`.
Private Space requires **Android 15+ (API 35)** and a supported user 0 profile.
Root and access to evdev are required. ROM support for individual commands varies.

## 0. Host unit tests (no device, no NDK)

```bash
bash tests/run_tests.sh
CC=clang bash tests/run_tests.sh
TEST_SH="busybox sh" bash tests/test_scripts.sh
```

The host suite uses Linux x86_64, GCC, GNU binutils, zip/unzip, Bash and Node.js 18+. CI also runs the suite with Clang
and repeats the installer and CLI tests under BusyBox ash. Both compilers use
AddressSanitizer, UBSan and `-Werror`. Coverage includes
pattern parse/serialize round-trip, the matcher (click vs hold timing, reset, parallel
press/unpress), the recording normalizer, config parsing, package-name gates, the
main loop's auto-lock bookkeeping (Power release, slow probes, exact timeout
and backoff after an unknown reading), and the lock/unlock actions (`test_actions.c`).
The actions run against fake `pm`/`am`/`settings`/`cmd`/`su` scripts on `PATH` that record
every call, in a throwaway `LOCKEM_DIR`, so the tests check the exact command lines,
their order, the double buzz (waveform + oneshot fallback, not blocking the action)
and that the buzz child never rotates the daemon's log. This is also the CI `test` job.

Pipe-backed input tests cover hangup, lost events, timestamp fallback, recording
a 2.2-second hold, cancellation, noisy timeouts and live disable. Shell tests mock
Android services to check AFU, rollback failures and APK verification. The Node suite
uses a fake root bridge. Run `node --check webroot/strip.js`,
`node --check webroot/app.js` and `node tests/test_webui.js`
to repeat just the WebUI checks. The host tests also cover the earlier timestamp
baseline, random intervals, delivery gates, capped retries, notification commands,
worker completion before practice or lock, a slow post interrupted by lock,
the shared three-second shutdown budget, duplicate lock suppression, partial
CLI recovery, re-enabling before clock sync, practice timing and draft preservation.
They mock the Android notification service and grab ioctl.

### Browser and Android smoke tests

With Chrome installed (or `CHROME_BIN` pointing to Chromium), run the browser job
from the repository root. The bridge supplies test data and the browser uses the icon fallback.

```bash
deps=$(mktemp -d)
npm install --prefix "$deps" --ignore-scripts playwright-core@1.66.1
NODE_PATH="$deps/node_modules" node tests/test_webui_browser.mjs
```

### Packaged binaries

After `bash build.sh && bash pack.sh`, run either check from the repository root.

```bash
bash tests/verify_elf.sh --zip dist/lockem-*.zip
bash tests/verify_elf.sh bin/lockemd-arm64 bin/lockemd-x86_64
```

CI extracts both executables directly from the ZIP before uploading it. GNU
`readelf` must identify ELF64 AArch64 and x86_64 PIEs with type `DYN`, the `PIE`
flag in `FLAGS_1`, interpreter `/system/bin/linker64` and at least 16 KB alignment
on every load segment. Each must link `libc.so`. The only other allowed
`DT_NEEDED` entries are `liblog.so`, `libm.so` and `libdl.so`. Host tests also
exercise rejection paths with small synthetic ELF files.

### Android emulator matrix

Every emulator job extracts the same module artifact on a fresh x86_64 AVD.
The three `default` images use 4096-byte pages. API 35 `google_apis_ps16k`
uses 16384-byte pages. Each job checks the guest SDK and page size.

| Trigger | API 29 | API 34 | API 35 | API 35, 16 KB |
| --- | :---: | :---: | :---: | :---: |
| Docs or WebUI-only PR | — | — | — | — |
| Runtime PR | ✓ | — | ✓ | — |
| CI, emulator or build PR | ✓ | ✓ | ✓ | ✓ |
| Push to main or Monday at 04:00 UTC | ✓ | ✓ | ✓ | ✓ |
| Manual, `full_matrix=true` (default) | ✓ | ✓ | ✓ | ✓ |
| Manual, `full_matrix=false` | ✓ | — | ✓ | — |

Runtime paths include `src/`, `system/`, top-level shell scripts, `default-config`,
`sepolicy.rule` and `module.prop`. Changes to the CI workflow, `tests/android_*.sh`,
`tests/RemoveSentinel.java`, `tests/verify_elf.sh`, `build.sh`, `pack.sh` or
`src/jni/` select all four configurations, even in a mixed PR. Each main push
has its own concurrency group. Publishing a version bump requires the build,
release check, Chrome, all four functional emulator jobs and both jobs below.

### Magisk upgrade and ARM64 startup

Both jobs run whenever the Android matrix runs, including reduced runs.

- `magisk-upgrade` creates a disposable API 34 x86_64 AVD with SELinux enforcing.
  It uses Magisk 31.1 and its upstream AVD patch script to boot a private ramdisk.
  It installs the latest published ZIP through `magisk --install-module`, reboots,
  and checks the daemon started in the Magisk domain. It hides the Android Easter
  egg and waits for PackageManager to persist that state. It then installs the
  candidate ZIP, reboots again, checks the installed binary against the artifact,
  verifies configuration and package state, unlocks and runs another lock cycle.
  The latest release can have the same version string as a development build.
- `android-arm64` runs the packaged ARM64 executable on a native ARM64 Linux
  runner in an isolated container with Android 9's linker and Bionic libraries.
  It checks configuration parsing and shutdown via the disable flag. Android
  system services, evdev and the full boot sequence run in the x86_64 jobs.
  The startup test sends TERM after 15 seconds and kills a stuck Docker client
  5 seconds later. Cleanup uses the container ID to remove a surviving process.
  Local x86_64 reproduction uses `qemu-aarch64-static` with the same Android image.

### CI runtime coverage

`tests/android_smoke.sh` uses `adb root` and changes real package and user state.
Run it only through the disposable emulator job. Each section reports its duration.

1. Run the packaged installer in Android sh and verify ABI selection, permissions,
   default configuration and upgrade preservation.
2. Check WebUI package, role, user and manufacturer queries, then validate
   LabelDump labels and PNG signatures.
3. Post as UID 2000, probe visibility and cancel tags individually and together.
   A separate Shell notification must survive. API 29 checks only active records
   in the `Notification List:` section of `dumpsys notification`.
4. Hide and disable up to two safe packages alongside a missing package. Confirm
   the unlisted launcher, IME and dialer stay untouched. Android 10 can fall back to
   `pm resolve-activity` and `telecom get-default-dialer` when role commands fail.
5. Exercise Developer Options rollback, vibration completion, and shell and root
   command ordering. API 34 and 35 require strong-auth confirmation. On API 29
   an unsupported lockdown command must leave lock and recovery functional.
6. Inject real evdev clicks, holds and a chord across reload and manual pause.
   An independent `getevent` reader checks the exclusive grab and its release.
   Check live events, draft-only recording, finish, cancel and guided practice.
7. Hold Volume-Up during startup and verify emergency restoration, skipped
   custom unlock, pause persistence and notification cancellation.
8. After an awake baseline, inject evdev Power and require sleep, a new auto-lock
   log entry and hidden packages within six seconds total. Restart and exercise
   the 15-second fallback with keyevent 223. Repeat Power while paused and
   verify the apps remain available for 17 seconds.
9. Verify daemon-local hours 03 and 14, immediate scheduling after delivery,
   deferral, dismissal across restart, cancellation on lock and suppression
   across a locked restart.
10. On API 35 start both a managed and a private profile under user 0. Only
    Private Space may stop. Earlier versions exercise the no-profile path.
11. Verify service re-entry, restart after a crash and clean stop. Separately
    uninstall while locked and check package, setting and data rollback.
12. Check a continuous logcat capture with start and end markers for leaked
    recipes and daemon diagnostics.

The exit handler restores package and device state, removes test profiles and
files, releases keys and stops background readers. A test-only DEX removes the
unrelated notification. Cleanup failures fail the job.

Keep physical button and Bluetooth behavior, LRA vibration feel, biometric
lockdown, BFU before the first PIN unlock and Magisk Alpha, KernelSU and KsuWebUI
integration in the physical-device checks below.

## 1. Emulator (Track A) — functional logic

### ⚠️ Caveats before you trust the VM

- **A Play Store (Google Play) image gives no root** — `adb root` is refused, and the
  rooting tools' su-grant step needs it. Use a **Google APIs (not Play Store)** image.
- Many emulator images run **SELinux permissive** → AVC denials will **not** surface on
  the VM but **will** on a real enforcing phone. So the VM does not validate
  `sepolicy.rule` or real evdev access by the daemon.
- Vibration and real biometric lockdown have no physical effect on a VM.

### Suggested image

To mirror the Pixel 9a (16 KB pages), use the **`google_apis_ps16k`** image — it is
both 16 KB-page (`ps16k`) and non-Play-Store (so it can be rooted). The 16 KB page is
the one thing the VM uniquely exercises about the build: that the daemon, linked with
`-Wl,-z,max-page-size=16384` (already in `Application.mk`), actually loads under 16 KB
pages. Everything else (hide/unhide, the matcher, config, WebUI) is page-size-agnostic,
so a plain 4 KB `google_apis` image is a fine fallback if a 16 KB AVD won't root.

> Do **not** use a `..._playstore_...` image — it blocks root. The non-Play-Store
> `google_apis_ps16k` variant is the one you want.

### Setup

**1. Create a non-Play-Store 16 KB AVD** (needs the Android SDK cmdline-tools on PATH;
confirm the exact tag with `sdkmanager --list | grep ps16k` — in Android Studio, 16 KB
images are under the **Other Images** tab):
```bash
sdkmanager "system-images;android-36;google_apis_ps16k;x86_64"
avdmanager create avd -n lockem16k -k "system-images;android-36;google_apis_ps16k;x86_64"
```

**2. Root it with avdroot** (<https://github.com/ejfkdev/avdroot>) — a pure-Go tool that
patches the AVD ramdisk with Magisk on the host. Prefer it over
[rootAVD](https://github.com/newbit1/rootAVD): rootAVD relies on a bundled busybox that
fails to run on recent / 16 KB-page guest images (`Can not find any working Busybox
Version`), whereas avdroot does the patch host-side with no busybox and no in-guest code.

Install it either from a release binary or with Go:
```bash
go install github.com/ejfkdev/avdroot@latest   # or download a prebuilt binary from Releases
```
Then root the AVD. Download a **stable** `Magisk-vXX.apk` from
<https://github.com/topjohnwu/Magisk/releases> and pass it with `--magisk` — avdroot
otherwise fetches the newest release (possibly a pre-release) and does not verify the
APK signature, so supplying the file yourself is both a version pin and a supply-chain
guard:
```bash
avdroot doctor                         # confirm it found the SDK/AVD (else pass --sdk PATH)
avdroot list                           # AVD name + patch status
avdroot patch --dry-run lockem16k      # preview; writes nothing
avdroot root lockem16k --magisk /path/to/Magisk-v28.1.apk
avdroot verify lockem16k               # expects su -> uid=0
```
`avdroot restore lockem16k` rolls the ramdisk back. On Windows the emulator is restarted
as `-avd NAME`; pass `--emulator-args "…"` to keep extra flags. Note avdroot is young and
its author verified Android 17 end-to-end only on arm64 macOS — if it can't root a 16 KB
x86_64 AVD on your host, fall back to a plain `google_apis;x86_64` (4 KB) image for the
functional pass and leave the 16 KB-load check to the real device (Track B).

**3. Build the x86_64 daemon and package** (on your build host, needs an NDK r26+):
```bash
export ANDROID_NDK_HOME="$ANDROID_SDK_ROOT/ndk/<version>"   # or set ANDROID_SDK_ROOT
bash build.sh && bash pack.sh                               # -> dist/lockem-<version>.zip
```
`build.sh` also compiles the app-label/icon helper to `bin/labeldump.dex` when a JDK plus
an SDK platform (`android.jar`) and build-tools (`d8`) are found (set `ANDROID_SDK_ROOT`);
if they aren't, it skips the dex and the WebUI shows package names (no labels/icons).

**4. Install the module and reboot.** Push the zip, then install it through the root
manager app (Magisk/KernelSU/APatch → Modules → Install from storage), and reboot:
```bash
adb push dist/lockem-*.zip /sdcard/Download/
# install the lockem-<version>.zip from the manager app UI, then:
adb reboot
```
After reboot and the first PIN unlock, verify from a root shell: `adb shell su -c 'lockem status'` and
`adb shell su -c 'lockem log'`.

### What the VM validates (trust these)

`pm hide/unhide/disable/enable`, the full lock/unlock sequences, config parsing, the
matcher against a live event stream, the temporary record grab, `am force-stop` /
recents behavior (approximately), Private Space `am stop-user -f`, auto-lock by
screen-off/timeout, and `uninstall.sh` rollback. Also confirm power/volume arrive as
evdev events (`getevent -lp`) and are read passively.

### What the VM does **not** validate (defer to the phone)

SELinux (permissive), real vibration / biometric lockdown, real recents-card removal and
Private Space behavior on hardware, and whether `pm hide` really removes an app from
Settings → Apps → See all on A17.

## 2. Smoke run (after installing the zip)

1. Daemon came up: `lockem status` (or `ps -A | grep lockemd`), and `lockem log`.
   Ordinary power/volume still work (no grab held in everyday use).
2. In the WebUI pick 1–2 test apps and record distinct combos. Confirm the config
   stays unchanged until **Save & apply**. Toggle Show system apps and refresh.
   Check the draft, system-app confirmation and duplicate-combo rejection, then save.
3. Lock combo → target apps vanish from the drawer / Settings / recents; options fired.
4. Deselect a hidden app and try to save. Check that the WebUI asks you to
   unlock and leaves `packages.list` intact. Use the unlock combo and check that
   everything returns. Retry the save, verify the removal, then reselect and save.
5. Reboot while locked → apps stay hidden **on their own** (flags persist); the daemon
   starts; lock is **not** re-applied.
6. Verify `lockemd` is absent before the first user 0 PIN unlock (BFU). After
   unlock (AFU), hold Volume-Up during startup (6 seconds by default, range 2–30).
   Boot escape must restore the list and Developer Options, skip `unlock_cmd` and
   turn **Locking enabled** off with an amber explanation. Check for
   `reason=boot_escape` in `paused`. Verify a **Lockem paused** notification
   from Shell and no check-in notification. Test the combo, screen-off and
   `ctl/lock_now` while paused. Change an option and use **Save & apply**. Confirm
   the marker, amber explanation and recovery notification remain until you
   turn **Locking enabled** on.
7. Run `lockem unlock` before changing the list or removing the module. Check for
   nonzero exit on failure. Verify failed uninstall preserves `packages.list` and `state`.
8. Fail-safe: `kill` the daemon while locked → buttons keep working (no grab was held);
   apps recoverable via `pm enable` / reinstall.
9. App list shows **real labels + icons** (resolved by `bin/labeldump.dex` via
   `app_process`); an app with no label falls back to its package name, a missing icon
   shows a letter. The list is three blocks in order **Apps / Magisk-related / System
   apps**; "Show system apps" reveals the last. (If `labeldump.dex` wasn't built — no SDK
   build-tools at build time — the list shows package names with initials.)
10. **Custom command** (Advanced): set a lock and/or unlock command, try both `shell` and
    `root` (lock runs last, unlock runs first) — trigger lock/unlock and confirm it ran (right
    order) and that its output + exit code show in the log (`lockem log` / WebUI viewer).
11. Tap **Stop recording** without entering anything and check the previous combo
    stays in place. Repeat after releasing a button. The strip should settle
    into a draft and the saved config should stay unchanged.
12. Command output (all actions) is now logged — `lockem log` shows `pm hide … rc=0` etc.
13. Unlock restores **every** listed package unconditionally (`pm unhide`/`enable`),
    regardless of its state when locked. **Unlock first before removing apps from the list.**
14. Check `adb logcat -d -s lockem` for absence of recipes, packages and command output.
    Check `lockem log` for diagnostics and confirm the data directory mode is `0700`.
15. Confirm the detected launcher and dialer are absent from the app picker.
    Select a keyboard, refresh and check that its selection survives. Check `am force-stop --user 0`
    leaves a work profile alone. Verify a localized Private Space under user 0 stops,
    while a managed profile named Private Work continues running.
16. Start recording, unplug a headset and check CPU use and normal button response.
    Repeat with `lockem stop` and `touch /data/adb/lockem/disable`. Verify exit within
    five seconds, no supervisor restart, then remove `disable` and reboot between runs.
17. Test initial dark screen, failed power probe, actual screen-off and waking after
    the configured sleep timeout. Suspend time must count. Disable and re-enable
    auto-lock while asleep. The next valid probe must establish a new baseline.
    Bind Lock to a Power click. Confirm one custom lock command runs when the
    same click turns off the screen. Unlock via CLI, wake, then turn the screen
    off without the combo and confirm auto-lock runs again.
18. With no renderer installed, verify `action.sh` installs only KsuWebUI Standalone
    v1.0-59 after SHA-256 verification. Check browser fallback on corrupted download.
19. Inspect both WebUI themes around 390 px wide. Confirm the bottom draft bar clears
    the Log section when fully scrolled and a failed reload keeps the draft visible.

### Switch, practice and notification checks

Use a test profile with harmless apps. The ZIP should contain `bin/labeldump.dex`.
**Combo check-in reminders are on by default** and use Android’s **Shell**
notification channel. Repeat the UI checks at **390 × 844** in light and dark mode.

On the API 35 AOSP x86_64 image the Shell UID could post but Android denied
`getIntentSender` for `-c activity`. Confirm that this case still delivers a
plain notification. Opening a renderer directly needs a build that permits
the intent. Also verify the actual tap on a physical device.

1. With the daemon running, turn **Locking enabled** off. Check `reason=manual`
   in `/data/adb/lockem/paused`, no amber notice, and a running badge. Confirm
   combo, auto-lock and `lockem lock` are suppressed while Unlock works. Change
   an option, save and verify the daemon reloaded and locking stayed off. Reboot,
   then turn locking back on. Check the same controls after boot escape.
2. Verify **Practice combos** is disabled if either saved combo is empty. Save
   both, make another edit and start practice. Check that the editor is hidden.
   Tap **Start**, wait for the prompt, then enter each saved combo.
   Check Lock → Unlock → completion, one brief pulse per match when enabled,
   and no volume change, screenshot, app action or custom command. Repeat with
   **Stop**, a wrong hold duration, a timeout and **Forgot? Show combo**.
   Check that each tab moves on press, including the left tabs in Split.
   Verify a mistake shows only the attempted sequence in red. Check that
   `live_events` disappears on exit and the log contains no button traces.
   Verification results may include the attempt but never a saved recipe.
3. Inspect `/data/adb/lockem/reminders` (mode `0600` in a `0700` directory).
   Check each live match, changed combo and practice match updates the appropriate
   Unix timestamp. Confirm `interval_days` is 21–30 after clean completion,
   7–10 after assisted completion or changes, and unchanged on restart. Completion
   clears `reminder_due`, retry count and hint/mistake flags.
4. To advance time on an isolated emulator, stop the daemon before editing
   `reminders`. Set both success times to 31 days ago, `due_at` in the past, and
   zero `retry_count`, `reminder_due`, `disabled`, `mistake` and `used_hint`.
   Remove the stop flag and restart. Expect delivery at 10:00 ≤ local time < 21:00
   with unlocked apps and no boot escape, whether the screen is awake or asleep.
   Check `reminder_due=1`, `retry_count=1` and a future `due_at` immediately after
   posting. Tap through with KsuWebUI, then WebUI X, and check delivery without either.
5. Swipe the reminder away. Expect Check-in on opening the WebUI even with a
   future deadline. **Not now** should clear the prompt and leave the scheduled
   retry unchanged. If already overdue, it should advance one slot. Move each
   `due_at` into the past while stopped. Expect daytime deadlines +1, +3 and
   +7 days from the respective posts. The fourth post opens Check-in, resets
   retries, hints and mistakes, and schedules a full cycle. A new hint must
   leave that deadline intact until completion. Finish with a hint for 7–10
   days, then complete a clean check-in for 21–30 days.
6. With a visible reminder, wait for the lock to complete and inspect the shade and
   `cmd notification list`. Neither `lockem.combo_reminder` nor
   `lockem.boot_escape` should remain. Other Shell tags should survive.
   On Android 10, which lacks `cmd notification list`, inspect the shade or the
   active records in `dumpsys notification`. Confirm `reminder_due=0` with the
   same retry deadline. Reboot while locked and confirm no delivery. Verify
   successful `lockem unlock` and uninstall clear the marker and both tags.
7. Disable in **Options → Combo check-in reminders** and save. Repeat using
   **Turn off reminders** during practice. Check `opt_combo_reminders=0`,
   cancellation, no more deliveries, and that the one-tap path preserves the
   switch and unrelated drafts. Verify manual practice remains available.
   Verify `disabled=1` survives restart. Re-enable, including while editing
   one combo, and confirm a new 7–10 day wait with the other success unchanged.
8. Reboot with a reminder visible. Verify the prompt, retry count and deadline
   survive, with no immediate repost. Restart only the daemon with a visible
   reminder and verify the existing notification is retained.
9. In host tests simulate a clock before 2025 and check there is no new history
   file until time is valid. Simulate forward and backward clock corrections
   over 24 hours and check the new deadline is 7–10 days away. Advance both
   real time and boot time together to confirm ordinary sleep preserves history.

## 3. Real device (Track B) — enforcing hardware

Reference device tested: **Pixel 9a / Android 17** — substitute your own. Repeat the
smoke run, then close what the VM couldn't:

- **SELinux:** collect real denials — `dmesg | grep 'avc: denied'` — for reading
  `/dev/input/*` (and the `EVIOCGRAB` ioctl during recording), and for the binder calls
  behind `cmd vibrator_manager` and `cmd lock_settings`. Extend `sepolicy.rule` with the
  exact types/classes from the denials (don't guess types).
- **Passive match on hardware buttons:** the daemon catches the combo from the live
  stream; incidental system reactions are tolerated. The temporary record grab really
  silences button reactions while recording.
- **Record handshake:** a single Record press runs exactly one grab (one
  `record: start` in the log), and a timed-out/empty capture must NOT wipe a good
  pattern (log shows `kept previous pattern`, config unchanged).
- **Vibration:** confirm a tight double buzz and check the log for `vibrate: ok via '…'`
  (the chain tries a single `cmd vibrator_manager synced -f waveform -a …` first, then
  falls back to two `oneshot` pulses).
- **Lockdown:** Verify a fresh install has `opt_lockdown=0` and an upgrade keeps
  an explicit `opt_lockdown=1`. When enabled, Lockem runs `cmd lock_settings require-strong-auth
  STRONG_AUTH_REQUIRED_AFTER_USER_LOCKDOWN`; verify the next unlock is forced to
  PIN/pattern (biometrics rejected) and that an already-off screen is not woken.
- Resolved on-device: `pm hide` does **not** remove the app from Settings → Apps (it
  stays listed as "Disabled" and re-enablable), so lockem first uses
  `pm disable`, which removes it. Still verify real recents-card removal and Private
  Space `am stop-user -f`.
- `pm disable` passes from the root daemon; the `disable-user` fallback is only hit when
  a build rejects the DISABLED state for user 0.
- Boot-escape timing: which keys the firmware grabs on early boot, and how long the
  startup window needs to be to reliably catch a held Volume-Up.
- Which combos the system intercepts (screenshot / power-menu / SOS), to confirm the
  WebUI warnings.
