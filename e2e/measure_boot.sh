#!/usr/bin/env bash
# Usage: e2e/measure_boot.sh API. Temporary, for the snapshot decision of step 1.
set -Eeuo pipefail

api=$1
image="system-images;android-$api;default;x86_64"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
export ANDROID_AVD_HOME=$HOME/.android/avd
export ANDROID_SERIAL=emulator-5554

now() { date +%s; }

report() {
  echo "MEASURE api=$api $*"
}

boot() {
  local start limit
  start=$(now)
  limit=$((SECONDS + 600))
  emulator -avd measure -port 5554 -no-window -gpu swiftshader_indirect -no-audio -no-boot-anim \
    -camera-back none "${@:2}" >"emulator-$1.log" 2>&1 &
  emulator_pid=$!
  until [[ $(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]] &&
    adb shell pm path android >/dev/null 2>&1; do
    ((SECONDS < limit))
    sleep 1
  done
  report "$1: $(($(now) - start)) s"
}

stop() {
  adb emu kill >/dev/null
  wait "$emulator_pid" || true
}

start=$(now)
yes | sdkmanager platform-tools emulator "$image" >/dev/null || true
report "download of emulator and image: $(($(now) - start)) s"
report "image on disk: $(du -sm "$ANDROID_HOME/system-images/android-$api" | cut -f1) MB"

if [[ -d $ANDROID_AVD_HOME/measure.avd ]]; then
  report "AVD restored from cache"
  boot "boot from the cached snapshot" -snapshot measured -no-snapshot-save
  grep -iE 'snapshot' "emulator-boot from the cached snapshot.log" || true
  stop
  boot "cold boot of the cached AVD" -no-snapshot
  stop
else
  echo no | avdmanager create avd --force -n measure -k "$image" >/dev/null
  boot "first cold boot" -no-snapshot-load
  start=$(now)
  adb emu avd snapshot save measured
  report "saving the snapshot: $(($(now) - start)) s"
  stop
  boot "boot from the local snapshot" -snapshot measured -no-snapshot-save
  grep -iE 'snapshot' "emulator-boot from the local snapshot.log" || true
  stop
fi
report "AVD on disk: $(du -sm "$ANDROID_AVD_HOME" | cut -f1) MB"
