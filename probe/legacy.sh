set -eu
export PATH="$ANDROID_HOME/platform-tools:$PATH"
sdk=$ANDROID_HOME/cmdline-tools/latest/bin
pkg='system-images;android-30;default;x86_64'
"$sdk/sdkmanager" "emulator" "platform-tools" "$pkg" >/dev/null
export ANDROID_AVD_HOME=$RUNNER_TEMP/avd
mkdir -p "$ANDROID_AVD_HOME"
echo no | "$sdk/avdmanager" create avd -n old -k "$pkg" >/dev/null
test -s "$ANDROID_AVD_HOME/old.ini"
"$ANDROID_HOME/emulator/emulator" @old -no-window -no-snapshot -no-audio -no-boot-anim -gpu swiftshader_indirect -memory 3072 -port 5582 >boot.log 2>&1 &
pid=$!
export ANDROID_SERIAL=emulator-5582
trap 'kill "$pid" 2>/dev/null || true; grep -Ei "panic|fatal|error" boot.log | tail -10' EXIT
timeout 90 adb wait-for-device
timeout 150 adb shell 'until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 1; done'
adb shell getprop ro.build.version.sdk
timeout 120 bash -x probe/check.sh
