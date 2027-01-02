#!/usr/bin/env bash
# Use a private, disposable AVD. Never target a connected phone or an existing AVD.
set -Eeuo pipefail
# shellcheck source=tests/android_lib.sh
source tests/android_lib.sh
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platform-tools" "emulator" "system-images;android-34;default;x86_64" >/dev/null
ramdisk="${ANDROID_HOME:?}/system-images/android-34/default/x86_64/ramdisk.img"
test -s "$ramdisk"
# sdkmanager installs adb here even when the runner does not add it to PATH.
export PATH="$ANDROID_HOME/platform-tools:$PATH"
test -x "$ANDROID_HOME/platform-tools/adb" || fail "SDK platform-tools/adb is missing"
port=5582
export ANDROID_SERIAL="emulator-$port"
devices=$(adb devices)
if grep -q "^${ANDROID_SERIAL}[[:space:]]" <<< "$devices"; then fail "port $port already in use"; fi
work=$(mktemp -d)
export ANDROID_AVD_HOME="$work/avd"
emu_pid=
finish() {
  local rc=$?
  trap - ERR
  set +e
  if (( rc )); then
    tail -40 "$work/emulator.log"
    timeout 10 adb shell "getprop sys.boot_completed; tail -30 $log; logcat -b crash -d -t 25"
  fi
  if [[ -n $emu_pid ]]; then kill "$emu_pid"; wait "$emu_pid"; fi
  rm -rf "$work"
  exit "$rc"
}
trap finish EXIT
trap 'echo "Magisk smoke failed at line $LINENO" >&2' ERR
cd "$work"
mkdir -p "$ANDROID_AVD_HOME/lockem.avd" tools
printf 'path=%s/lockem.avd\ntarget=android-34\n' "$ANDROID_AVD_HOME" > "$ANDROID_AVD_HOME/lockem.ini"
cat > "$ANDROID_AVD_HOME/lockem.avd/config.ini" <<'AVD'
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

wait_boot() {
  timeout 180 adb wait-for-device
  [[ $(device getprop ro.boot.qemu) == 1 && $(device getprop ro.build.version.sdk) == 34 ]]
  adb root
  timeout 45 adb wait-for-device
  [[ $(device id -u) == 0 ]]
  # shellcheck disable=SC2016 # Query guest properties inside the emulator.
  timeout 180 adb shell 'until [ "$(getprop sys.boot_completed)" = 1 ] && [ "$(getprop sys.user.0.ce_available)" = true ]; do sleep 1; done'
  [[ $(device getenforce) == Enforcing ]]
  device pm path com.android.settings | grep '^package:'
  device pidof system_server
  device pidof com.android.systemui
}

launch() {
  local start=$SECONDS
  "$ANDROID_HOME/emulator/emulator" @lockem -port "$port" -no-snapshot -no-window -no-audio \
    -no-boot-anim -gpu swiftshader_indirect -camera-back none "$@" >>emulator.log 2>&1 &
  emu_pid=$!
  wait_boot
  kill -0 "$emu_pid"
  echo "Boot seconds $((SECONDS-start))"; device uname -r
}

# Patch a copy of the stock ramdisk with Magisk's own AVD integration script.
curl -fsSL --retry 3 https://github.com/topjohnwu/Magisk/releases/download/v31.1/Magisk-v31.1.apk -o magisk.apk
curl -fsSL --retry 3 https://raw.githubusercontent.com/topjohnwu/Magisk/v31.1/scripts/avd_patch.sh -o avd_patch.sh
sha256sum -c <<'HASHES'
89cefac0a318afa39fb3880c45c87b036c05bc1ebf02a7a715b7f8d7c26ac6e7  magisk.apk
ded1e6c39c2061ba112f1cd24b6c50811a987063d809a7502171e4fc1c8e877e  avd_patch.sh
HASHES
for name in magisk magiskboot magiskinit init-ld magiskpolicy busybox; do
  unzip -p magisk.apk "lib/x86_64/lib$name.so" > "tools/$name"
done
unzip -p magisk.apk assets/util_functions.sh > tools/util_functions.sh
launch
  if device command -v magisk; then exit 1; fi
adb push tools/. "$ramdisk" avd_patch.sh /data/local/tmp/
device 'cd /data/local/tmp && mkdir -p /data/adb/magisk &&
  cp magisk* busybox init-ld util_functions.sh /data/adb/magisk/ &&
  chmod 755 /data/adb/magisk/* && sh avd_patch.sh ramdisk.img && sync'
adb pull /data/local/tmp/ramdisk.img.magisk patched.img
adb emu kill
wait "$emu_pid"
emu_pid=
launch -ramdisk "$work/patched.img" -feature -SystemAsRoot
[[ $(device magisk -V) == 31100 ]]
echo "Magisk version $(device magisk -V)"
