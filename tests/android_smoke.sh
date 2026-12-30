#!/usr/bin/env bash
# Run only on the disposable AOSP emulator created by the Actions job.
set -Eeuo pipefail
trap 'echo "Android smoke failed on line $LINENO: $BASH_COMMAND" >&2' ERR
[[ ${GITHUB_ACTIONS:-} == true ]] || { echo "CI emulator required" >&2; exit 1; }
export ANDROID_SERIAL="emulator-${EMULATOR_PORT:-5554}"
mod=/data/adb/modules/lockem
data=/data/adb/lockem
daemon=$mod/bin/lockemd
cli=$mod/system/bin/lockem
boot=lockem.boot_escape
combo=lockem.combo_reminder
foreign=lockem.smoke.foreign

wait_until() {
  local deadline=$((SECONDS + 45))
  until "$@"; do
    if (( SECONDS >= deadline )); then
      echo "Timed out waiting for $*" >&2
      return 1
    fi
    sleep 0.5
  done
}

booted() { [[ $(adb shell getprop sys.boot_completed) == 1 ]]; }
adb wait-for-device
wait_until booted
adb root
adb wait-for-device
[[ $(adb shell id -u) == 0 ]]
[[ $(adb shell getprop ro.boot.qemu) == 1 || $(adb shell getprop ro.kernel.qemu) == 1 ]]
[[ $(adb shell su 2000 id -u) == 2000 ]]
[[ $(adb shell getprop ro.product.cpu.abi) == x86_64 ]]
adb shell "test ! -e $mod && test ! -e $data"

# Never select a package just because it happened to be first in pm's output.
enabled=$(adb shell pm list packages -e --user 0)
pkg=
for candidate in com.android.calculator2 com.android.deskclock com.android.calendar com.android.egg; do
  if grep -Fxq "package:$candidate" <<< "$enabled"; then
    pkg=$candidate
    break
  fi
done
[[ -n $pkg ]] || { echo "No safe test app found" >&2; exit 1; }
package_state() { adb shell dumpsys package "$pkg" | sed -n '/User 0:.*installed=/p'; }
original=$(package_state)
[[ $original == *hidden=false* ]]
case " $original " in
  *" enabled=0 "*) restore=default-state ;;
  *" enabled=1 "*) restore=enable ;;
  *) echo "Unexpected package state: $original" >&2; exit 1 ;;
esac
echo "Testing $pkg ($restore)"

cleanup() {
  local rc=$?
  trap - ERR
  set +e
  if (( rc )); then
    adb shell cat "$data/lockem.log"
    adb shell cmd notification list
    package_state
  fi
  adb shell "touch $data/disable; pkill -TERM -f '^$daemon$' || true"
  adb shell pm unhide --user 0 "$pkg" || rc=1
  adb shell pm "$restore" --user 0 "$pkg" || rc=1
  adb shell pm list packages -e --user 0 | grep -Fx "package:$pkg" || rc=1
  adb shell "rm -rf $mod $data"
  exit "$rc"
}
trap cleanup EXIT
adb shell "mkdir -p $mod/bin $mod/system/bin $data/ctl && chmod 0700 $data"
adb push module/bin/lockemd-x86_64 "$daemon"
adb push module/bin/labeldump.dex "$mod/bin/labeldump.dex"
adb push module/system/bin/lockem "$cli"
adb shell "chmod 0755 $daemon $cli && chmod 0644 $mod/bin/labeldump.dex"
adb shell "echo $pkg > $data/packages.list && cat > $data/config" <<'CONFIG'
escape_window_sec=2
opt_combo_reminders=0
opt_vibrate=0
opt_private_space=0
opt_lockdown=0
opt_disable_devopts=0
opt_autolock_screenoff=0
opt_autolock_timeout=0
CONFIG

labels=$(adb shell "cd $data && CLASSPATH=$mod/bin/labeldump.dex app_process /system/bin com.lockem.LabelDump $data/icons $pkg com.android.settings")
awk -F '\t' -v pkg="$pkg" '$1 == pkg && NF == 2 && length($2) { found=1 } END { exit !found }' <<< "$labels"
adb shell "test -s $data/icons/$pkg.png"
signature=$(adb exec-out "head -c 8 $data/icons/$pkg.png" | od -An -tx1 | tr -d '[:space:]')
[[ $signature == 89504e470d0a1a0a ]]
echo "PASS: LabelDump labels and PNG"

# Post as Shell even when adbd is root. The packaged native helper opens the
# private DEX before setuid(2000). Its Java entry point rejects every other UID.
post() {
  local output
  output=$(adb shell su 2000 cmd notification post -t Smoke "$1" Smoke 2>&1) || { echo "$output"; return 1; }
  [[ $output == *posting:* && $output != *Exception* ]] || { echo "$output"; return 1; }
}
helper() {
  local output
  output=$(adb shell "$daemon" --notifications "$1" 2>&1) || { echo "$output"; return 1; }
  [[ $output != *SecurityException* ]] || { echo "$output"; return 1; }
  if [[ $1 == visible ]]; then
    grep -Fx "$2" <<< "$output"
  fi
}
# Check all three tags in one framework snapshot, including the unrelated
# Shell record. A failed list must never be treated as successful cancellation.
tags_match() {
  local keys
  keys=$(adb shell su 2000 cmd notification list) || return 1
  awk -F '[|]' -v b="$boot" -v c="$combo" -v f="$foreign" -v want_b="$1" -v want_c="$2" '
    $1 == "0" && $2 == "com.android.shell" { seen[$4]=1 }
    END { exit !(seen[f] && seen[b]+0 == want_b && seen[c]+0 == want_c) }
  ' <<< "$keys"
}
post "$foreign"
post "$boot"
post "$combo"
wait_until tags_match 1 1
helper visible yes
helper boot
wait_until tags_match 0 1
helper visible yes
post "$boot"
wait_until tags_match 1 1
helper combo
wait_until tags_match 1 0
helper visible no
post "$combo"
wait_until tags_match 1 1
helper all
wait_until tags_match 0 0
helper visible no
echo "PASS: Shell UID, visibility and selective cancellation"

# Keep adb attached so the daemon's actual exit status is available at stop.
adb shell "exec $daemon" </dev/null &
daemon_adb=$!
ready() { adb shell "grep -q 'opened .* input device' $data/lockem.log"; }
wait_until ready
adb shell "$cli" status | grep -Fx 'daemon: running'
post "$boot"
post "$combo"
wait_until tags_match 1 1
adb shell "$cli" lock
locked() {
  adb shell "test -f $data/locked && grep -Fq 'locked: $pkg' $data/lockem.log" || return 1
  local state
  state=$(package_state) || return 1
  [[ $state == *hidden=true* && $state =~ enabled=[23]([[:space:]]|$) ]]
}
wait_until locked
wait_until tags_match 0 0
helper visible no
adb shell "$cli" unlock
adb shell "test ! -e $data/locked && test ! -e $data/unlocking"
[[ $(package_state) == *hidden=false* ]]
adb shell pm list packages -e --user 0 | grep -Fx "package:$pkg"
wait_until tags_match 0 0
echo "PASS: lock and recovery"

adb shell "echo reason=manual > $data/paused"
if report=$(adb shell "$cli" lock); then echo "Lock accepted while paused" >&2; exit 1; fi
grep -Fx 'lockem: paused' <<< "$report"
adb shell "test ! -e $data/ctl/lock_now && test ! -e $data/locked"
adb shell "$cli" status | grep -Fx 'daemon: running'
adb shell "$cli" stop
wait "$daemon_adb"
adb shell "test -f $data/disable && grep -q 'lockemd stopping' $data/lockem.log"
adb shell "$cli" status | grep -Fx 'daemon: NOT running'
log=$(adb shell cat "$data/lockem.log")
[[ $log != *SecurityException* ]]
echo "PASS: pause and clean shutdown"
