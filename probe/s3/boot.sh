# boot.sh <api> <check> [image]: starts a private emulator and runs one check against it.
set -euo pipefail
api=$1 check=$2 image=${3:-default}
cd "$(dirname "$0")"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
sdk=$ANDROID_HOME/cmdline-tools/latest/bin
pkg="system-images;android-$api;$image;x86_64"
"$sdk/sdkmanager" emulator platform-tools "$pkg" >sdk.log 2>&1 || { tail -5 sdk.log; exit 1; }
export ANDROID_AVD_HOME=$RUNNER_TEMP/avd
mkdir -p "$ANDROID_AVD_HOME"
echo no | "$sdk/avdmanager" create avd -n lab -k "$pkg" >avd.log 2>&1 || { tail -5 avd.log; exit 1; }
export ANDROID_SERIAL=emulator-5582
# The emulator hands the image the host's public key at start, so the key has to exist by then.
adb start-server 2>/dev/null; until [[ -s ~/.android/adbkey.pub ]]; do [[ -s ~/.android/adbkey ]] || adb keygen ~/.android/adbkey; adb pubkey ~/.android/adbkey >~/.android/adbkey.pub; done
# Android writes every key it accepts with a newline, "adb pubkey" does not, and Android 11 to 12L append to that file.
[[ -z $(tail -c 1 ~/.android/adbkey.pub) ]] || echo >>~/.android/adbkey.pub
launch(){ "$ANDROID_HOME/emulator/emulator" @lab -no-window -no-snapshot -no-audio -no-boot-anim -gpu swiftshader_indirect -camera-back none -memory 3072 -port 5582 "$@" >>boot.log 2>&1 & pid=$!; }
launch
trap 'kill "$pid" 2>/dev/null || true' EXIT
. ./lib.sh
# Polled from the host: on Android 11 adbd restarts during boot and drops a waiting shell.
up(){ [[ $(T=5 s getprop sys.boot_completed 2>/dev/null) == 1 ]] && T=5 s am get-started-user-state 0 2>/dev/null | grep -q RUNNING_UNLOCKED; }
await 240 up || { adb devices; tail -15 boot.log; exit 1; }
home(){ s dumpsys window | grep mCurrentFocus | grep -qi launcher; }
await 60 home || echo 'NOTE launcher never focused'
[[ ( $(s getprop ro.boot.qemu) == 1 || $(s getprop ro.kernel.qemu) == 1 ) && $(s id -u) == 2000 && $(s getenforce) == Enforcing ]]
echo "API $(s getprop ro.build.version.sdk) $(s getprop ro.build.fingerprint)"
s id -Z
s settings put system screen_off_timeout 600000
# From here on a refusal is a result, not a failure of the job; each check prints what it saw.
set +e +o pipefail
. "./$check.sh"
echo "CHECK $check COMPLETE"
