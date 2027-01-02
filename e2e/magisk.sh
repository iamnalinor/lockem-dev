#!/usr/bin/env bash
# Boots a private Android 14 emulator and runs a command against it. context/e2e.md
# Usage: e2e/magisk.sh COMMAND [ARGUMENT]...
set -Eeuo pipefail

image='system-images;android-34;default;x86_64'
port=5554
out=$PWD/e2e/out

fail() {
  echo "::error::$*" >&2
  exit 1
}

device() {
  adb shell "$@" </dev/null | tr -d '\r'
}

[[ ${GITHUB_ACTIONS:-} == true ]] || fail 'only for CI emulators'
(($#)) || fail 'usage: e2e/magisk.sh COMMAND [ARGUMENT]...'
export PATH="$ANDROID_HOME/platform-tools:$PATH"
export ANDROID_SERIAL="emulator-$port"
work=$(mktemp -d)
export ANDROID_AVD_HOME="$work/avd"
emulator_pid=
mkdir -p "$out"

finish() {
  local code=$?
  trap - EXIT
  set +e
  if ((code)); then
    tail -n 40 "$out/emulator.log"
    timeout 20 adb logcat -d -b all >"$out/logcat.txt"
  fi
  if [[ -n $emulator_pid ]]; then
    kill "$emulator_pid"
    wait "$emulator_pid"
  fi
  rm -rf "$work"
  exit "$code"
}
trap finish EXIT
trap 'echo "::error::e2e/magisk.sh failed at line $LINENO" >&2' ERR

"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" emulator platform-tools "$image" >"$out/sdkmanager.log"

mkdir -p "$ANDROID_AVD_HOME/lockem.avd"
printf 'path=%s/lockem.avd\ntarget=android-34\n' "$ANDROID_AVD_HOME" >"$ANDROID_AVD_HOME/lockem.ini"
cat >"$ANDROID_AVD_HOME/lockem.avd/config.ini" <<'AVD'
AvdId=lockem
abi.type=x86_64
hw.cpu.arch=x86_64
hw.cpu.ncore=2
hw.ramSize=3072
hw.keyboard=yes
hw.lcd.width=720
hw.lcd.height=1280
hw.lcd.density=320
image.sysdir.1=system-images/android-34/default/x86_64/
tag.id=default
disk.dataPartition.size=3G
AVD

# The conditions are polled inside the emulator, so that a slow adb does not count.
wait_for_boot() {
  timeout 180 adb wait-for-device
  # shellcheck disable=SC2016 # The emulator expands it.
  timeout 240 adb shell 'until [ "$(getprop sys.boot_completed)" = 1 ] &&
    [ "$(getprop sys.user.0.ce_available)" = true ] &&
    dumpsys window | grep mCurrentFocus | grep -qi launcher; do sleep 1; done'
}

start_emulator() {
  local start=$SECONDS
  "$ANDROID_HOME/emulator/emulator" @lockem -port "$port" -no-snapshot -no-window -no-audio \
    -no-boot-anim -gpu swiftshader_indirect -camera-back none >>"$out/emulator.log" 2>&1 &
  emulator_pid=$!
  wait_for_boot
  echo "Android booted in $((SECONDS - start)) s"
}

start_emulator

[[ $(device getenforce) == Enforcing ]] || fail 'SELinux is not Enforcing'
echo "SELinux: $(device getenforce)"
for animation in window_animation_scale transition_animation_scale animator_duration_scale; do
  device settings put global "$animation" 0
done
device settings put system screen_off_timeout 1800000

"$@"
