#!/usr/bin/env bash
# Installs the dev APKs on a CI emulator and opens each from its launcher entry.
# Usage: e2e/smoke.sh APK PACKAGE [APK PACKAGE]...
set -Eeuo pipefail

activity=dev.nalinor.lockem.MainActivity
out=e2e/out

fail() {
  echo "::error::$*" >&2
  exit 1
}

device() {
  adb shell "$@" </dev/null | tr -d '\r'
}

collect() {
  adb logcat -d >"$out/logcat.txt" || true
  adb exec-out screencap -p >"$out/last-screen.png" || true
}

# Android shortens package/package.Activity to package/.Activity.
full_name() {
  local name=$1
  echo "${name/\/./\/${name%%/*}.}"
}

# The activity Android reports as resumed, in full.
resumed() {
  local dump line
  dump=$(device dumpsys activity activities)
  line=$(grep -m 1 -E 'ResumedActivity[:=] *ActivityRecord' <<<"$dump") || return 1
  line=$(grep -oE '[a-zA-Z0-9_.]+/[a-zA-Z0-9_.]+' <<<"$line") || return 1
  [[ $(full_name "$line") == "$1/$activity" ]]
}

wait_until() {
  local limit=$((SECONDS + 60))
  until "$@"; do
    ((SECONDS < limit)) || fail "timed out waiting for: $*"
    sleep 1
  done
}

[[ ${GITHUB_ACTIONS:-} == true ]] || fail 'only for CI emulators: this installs apps'
mkdir -p "$out"
adb wait-for-device
trap collect EXIT
page=$(device getconf PAGESIZE)
[[ $page == "${EXPECT_PAGESIZE:-4096}" ]] || fail "page size is $page"
device input keyevent KEYCODE_WAKEUP
device wm dismiss-keyguard
adb logcat -c

while (($#)); do
  apk=$1
  package=$2
  shift 2
  adb install -t "$apk"
  launcher=$(device cmd package resolve-activity --brief -a android.intent.action.MAIN \
    -c android.intent.category.LAUNCHER "$package" | tail -n 1)
  [[ $(full_name "$launcher") == "$package/$activity" ]] || fail "$package: launcher entry is '$launcher'"
  started=$(device am start -W -n "$launcher")
  grep -Fq 'Status: ok' <<<"$started" || fail "$package did not start: $started"
  wait_until resumed "$package"
  adb exec-out screencap -p >"$out/$package.png"
  crashes=$(adb logcat -d -b crash)
  ! grep -Fq "Process: $package" <<<"$crashes" || fail "$package crashed: $crashes"
  device pidof "$package" >/dev/null || fail "$package is not running"
  echo "PASS: $package installs and opens"
done
