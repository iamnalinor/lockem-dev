#!/usr/bin/env bash
# Boots a private Android 14 emulator with Magisk and runs a command against it. context/e2e.md
# The command finds the Magisk app in $MAGISK_APK.
# Usage: e2e/magisk.sh COMMAND [ARGUMENT]...
set -Eeuo pipefail

image='system-images;android-34;default;x86_64'
port=5554
version=31.1
version_code=31100
release=https://github.com/topjohnwu/Magisk/releases/download/v$version
sources=https://raw.githubusercontent.com/topjohnwu/Magisk/v$version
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
export MAGISK_APK="$work/magisk.apk"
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

# Pinned: both run as root on the emulator.
curl -fsSL --retry 3 "$release/Magisk-v$version.apk" -o "$MAGISK_APK"
curl -fsSL --retry 3 "$sources/scripts/avd_patch.sh" -o "$work/avd_patch.sh"
sha256sum -c <<HASHES
89cefac0a318afa39fb3880c45c87b036c05bc1ebf02a7a715b7f8d7c26ac6e7  $MAGISK_APK
ded1e6c39c2061ba112f1cd24b6c50811a987063d809a7502171e4fc1c8e877e  $work/avd_patch.sh
HASHES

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
    -no-boot-anim -gpu swiftshader_indirect -camera-back none "$@" >>"$out/emulator.log" 2>&1 &
  emulator_pid=$!
  wait_for_boot
  echo "Android booted in $((SECONDS - start)) s"
}

# The files Magisk keeps in /data/adb/magisk, where its app and its boot scripts look for them.
mkdir "$work/files"
for name in magisk magiskboot magiskinit magiskpolicy init-ld busybox; do
  unzip -p "$MAGISK_APK" "lib/x86_64/lib$name.so" >"$work/files/$name"
done
for name in util_functions.sh boot_patch.sh addon.d.sh; do
  unzip -p "$MAGISK_APK" "assets/$name" >"$work/files/$name"
done

# The first start is the stock image: Magisk's own script patches a copy of its ramdisk there.
start_emulator
if device command -v magisk; then
  fail 'the stock image already has Magisk'
fi
adb root
timeout 60 adb wait-for-device
adb push "$work/files/." "$work/avd_patch.sh" "$ANDROID_HOME/system-images/android-34/default/x86_64/ramdisk.img" \
  /data/local/tmp/
device 'cd /data/local/tmp && mkdir -p /data/adb/magisk &&
  cp magisk* busybox init-ld util_functions.sh boot_patch.sh addon.d.sh /data/adb/magisk/ &&
  chmod 755 /data/adb/magisk/* &&
  sh avd_patch.sh ramdisk.img && sync'
adb pull /data/local/tmp/ramdisk.img.magisk "$work/ramdisk.img"
adb emu kill
wait "$emulator_pid"
emulator_pid=

# The same data partition, the patched ramdisk. A reboot inside the emulator keeps it.
start_emulator -ramdisk "$work/ramdisk.img" -feature -SystemAsRoot

[[ $(device magisk -V) == "$version_code" ]] || fail "Magisk is not $version_code"
echo "Magisk: $(device magisk -V)"
[[ $(device getenforce) == Enforcing ]] || fail 'SELinux is not Enforcing'
echo "SELinux: $(device getenforce)"
for animation in window_animation_scale transition_animation_scale animator_duration_scale; do
  device settings put global "$animation" 0
done
device settings put system screen_off_timeout 1800000

"$@"
