# lockem — what it protects, what it risks, and how to get back in

Read this before you install lockem and start hiding apps. It's deliberately
blunt. lockem is a root module that hides apps behind a hardware-button combo —
this page is about what that actually protects you from, what it can't, the risks
of running it, and (most importantly) **how you get back in if you lock yourself
out.**

The minimum is **Android 8.0 (API 26)** on arm64 or x86_64, the binary target in `src/jni/Application.mk`.
**Android 10+ (API 29)** is recommended for `cmd role` and `cmd lock_settings`.
Private Space requires **Android 15+ (API 35)** and a supported user 0 profile.
Root and access to evdev are required. ROM support for individual commands varies.

## 1. Threat model

The short version is in the [README](../README.md#what-it-protects-against): lockem is
**concealment, not encryption** — it defends against casual snooping (a grabbed unlocked
phone, a shoulder-surfer, a glance through the app drawer / Settings / recents), not
against someone technical with your device or forensic tools.

Why that limit is fundamental, not a bug we can fix:

- your bootloader is unlocked (that's what makes root possible at all),
- your combo and hidden-apps list are stored **in plaintext** under `/data/adb/lockem/`,
- there's no at-rest encryption, and hidden apps stay enumerable as root
  (`pm list packages -d` / `-a`, or `dumpsys package` → `hidden=true`).

So anyone who can reach your data as root can read the combo or undo the hiding directly.
And the core trade-off is unavoidable: **any recovery path open to you is also a rollback
path for whoever holds the phone.** You can't have both "the owner can always get back in"
and "an attacker can never undo it" while the secret is plaintext and the bootloader is
open. lockem buys privacy from everyday snooping, not security against a determined
adversary.

## 2. Risks of installing the module

- **It's a root module.** In general a misbehaving root module can break boot.
  Lockem starts its daemon after boot and the first unlock. The supervisor
  stops after eight rapid exits. This limits crash loops in the daemon.
  The module still depends on Magisk mounts, SELinux and your ROM.
- **Your combo and hidden list are plaintext.** See section 1. Don't treat lockem
  as a vault.
- **Lockdown on lock** is off on new installs. Upgrades keep your choice.
  When enabled on supported devices, it blocks fingerprint and face unlock
  until you enter your PIN or pattern. Make sure you know it before enabling.
- **Custom command** (optional): a shell command *you* supply that runs on
  lock/unlock. It runs exactly as written, with no safety checks. If you set it to
  run as **root**, a bad command can **brick the device or break boot** — only use
  root if you know exactly what the command does. Prefer the safer `shell` option.
- **App hiding is aggressive.** lockem fully disables each hidden app so it
  disappears from Settings → Apps entirely (not just from the launcher); unlocking
  re-enables it. Don't add system or critical apps — the WebUI excludes the obvious
  ones and makes you explicitly confirm before selecting a system/Magisk app.
- **Hiding Developer Options keeps adb on.** lockem deliberately leaves adb
  enabled so the adb recovery route below still works.

**Unlock first before removing apps from the list.** Unlock enables every entry in
`packages.list` regardless of its prior state. The WebUI checks for `locked` and
`unlocking` before dropping entries. This check is separate from the daemon’s
lock operation. Avoid starting a lock during a save. If a manual edit removes a
hidden app, add it back and retry Unlock. A failed `settings get` prevents a
Developer Options change. Failed restores keep `state` for another attempt.

After a partial **Unlock now**, you can explicitly remove failed entries from
recovery. This also allows removal of newly excluded apps that the same attempt
successfully restored. Other entries stay protected from removal. Forgetting a
package does not enable it. If needed, add it back to `packages.list` and retry
`lockem unlock`.

Only the WebUI filters core packages and the active launcher and dialer when
Android identifies them. The daemon accepts all syntactically valid package names
in the saved list, including old entries and manual edits. Check your list before
upgrading. A change of defaults takes effect in the picker on refresh. Existing
entries on disk change only when you save. Hiding your only keyboard may leave
you unable to type. VPN apps are selectable.

Android writes package restrictions asynchronously. A reboot immediately after
a lock or unlock can leave the prior package state on disk even when the Lockem
marker changed. Verify the actual app state after such a restart.

Force-stop targets user 0. Only an explicit
`android.os.usertype.profile.PRIVATE` profile belonging to user 0 is stopped.
With auto-lock enabled, Lockem checks power every 15 seconds, about 500 ms
after Power is released, and at the sleep timeout. It can miss a short sleep
between readings. An unknown reading at the deadline delays the next regular
check by 15 seconds. The timeout includes suspend and may fire on wake.

The root-only directory (`0700`) holds the full log, including
packages and custom command output. The daemon does not mirror it to logcat.
Recording and practice do not log recipes or button traces. During a WebUI
capture the daemon writes relative button times to `live_events` and deletes
it when capture ends. The final `record_result` can contain your attempt even
on a mismatch. Both files have mode `0600`. The WebUI removes its result after
reading it. A result can remain if the WebUI closes early. Keep that directory
private, including older logs and the configuration.

WebUI recordings remain drafts until **Save & apply**. CLI recordings save immediately.
If a renderer is missing, `action.sh` verifies the pinned KsuWebUI Standalone v1.0-59
APK against the SHA-256 in [README](../README.md#install). Failure opens Releases
for manual installation. Already installed renderers are outside this check.

### Notifications and practice

**Combo reminders are enabled by default**, including when an older config lacks
`opt_combo_reminders`. They use Android’s **Shell** notification channel and name
Lockem. Someone looking at the screen, notification history or a linked watch may
see them. Disable them in **Options → Combo check-in reminders → Save & apply**
or use **Turn off reminders** during practice. Both keep the current locking
switch position. The practice shortcut also leaves other edits unsaved.

- Manual Off suppresses new locks but keeps Unlock and practice available.
  `paused` records `reason=manual` or `reason=boot_escape`. Legacy empty files
  count as boot escape. Boot escape pauses reminders and has its own recovery
  notice until locking resumes. An awake screen can still show the keyguard.
- Lockem stops pending posts and creates the lock marker before hiding apps.
  Existing notifications can remain visible during package and system changes.
  Lockem attempts removal before the custom command, even if hiding fails.
  Failure to create the marker aborts hiding but still triggers cleanup.
  The helper normally has a 10-second timeout. Once the daemon detects a stop,
  listing and cancellation share three seconds. Failed removal is logged and
  pending markers are retained for another attempt.
  `locked` survives reboot. Unsuccessful package restoration retains suppression.
  Legacy installations with a saved list start suppressed until a successful unlock.
  Android or another notification listener may retain copies after cancellation.
- The module posts through `cmd notification post`. AOSP provides no matching
  cancel command. The native launcher opens the module’s read-only DEX,
  clears supplementary groups and switches to Shell (UID and GID 2000) before
  starting `app_process`. It passes the open file descriptor so the module
  directory stays private. The helper looks up the current notification IDs
  for just these two Shell tags and verifies removal. No companion app,
  notification listener or network connection is involved. If the helper fails
  its preflight, Lockem skips posting. ROM restrictions or a service failure can
  prevent delivery, intent launch or removal. Test the notification shade on
  your device before relying on this feature.
- The daemon stores verification times, `due_at`, interval, hint/mistake flags,
  prompt, retry count and disabled state in `/data/adb/lockem/reminders` (mode
  `0600`). Confirmed posts schedule repeats. Swiping or rebooting leaves the
  Check-in prompt active until you tap **Not now**, finish practice, refresh
  the cycle through live use, disable reminders, lock or use boot escape.
  Re-enabling starts a 7–10 day wait if the daemon saw the disabled setting.
  A full off/on sequence while stopped can go unnoticed. Before clock sync,
  a pending enable can also be lost if the daemon restarts before recording it.
  Scheduling waits for 1 January 2025 UTC or later. Clock corrections larger
  than a day while running reset the schedule, so recorded dates can change.
- Practice uses the saved recipes and hold threshold. Wait for the listening
  prompt. Volume and power keys are grabbed only during capture. Stop or wait
  for timeout to release them. A recipe becomes visible if you ask for a hint.

## 3. If you hide Magisk + the WebUI — read this first

lockem's settings screen (where you'd normally turn it off or change the combo)
**lives inside your root manager's WebUI** (KsuWebUI / KernelSU / MMRL). You *can*
add the Magisk/KernelSU manager app and the WebUI host to lockem's hide list — but
understand what that costs you:

- Once they're hidden and locked, **there is no in-app off switch anymore.** You
  can't open lockem's settings to disable it, because the screen you'd use is
  itself hidden.
- The manager app being disabled also means a **new** root-permission prompt can't
  appear, so any app asking for root for the first time gets denied until you
  unlock. Root that was already granted (lockem itself, and adb if you
  pre-authorized it) keeps working.

So if you hide Magisk + the WebUI, the **only** ways back are the recovery routes
in section 4 — the unlock combo restores the manager and WebUI along with
everything else. Don't hide them unless you've got at least one recovery route you
trust set up and tested.

**Recommendation:** instead of hiding the manager app *through lockem*, use your
root manager's own built-in hide (Magisk's "repackage / random name"). That hides
the app without breaking your root grants and without trapping you out of the
settings. Treat hiding the manager/WebUI via lockem as an advanced, opt-in choice.

## 4. Getting back in (recovery), in order

Try these top to bottom — the first one is the normal path.

1. **Unlock combo** — the intended way. It restores **everything**, including the
   Magisk manager and WebUI if you hid them, so your settings come back.
2. **Boot-combo escape (`boot_escape`)** — after boot completes and user 0 first
   unlocks with a PIN or other credential (AFU), hold **Volume-Up** while the daemon
   starts. The window defaults to 6 seconds and is clamped to 2–30 seconds. Recovery
   skips `unlock_cmd`, restores listed packages and saved Developer Options and sets
   `/data/adb/lockem/paused`. Combo, automatic and manual locks stay paused even
   after reboot. Check the log for failed restores and save any edits while paused.
   Only turning on **Locking enabled** resumes locking.
3. **Pre-authorized adb** — `adb shell su -c 'lockem unlock'`, if you granted root
   to adb ahead of time and adb is on.
4. **Any root shell** — `lockem unlock`. It's self-contained and works even if the
   background daemon is dead, provided Android services are available. Failures
   return a nonzero status. Check the affected packages and retry.
5. **External root over `/data`** — if the daemon won't even start, boot a
   root-capable image via `fastboot boot <img>` (a rooted GSI/recovery — **not**
   re-flashing the same patched boot image, which just reproduces the problem) and
   then run `lockem unlock`, read the plaintext combo, or delete the module. The
   exact image is device-specific.

### Turning the module off completely

- From adb or recovery: `touch /data/adb/modules/lockem/disable` (or delete the
  `/data/adb/modules/lockem` folder), then reboot.
- For a live emergency stop, run `lockem stop` or `touch /data/adb/lockem/disable`.
  The daemon releases any grab and stops within five seconds. The supervisor exits.
  Apps stay hidden. Run `lockem unlock` independently. Remove the `disable` file and
  reboot to restart the daemon. A disabled daemon cannot perform boot escape.
- Before uninstalling, run `lockem unlock` on a live phone and check its exit status.
  Uninstall also attempts rollback, but Android services may be unavailable.
  On failure it preserves `packages.list` and `state` under `/data/adb/lockem/`.
  Keep those files for recovery. Reinstalling the module can restore the CLI.

## 5. Before you experiment

- Back up your boot / `init_boot` image first — standard hygiene for a rooted
  phone. lockem never touches boot itself, but you want a way back regardless.
- Make sure at least one recovery route works for you **before** you hide the
  Magisk manager or the WebUI: know your lock-screen PIN (for the boot-combo
  escape), or pre-authorize adb root. Don't rely solely on a route you've never
  tested.
