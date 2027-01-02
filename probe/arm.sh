set -eu
sdk=$ANDROID_HOME/cmdline-tools/latest/bin
export ANDROID_AVD_HOME=$RUNNER_TEMP/avd
mkdir -p "$ANDROID_AVD_HOME"
pkg='system-images;android-30;default;arm64-v8a'
"$sdk/sdkmanager" --list | grep -E 'system-images;android-30;.*;arm64-v8a'
"$sdk/sdkmanager" "emulator" "platform-tools" "$pkg" >/dev/null
echo no | "$sdk/avdmanager" create avd -n arm -k "$pkg" >/dev/null
start=$SECONDS
"$ANDROID_HOME/emulator/emulator" @arm -no-window -no-snapshot -no-audio -no-boot-anim -accel off -show-kernel >boot.log 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT
while kill -0 "$pid" 2>/dev/null && ((SECONDS-start < 240)); do
  if [[ $(timeout 4 adb shell getprop sys.boot_completed 2>/dev/null || :) == 1 ]]; then
    adb shell getprop ro.product.cpu.abi
    echo "Boot completed in $((SECONDS-start))s"
    exit
  fi
  sleep 2
done
echo "Boot incomplete after $((SECONDS-start))s"
grep -Ei 'panic|error|unsupported|fatal|Linux version|init:|not supported' boot.log | tail -15
