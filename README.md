# lockem

A Magisk / KernelSU / APatch module that **hides and disables selected apps on a
hardware-button combo**, and restores them on an unlock combo. The daemon is
portable C that uses only stock `pm` / `cmd` / `am` and reads evdev generically, so
it is meant to run on any rooted Android device, across root managers.

**Combo check-in reminders are on by default**, including on upgrades. On Android
10+ they arrive through Android’s **Shell** notification channel and can reveal
that Lockem is installed. Turn them off in **Options → Combo check-in reminders**
and save, or tap **Turn off reminders** during a check-in. No companion APK is needed.

## Compatibility

The minimum is **Android 8.0 (API 26)** on arm64 or x86_64, the binary target in `src/jni/Application.mk`.
**Android 10+ (API 29)** is recommended for `cmd role` and `cmd lock_settings`.
Private Space requires **Android 15+ (API 35)** and a supported user 0 profile.
Root and access to evdev are required. ROM support for individual commands varies.

> So far it has been **tested on a Pixel 9a running Android 17** (physical device) and
> on a **rooted Android emulator (Google APIs, 16 KB pages)** for the functional logic —
> other devices and Android versions *should* work but are unverified. A few behaviors are
> inherently device-dependent (see [docs/RISKS.md](docs/RISKS.md) and
> [docs/TESTING.md](docs/TESTING.md)): biometric lockdown, recents-card removal,
> Private Space, vibration path, and which keys the firmware grabs on early boot.
> Reports and PRs from other devices are welcome.

> **It's privacy, not a vault.** lockem hides apps from a glance or a
> grabbed-unlocked phone — not from forensics or someone technical with your device.

---

## What it protects against

lockem is about **privacy from a glance, not security from an attacker.** It helps when:

- someone picks up your unlocked phone and scrolls around,
- a person looks over your shoulder,
- you hand your phone over and don't want certain apps noticed in the app drawer,
  Settings, or recents.

It does **not** keep your apps safe from someone technical who has your device, or from
forensic tools. Your phone is rooted with an unlocked bootloader, and lockem stores your
combo and hidden-apps list in plain text — so anyone who can get deep enough into the
phone can simply undo the hiding or read the combo.

There's an honest trade-off built in: **every way you can get back in is also a way
someone else holding your phone could undo lockem.** You can't have both. lockem buys
everyday privacy, not a vault.

The full threat model and the recovery routes are in **[docs/RISKS.md](docs/RISKS.md)** —
read it before you rely on lockem.

## How it works

You pick which apps to hide and record two button combos — one to **lock** (hide the
apps) and one to **unlock** (bring them back). A small background service watches your
Power and Volume buttons and acts when it sees a combo:

- **Lock** disables each chosen app so it disappears from the launcher, from Settings,
  and from recents. Optional extras: vibrate, lock Private Space, force a PIN on the next
  unlock (lockdown), hide Developer Options, and run a **custom command** you supply.
- **Unlock** brings every chosen app back.

What keeps it safe to run:

- Both auto-lock options start off. With either enabled, the first valid screen
  reading establishes a baseline. Lockem checks again every 15 seconds, about
  500 ms after a Power release, and at the sleep timeout. A short screen-off
  period between checks can go unnoticed. A timeout during suspend can lock
  apps on wake. A successful Power combo lock skips the duplicate auto-lock
  and custom command while the same lock is still in effect.
- **It only listens** to your buttons in normal use (it takes them over only while you're
  recording or practicing a combo), so it can't get stuck intercepting your presses; if the service
  crashes, the feature just stops until the next restart.
- The WebUI excludes core Android packages and the launcher and dialer it can
  identify when loading the list. If either role is unknown, the WebUI asks
  you to check your selection before saving new apps. Keyboards and VPN apps
  are selectable.
  The daemon trusts the saved list, even after a change of defaults.
  The WebUI requires confirmation for system apps and root managers.

> Under the hood: lock runs `pm disable` (falling back to `pm disable-user`) + `pm hide` +
> `am force-stop --user 0` per app; unlock runs `pm unhide` + `pm enable`. Hidden state lives in
> `package-restrictions.xml`. Rebooting before Android finishes writing that file
> can lose recent changes. More detail is in
> [docs/RISKS.md](docs/RISKS.md) and [docs/TESTING.md](docs/TESTING.md).

### Combos are recipes

A combo is an **ordered recipe of tokens**:

- `click:KEY` — quick press-and-release
- `hold:KEY` — held past the threshold (`hold_ms`, default 500 ms)
- `press:KEY` … `unpress:KEY` — hold one key down while actuating others under it
  (for parallel presses; raises entropy)

Keys: `KEY_POWER`, `KEY_VOLUMEUP`, `KEY_VOLUMEDOWN`. Example:
`click:KEY_VOLUMEUP,click:KEY_VOLUMEUP,hold:KEY_VOLUMEDOWN`.

**Timing.** Enter the whole recipe in one go: each step must follow the previous within
~4 s — a longer idle gap resets the in-progress match and you start over (so pressing
one button now and the rest much later is *not* counted). `hold_ms` (default 500 ms) is
the click-vs-hold threshold. The 4 s reset window is a fixed constant.

⚠️ Avoid **Power + Volume-Down** — Android screenshots on it (lands in your gallery).

---

## Install

1. Build the module zip (see **Build**) or download a release.
2. Install the module zip (`lockem-<version>.zip`) through your root manager's app
   (Magisk / KernelSU / APatch).
3. Reboot.
4. Open the **WebUI**: tap the module's **Action** button in your root manager. Magisk
   and APatch don't render a module's WebUI themselves, so `action.sh` hands off to a
   standalone renderer (KsuWebUI / WebUI X), installing **KsuWebUI** if none is present.
   Auto-install uses [KsuWebUI Standalone v1.0-59](https://github.com/KOWX712/KsuWebUIStandalone/releases/tag/v1.0-59).
   `action.sh` checks the downloaded APK against SHA-256
   `fc41e78215c18b21bfa0a675952137ffc52f9844f929bc80070a0f163f637034`
   before installation. If download, verification or installation fails, it removes
   the temporary APK and opens Releases for manual installation.

The installer lays out `/data/adb/lockem/` (config, `packages.list`, `ctl/`), picks the
right-ABI daemon for your device, and never clobbers an existing config on upgrade.

**Updates.** `module.prop` ships an `updateJson`, so once a new version lands in `update.json`
on `main` (CI then publishes that release) your root manager shows an in-app **Update** for
the module (bump `versionCode` each release).

## Verifying the download

Release builds carry a [SLSA build-provenance attestation](https://docs.github.com/actions/security-guides/using-artifact-attestations)
generated by the release workflow. After downloading `lockem-<version>.zip` from the
[Releases](https://github.com/iamnalinor/lockem/releases) page, confirm it was built
by this repo's CI (and not tampered with) using the GitHub CLI:

```bash
gh attestation verify lockem-<version>.zip --repo iamnalinor/lockem
```

This checks the zip's digest against the signed provenance (source repo, commit, and
workflow that produced it). Attestations are also listed at
<https://github.com/iamnalinor/lockem/attestations>. GitHub also shows each release
asset's SHA-256 digest in the Releases UI. Note this is **supply-chain provenance** — it
proves where the zip came from, not a cryptographic signature of the installer itself.

## Usage

### WebUI

**Locking enabled** takes effect immediately and survives reboot. Off blocks the
lock combo, automatic locking and **Lock now** (including `lockem lock` and
`ctl/lock_now`). It leaves already hidden apps hidden. The daemon keeps listening
for **Unlock**. Its badge reports process status. Only the switch resumes locking.
**Save & apply** preserves the switch position, including after boot escape.
Changing the switch leaves unsaved edits alone.

Pick the apps to hide, record the lock/unlock combos (or build them by hand without
pressing anything), toggle options, then **Save & apply**. Record only changes the
draft. Refresh reads the saved list when there are no edits. Refresh and Show system
apps preserve unsaved checks except entries the WebUI now excludes. After changing
the launcher or dialer, refresh the list and save your changes. Use distinct combos of
up to 32 actions, at most 256 packages and up to 511 UTF-8 bytes per custom command.

**Unlock first before removing apps from the list.** `packages.list` is the only
source for recovery. Unlock unhides and enables every listed package, even those
disabled before lock. The WebUI normally blocks removals until unlock succeeds.
If a package read fails, refresh the list before saving.

If **Unlock now** repeatedly fails for an app, check the log first. To give up
recovery for that app, deselect it, confirm the listed package names and tap
**Save & apply**. **The removed apps may stay hidden.** Tap **Unlock now**
again to finish recovery for the remaining apps.

The strip shows button presses as you record or practice. **Options → Where your
buttons are** changes the drawing immediately and remembers the choice in this
WebUI. **Auto** uses the manufacturer or brand. It puts Power above volume for
Google, splits the buttons for OnePlus, Oppo and Realme, and puts volume above
Power otherwise. You can also change the layout under the practice strip.

### Combo check-in

After saving both combos, open **Combos → Practice combos** anytime or open the
WebUI after a reminder arrives.
Tap **Start**, wait for the yellow strip, then enter the saved Lock combo.
A green strip confirms the match. Tap **Continue to unlock combo** and enter
Unlock. A red strip shows your own attempt. Tap **Try again** to repeat it.
Practice uses the same hold threshold as normal use.
While listening, Lockem grabs the keys and skips app actions and custom commands.
**Stop** releases the keys. **Forgot? Show combo** reveals just the current saved
recipe. **Not now** dismisses the prompt for now. **Turn off reminders** saves
only that option, preserving drafts and the locking switch.

- Each cycle picks a random daytime moment (`due_at`, **10:00–21:00** local time)
  **7–10 days** ahead after setup or re-enabling reminders. A changed combo or
  a check-in completed with a mistake or hint uses the short interval too.
  A clean check-in or using both combos in real life can extend it to **21–30 days**.
- Delivery and retries require **10:00–21:00** local time, unlocked apps and no
  boot-escape pause (no awake-screen check, so a reminder waits in your shade).
  Each successful post schedules the next attempt, first **1 day**, then **3 days**,
  then **7 days** later. The fourth post starts a full cycle without recording
  a successful practice. A hint or mistake leaves a pending retry in place.
- Swiping away a reminder or rebooting leaves the schedule intact. The WebUI
  still opens Check-in, even after the fourth post. Tap **Not now** to return
  to Settings and dismiss the notification. If a repeat is already due, this
  skips that slot. Locking or boot escape also clears the prompt.
- The daemon waits for a valid date before starting the schedule. A clock
  correction of more than a day while it is running starts a fresh 7–10 day
  interval. Normal sleep and time zone changes do not reset it.
- Lockem stops pending posts before hiding apps. It then applies the selected
  system options and cancels both notifications before running the custom lock
  command. The lock marker suppresses posts until restoration succeeds.
  After upgrading from a version without this marker and with a saved app list,
  unlock once to establish that the apps are available.
- On supported builds, tapping a notification opens the installed KsuWebUI or
  WebUI X renderer. If neither is installed or the intent fails, open the module
  manually. Android versions below 10 and builds without notification removal
  support still offer practice inside the WebUI.

### CLI (`lockem`, on PATH in any root shell)

```
lockem unlock                 # restore ALL packages — self-contained, no daemon needed
lockem lock                   # signal the daemon to lock now
lockem stop                   # stop daemon and prevent restarts until re-enabled
lockem reload                 # re-read config
lockem status                 # daemon up? which packages?
lockem log [N]                # tail the daemon log (default 200 lines)
lockem record-lock-combo      # record and save directly to config (lock)
lockem record-unlock-combo    # record and save directly to config (unlock)
```

`lockem unlock` runs `pm unhide`/`pm enable` directly and does **not** need the daemon,
but Android package services must be available. It skips custom commands, prints
failed packages and exits nonzero on incomplete recovery. Saved Developer Options
are restored even after disabling that option. Failed restores retain `state` for retry.
Check `lockem log` for details. Package names and command output stay in
`/data/adb/lockem/lockem.log` (directory mode `0700`) without mirroring to logcat.

## Options

| Option | Effect |
|---|---|
| `opt_combo_reminders` | Daytime practice reminders via Shell, on by default |
| `opt_vibrate` | Double buzz on lock/unlock and one short pulse per practice match |
| `opt_private_space` | Lock Private Space (`am stop-user`) on lock |
| `opt_lockdown` | Require PIN or pattern on next unlock where supported. Off on new installs, unchanged on upgrade |
| `opt_disable_devopts` | Hide Developer Options on lock (**adb stays on** — recovery preserved) |
| `opt_autolock_screenoff` | Auto-lock when the screen turns off |
| `opt_autolock_timeout` | Auto-lock after N minutes of inactivity |

See `default-config` for every key and `docs/RISKS.md` for the risk of each.

## Recovery (forgot the combo?)

In order: unlock combo → **boot-combo escape** (hold Volume-Up while the daemon starts,
just after you unlock the lock screen on boot) → `adb shell su -c 'lockem unlock'` →
`lockem unlock` from any root shell → external root over `/data`. Full detail and the
threat model are in **[docs/RISKS.md](docs/RISKS.md)**.

**Boot escape (`boot_escape`).** After boot completes the service waits for user 0’s
first credential unlock (AFU). Hold Volume-Up as you enter the PIN and keep holding
during daemon startup. The default window is six seconds, clamped to 2–30 seconds.
Emergency recovery skips `unlock_cmd`, restores the list and saved Developer Options,
and creates `/data/adb/lockem/paused`. Lock combos, automatic locking and `lockem lock`
stay paused across restarts. An amber notice explains the pause under the switch.
Successful recovery also posts a Shell notification where supported, independently
of the practice option. Review and save your settings while paused, then turn
**Locking enabled** on to resume and clear the notice.

**Emergency stop.** `lockem stop` sets `/data/adb/lockem/disable` and waits for exit.
Creating that file directly also stops a running daemon within five seconds and
prevents supervisor restarts. Stop leaves hidden apps hidden. Run `lockem unlock`
to restore them. To start again, remove the `disable` file and reboot.

Removing the module runs `uninstall.sh` (best-effort unhide+enable of all packages +
restore Developer Options). The reliable rollback is to run `lockem unlock` on a live
system **before** removing the module. An incomplete uninstall keeps the recovery
files in `/data/adb/lockem/`.

## Build

Needs an Android NDK (r26+). Point `ANDROID_NDK_HOME` at it (or set `ANDROID_SDK_ROOT`,
which has `ndk/<version>`). For notifications and app labels/icons, include a JDK,
Android SDK platform and build-tools (`d8`) under `ANDROID_SDK_ROOT`. Confirm that
the build produces `bin/labeldump.dex`. Without it, Android notifications are
disabled because the daemon cannot remove them reliably.

```bash
bash build.sh    # -> bin/lockemd-arm64, bin/lockemd-x86_64
bash pack.sh     # -> dist/lockem-<version>.zip
```

Host tests (GCC, Bash and Node.js 18+, no device/NDK needed):

```bash
bash tests/run_tests.sh   # gcc + AddressSanitizer/UBSan
```

Testing on an emulator and on the phone is covered in **[docs/TESTING.md](docs/TESTING.md)**.

## Layout

```
module.prop customize.sh service.sh uninstall.sh sepolicy.rule default-config
bin/lockemd-{arm64,x86_64}      # built daemon (not committed)
system/bin/lockem              # CLI (POSIX sh)
webroot/                       # WebUI (index.html, strip.js, app.js, style.css)
src/                           # daemon sources (C) + jni/ build files
tests/                         # host unit tests
build.sh pack.sh               # build + package
```

## License

MIT © iamnalinor. See [LICENSE](LICENSE).
