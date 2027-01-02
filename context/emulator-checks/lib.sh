# shellcheck shell=bash
# Helpers shared by the probe checks. Every device command and its raw output is printed.
set -u
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
logs=$here/logs
mkdir -p "$logs"

section() { echo; echo "===== $* [$(date -u +%T)] ====="; }
q() { timeout 90 adb shell "$@" </dev/null 2>&1; }
run() { local rc=0; echo "\$ adb shell $*"; q "$@" || rc=$?; echo "[exit $rc]"; }

wait_boot() {
  timeout 180 adb wait-for-device
  local i
  for i in $(seq 90); do
    [[ $(q getprop sys.boot_completed | tr -d '\r') == 1 ]] && break
    sleep 3
  done
  sleep 15
}
as_shell() { adb unroot >/dev/null 2>&1; sleep 3; timeout 60 adb wait-for-device; run id; }
as_root() { adb root >/dev/null 2>&1; sleep 3; timeout 60 adb wait-for-device; run id; }
install() { echo "install $1: $(adb install -r "$here/out/$1" 2>&1 | tail -2)"; }

device_info() {
  section "DEVICE"
  run 'getprop ro.build.version.release; getprop ro.build.version.sdk; getprop ro.build.type; getprop ro.build.fingerprint'
}
screen_state() { run 'dumpsys power | grep -E "mWakefulness=|Display Power: state="; dumpsys window policy | grep -E " showing=|screenState="; dumpsys trust | grep -o "deviceLocked=[0-9]"; am get-started-user-state 0'; }
sleep_screen() { q input keyevent KEYCODE_SLEEP; sleep 6; }
wake_screen() { q input keyevent KEYCODE_WAKEUP; sleep 4; }
unlock_pin() {
  wake_screen; q wm dismiss-keyguard; sleep 3
  q input text 1234; sleep 1; q input keyevent KEYCODE_ENTER; sleep 10
}
