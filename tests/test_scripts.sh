#!/usr/bin/env bash
# Run the shipped sh scripts with private paths and deterministic Android commands.
# The harness uses Bash arrays. Direct ash invocation exercises the same BusyBox path as CI.
if [ -z "${BASH_VERSION:-}" ]; then
  TEST_SH="${TEST_SH:-busybox sh}" exec bash "$0" "$@"
fi
set -eu
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
# Resolve before installing the mock busybox used by action.sh.
read -ra test_sh <<< "${TEST_SH:-sh}"
test_sh[0]=$(command -v "${test_sh[0]}")
echo "- testing scripts with ${test_sh[*]}"
export PATH="$tmp/bin:$PATH" CALLS="$tmp/calls"
data="$tmp/data"
export TEST_DATA="$data"
mkdir -p "$tmp/bin" "$data"
for script in customize.sh system/bin/lockem uninstall.sh action.sh service.sh; do
  # BusyBox ash can prefer its own applets over PATH, even for pkill.
  copy="$tmp/${script##*/}"
  for name in timeout wc busybox ls sleep pgrep pkill; do
    printf '%s() { "%s/bin/%s" "$@"; }\n' "$name" "$tmp" "$name" >> "$copy"
  done
  sed -e "s|/data/adb/lockem|$data|g" -e "s|/data/adb/modules/lockem/bin/lockemd|$tmp/bin/notify|g" \
    "$script" >> "$copy"
done
# Supply the installer API, but perform real moves, copies and chmods.
cat > "$tmp/install" <<'SH'
ui_print() { echo "$*"; }
abort() { echo "$*"; exit 1; }
set_perm() { chmod "$4" "$1"; }
. "$1"
SH
export MODPATH="$tmp/module"
for abi in arm64-v8a x86_64 unsupported; do
  mkdir -p "$MODPATH/bin" "$MODPATH/system/bin"
  cp default-config action.sh "$MODPATH/"
  cp system/bin/lockem "$MODPATH/system/bin/"
  chmod 0644 "$MODPATH/system/bin/lockem"
  echo arm64-v8a > "$MODPATH/bin/lockemd-arm64"
  echo x86_64 > "$MODPATH/bin/lockemd-x86_64"
  echo helper > "$MODPATH/bin/labeldump.dex"
  if [ "$abi" = unsupported ]; then
    if ABI="$abi" "${test_sh[@]}" "$tmp/install" "$tmp/customize.sh" > "$tmp/report"; then exit 1; fi
    grep -q 'Unsupported ABI' "$tmp/report"
    test ! -e "$MODPATH/bin/lockemd"
    break
  fi
  ABI="$abi" "${test_sh[@]}" "$tmp/install" "$tmp/customize.sh" > "$tmp/report"
  test "$(cat "$MODPATH/bin/lockemd")" = "$abi"
  test ! -e "$MODPATH/bin/lockemd-arm64"
  test ! -e "$MODPATH/bin/lockemd-x86_64"
  for exe in bin/lockemd system/bin/lockem; do
    test "$(stat -c %a "$MODPATH/$exe")" = 755
  done
  test "$(cat "$MODPATH/bin/labeldump.dex")" = helper
  test "$(stat -c %a "$MODPATH/bin/labeldump.dex")" = 644
  test -d "$data/ctl"
  test -f "$data/packages.list"
  if [ "$abi" = arm64-v8a ]; then
    cmp default-config "$data/config"
    grep -Fxq opt_lockdown=0 "$data/config"
    printf '%s\n' hold_ms=725 opt_lockdown=1 > "$data/config"
    echo app.keep > "$data/packages.list"
  else
    grep -Fxq opt_lockdown=1 "$data/config"
    grep -Fxq hold_ms=725 "$data/config"
    grep -Fxq app.keep "$data/packages.list"
    test -f "$data/locked"
  fi
  rm -rf "$MODPATH"
done
echo 'PASS: installer ABI, permissions, DEX and upgrade'

cat > "$tmp/bin/fake" <<'SH'
#!/bin/sh
name=${0##*/}
echo "$name $*" >> "$CALLS"
case "$name $*" in
  'pm path '*) [ -f "$CALLS.installed" ] ;;
  'pm install '*) cat > "$CALLS.installed" ;;
  'timeout '*) shift; exec "$@" ;;
  'wc -c') printf "   8  \\n" ;;
  'pm enable --user '*) [ -z "$FAIL_USER" ] ;;
  'pm enable '*) [ -z "$FAIL_PLAIN" ] ;;
  'pm unhide app.first') [ -z "$FAIL_PM" ] ;;
  'settings '*) [ -z "$FAIL_STATE" ] ;;
  'pgrep '*) [ -f "$CALLS.running" ] ;;
  'busybox cat '*) cat "$2" ;;
  'busybox wget '*) printf 'test APK' > "$3"; [ -z "$FAIL_DOWNLOAD" ] ;;
  'getprop sys.boot_completed') echo 1 ;;
  'getprop sys.user.0.ce_available') [ ! -f "$CALLS.afu" ] || echo true ;;
  'ls -A /sdcard/Android') exit 1 ;;
  'sleep 2') touch "$CALLS.afu" ;;
esac
SH
chmod +x "$tmp/bin/fake"
for name in wc notify timeout pm settings pgrep pkill busybox am getprop ls sleep; do
  ln -s fake "$tmp/bin/$name"
done

printf ' #comment\r\nbad;name\n\t app.first  \r\n app.last\t' > "$data/packages.list"
echo devopts_prev=1 > "$data/state"
touch "$data/locked"
if FAIL_PM=1 FAIL_STATE=1 "${test_sh[@]}" "$tmp/lockem" unlock > "$tmp/report"; then exit 1; fi
grep -q 'FAILED unlock: app.first' "$tmp/report"
grep -q 'unlocked: app.last' "$tmp/report"
grep -q 'FAILED restore Developer Options' "$tmp/report"
test -f "$data/state"
test -e "$data/locked"
: > "$CALLS"
"${test_sh[@]}" "$tmp/lockem" unlock > "$tmp/report"
test ! -e "$data/locked"
test ! -e "$data/unlocking"
grep -Fxq "timeout 10 $tmp/bin/notify --notifications all" "$CALLS"
grep -q '^notify --notifications all$' "$CALLS"
test ! -e "$data/state"
grep -q 'unlock complete' "$tmp/report"
FAIL_USER=1 "${test_sh[@]}" "$tmp/lockem" unlock > "$tmp/report"
grep -q '^pm enable app.first$' "$CALLS"
grep -q '^unlocked: app.first$' "$tmp/report"
FAIL_PLAIN=1 "${test_sh[@]}" "$tmp/lockem" unlock > "$tmp/report"
if FAIL_USER=1 FAIL_PLAIN=1 "${test_sh[@]}" "$tmp/lockem" unlock > "$tmp/report"; then exit 1; fi
grep -q '^FAILED unlock: app.last$' "$tmp/report"
echo devopts_prev=null > "$data/state"
"${test_sh[@]}" "$tmp/lockem" unlock >/dev/null
test ! -e "$data/state"
grep -q '^settings delete global development_settings_enabled' "$CALLS"

# Simulate a boot where CE storage is initially unavailable, then unlock.
cat > "$tmp/bin/lockemd" <<'SH'
#!/bin/sh
test -f "$CALLS.afu" && echo started >> "$CALLS"
touch "$TEST_DATA/disable"
SH
chmod +x "$tmp/bin/lockemd"
"${test_sh[@]}" "$tmp/service.sh"
for _ in {1..100}; do
  grep -q "disable flag set" "$data/lockem.log" 2>/dev/null && break
  /bin/sleep .02
done
grep -q "disable flag set" "$data/lockem.log"
test "$(grep -c '^started$' "$CALLS")" = 1
rm -f "$data/disable"
touch "$CALLS.running" "$data/paused"
if "${test_sh[@]}" "$tmp/lockem" lock; then exit 1; fi
rm -f "$CALLS.running"
"${test_sh[@]}" "$tmp/lockem" stop
test -f "$data/disable"

for fail in '' 1; do
  : > "$CALLS"
  FAIL_DOWNLOAD="$fail" "${test_sh[@]}" "$tmp/action.sh"
  grep -q '^am start -a android.intent.action.VIEW .*KsuWebUIStandalone/releases/latest' "$CALLS"
  grep -q '^timeout 60 busybox wget ' "$CALLS"
  if grep -q 'pm install ' "$CALLS" || compgen -G "$data/webui.*"; then exit 1; fi
done
# Exercise the successful path with the digest of the mock download.
: > "$CALLS"
hash=$(printf 'test APK' | sha256sum)
sed -i "s/^SHA256=.*/SHA256=${hash%% *}/" "$tmp/action.sh"
"${test_sh[@]}" "$tmp/action.sh"
grep -q '^timeout 60 busybox wget ' "$CALLS"
grep -q '^timeout 60 pm install ' "$CALLS"
grep -q '^pm install -r -S 8$' "$CALLS"
test "$(cat "$CALLS.installed")" = 'test APK'
grep -q '^am start -n .*WebUIActivity' "$CALLS"

echo devopts_prev=1 > "$data/state"
if FAIL_PM=1 "${test_sh[@]}" "$tmp/uninstall.sh"; then exit 1; fi
test -f "$data/packages.list"
test -f "$data/state"
if FAIL_STATE=1 "${test_sh[@]}" "$tmp/uninstall.sh"; then exit 1; fi
test -f "$data/state"
mv "$tmp/bin/pm" "$tmp/bin/pm.off"
if "${test_sh[@]}" "$tmp/uninstall.sh"; then exit 1; fi
test -f "$data/packages.list"
mv "$tmp/bin/pm.off" "$tmp/bin/pm"
if FAIL_USER=1 FAIL_PLAIN=1 "${test_sh[@]}" "$tmp/uninstall.sh"; then exit 1; fi
touch "$CALLS.running"
if "${test_sh[@]}" "$tmp/uninstall.sh"; then exit 1; fi
test -f "$data/packages.list"
rm "$CALLS.running"
: > "$CALLS"
touch "$data/locked"
FAIL_USER=1 "${test_sh[@]}" "$tmp/uninstall.sh"
grep -Fxq "timeout 10 $tmp/bin/notify --notifications all" "$CALLS"
grep -q '^notify --notifications all$' "$CALLS"
test ! -e "$data/locked"
grep -q '^pm enable app.first$' "$CALLS"
grep -q '^pm enable app.last$' "$CALLS"
test ! -d "$data"
mkdir "$data"
echo devopts_prev=1 > "$data/state"
"${test_sh[@]}" "$tmp/uninstall.sh"
grep -q '^settings put global development_settings_enabled 1' "$CALLS"
test ! -d "$data"
if grep -E '^pm .*bad|^pm .*#' "$CALLS"; then exit 1; fi
echo 'PASS: CLI recovery, AFU, stop, APK pin and uninstall'

# Use real GNU readelf on minimal, never-executed PIEs. Only e_machine differs
# between the two fixtures, so swapping them exercises the per-entry ABI check.
(
  fixture=$tmp/elf
  mkdir -p "$fixture/bin"
  arm=$fixture/bin/lockemd-arm64
  x86=$fixture/bin/lockemd-x86_64
  printf 'void _start(void) {}\n' > "$fixture/main.c"
  for lib in libc.so libstdc++.so; do
    gcc -nostdlib -shared -Wl,-soname,"$lib" "$fixture/main.c" -o "$fixture/$lib"
  done
  pie() {
    gcc -nostdlib -pie -Wl,--no-as-needed,-z,max-page-size=16384,--dynamic-linker=/system/bin/linker64 \
      "$fixture/main.c" "$@" -o "$x86"
  }
  reject() {
    if bash tests/verify_elf.sh "$@" > "$fixture/log" 2>&1; then
      echo "unexpected ELF acceptance: $*" >&2
      exit 1
    fi
  }
  pie "$fixture/libc.so"
  cp "$x86" "$arm"
  printf '\267\000' | dd of="$arm" bs=1 seek=18 conv=notrunc status=none
  bash tests/verify_elf.sh "$arm" "$x86"
  (cd "$fixture" && zip -q module.zip bin/*)
  bash tests/verify_elf.sh --zip "$fixture/module.zip"
  reject "$x86" "$arm"
  reject "$arm" "$fixture/libc.so"
  for flag in -no-pie -Wl,--no-dynamic-linker -Wl,-z,max-page-size=4096 "$fixture/libstdc++.so"; do
    pie "$fixture/libc.so" "$flag"
    reject "$arm" "$x86"
  done
  pie
  reject "$arm" "$x86"
  (cd "$fixture" && zip -q module.zip bin/lockemd-x86_64)
  reject --zip "$fixture/module.zip"
)
echo 'PASS: packaged ELF architecture, PIE, interpreter, alignment and dependencies'

# Exercise the CI parsers without requiring adb, especially stale API 29 records.
(
  # shellcheck source=tests/android_lib.sh
  source tests/android_lib.sh
  dump='  Notification List:
    NotificationRecord(0x1: pkg=com.android.shell user=UserHandle{0} id=1138 tag=lockem.smoke.foreign importance=3)
    NotificationRecord(0x2: pkg=com.android.shell user=UserHandle{0} id=1138 tag=lockem.boot_escape importance=3)
    NotificationRecord(0x3: pkg=com.android.shell user=UserHandle{0} id=1138 tag=lockem.combo_reminder.extra importance=3)
    NotificationRecord(0x4: pkg=com.android.shell user=UserHandle{10} id=1138 tag=lockem.combo_reminder importance=3)
  Enqueued Notification List:
    NotificationRecord(0x5: pkg=com.android.shell user=UserHandle{0} id=1138 tag=lockem.combo_reminder importance=3)'
  [[ $(active_tags 29 <<< "$dump") == $'lockem.smoke.foreign\nlockem.boot_escape\nlockem.combo_reminder.extra' ]]
  [[ $(active_tags 35 <<< '0|com.android.shell|2020|lockem.combo_reminder|2000') == lockem.combo_reminder ]]
  devices='add device 1: /dev/input/event2
    KEY (0001): KEY_A KEY_B
                KEY_VOLUMEUP* KEY_VOLUMEDOWN
    ABS (0003): KEY_POWER
add device 2: /dev/input/event4
    KEY (0001): KEY_POWER'
  [[ $(key_nodes <<< "$devices") == $'115 /dev/input/event2\n114 /dev/input/event2\n116 /dev/input/event4' ]]
)
echo 'PASS: Android active notification and multi-line getevent parsers'

# Use the host zone database to validate the guest TZ calculation at midnight
# and on both sides of the date line, including hours with leading zeros.
(
  # shellcheck source=tests/android_lib.sh
  source tests/android_lib.sh
  device() {
    case $* in
      'date -u +%H') printf '%02d\n' "$utc_hour" ;;
      TZ=*) TZ=${1%% *}; TZ=${TZ#TZ=} date -d "@$epoch" +%H ;;
      *) return 1 ;;
    esac
  }
  for (( utc_hour=0; utc_hour<24; utc_hour++ )); do
    epoch=$(( 1735689600 + 3600*utc_hour ))
    tz_for_local_hour 3 >/dev/null
    tz_for_local_hour 14 >/dev/null
  done
)
echo 'PASS: reminder time zones for every UTC hour'
