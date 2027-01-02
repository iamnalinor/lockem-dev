# boot.sh <api> <check>: starts a private emulator and runs one check against it.
set -euo pipefail
api=$1 check=$2
cd "$(dirname "$0")"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
sdk=$ANDROID_HOME/cmdline-tools/latest/bin
pkg="system-images;android-$api;default;x86_64"
"$sdk/sdkmanager" emulator platform-tools "$pkg" >/dev/null
export ANDROID_AVD_HOME=$RUNNER_TEMP/avd
mkdir -p "$ANDROID_AVD_HOME"
echo no | "$sdk/avdmanager" create avd -n lab -k "$pkg" >/dev/null
"$ANDROID_HOME/emulator/emulator" @lab -no-window -no-snapshot -no-audio -no-boot-anim -gpu swiftshader_indirect -camera-back none -memory 3072 -port 5582 >boot.log 2>&1 &
pid=$!
export ANDROID_SERIAL=emulator-5582
trap 'kill "$pid" 2>/dev/null || true' EXIT
timeout 90 adb wait-for-device
timeout 200 adb shell 'until [ "$(getprop sys.boot_completed)" = 1 ] && [ "$(getprop sys.user.0.ce_available)" = true ]; do sleep 1; done'
# First boot goes on settling after the flag: wait until a launcher actually has focus.
timeout 90 adb shell 'until dumpsys window | grep mCurrentFocus | grep -qi launcher; do sleep 1; done' || echo 'NOTE launcher never focused'
. ./lib.sh
[[ $(s getprop ro.boot.qemu) == 1 && $(s id -u) == 2000 && $(s getenforce) == Enforcing ]]
echo "API $(s getprop ro.build.version.sdk) $(s getprop ro.build.fingerprint)"
s id -Z
s settings put system screen_off_timeout 600000
. "./$check.sh"
