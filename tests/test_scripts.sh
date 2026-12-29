#!/usr/bin/env bash
# Run the shipped sh scripts with private paths and deterministic Android commands.
set -eu
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export PATH="$tmp/bin:$PATH" CALLS="$tmp/calls"
data="$tmp/data"
export TEST_DATA="$data"
mkdir -p "$tmp/bin" "$data"
for script in system/bin/lockem uninstall.sh action.sh service.sh; do
  sed -e "s|/data/adb/lockem|$data|g" -e "s|/data/adb/modules/lockem/bin/lockemd|$tmp/bin/notify|g" \
    "$script" > "$tmp/${script##*/}"
done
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
if FAIL_PM=1 FAIL_STATE=1 sh "$tmp/lockem" unlock > "$tmp/report"; then exit 1; fi
grep -q 'FAILED unlock: app.first' "$tmp/report"
grep -q 'unlocked: app.last' "$tmp/report"
grep -q 'FAILED restore Developer Options' "$tmp/report"
test -f "$data/state"
test -e "$data/locked"
: > "$CALLS"
sh "$tmp/lockem" unlock > "$tmp/report"
test ! -e "$data/locked"
test ! -e "$data/unlocking"
grep -Fxq "timeout 10 $tmp/bin/notify --notifications all" "$CALLS"
grep -q '^notify --notifications all$' "$CALLS"
test ! -e "$data/state"
grep -q 'unlock complete' "$tmp/report"
FAIL_USER=1 sh "$tmp/lockem" unlock > "$tmp/report"
grep -q '^pm enable app.first$' "$CALLS"
grep -q '^unlocked: app.first$' "$tmp/report"
FAIL_PLAIN=1 sh "$tmp/lockem" unlock > "$tmp/report"
if FAIL_USER=1 FAIL_PLAIN=1 sh "$tmp/lockem" unlock > "$tmp/report"; then exit 1; fi
grep -q '^FAILED unlock: app.last$' "$tmp/report"
echo devopts_prev=null > "$data/state"
sh "$tmp/lockem" unlock >/dev/null
test ! -e "$data/state"
grep -q '^settings delete global development_settings_enabled' "$CALLS"

# Simulate a boot where CE storage is initially unavailable, then unlock.
cat > "$tmp/bin/lockemd" <<'SH'
#!/bin/sh
test -f "$CALLS.afu" && echo started >> "$CALLS"
touch "$TEST_DATA/disable"
SH
chmod +x "$tmp/bin/lockemd"
sh "$tmp/service.sh"
for _ in {1..100}; do
  grep -q "disable flag set" "$data/lockem.log" 2>/dev/null && break
  /bin/sleep .02
done
grep -q "disable flag set" "$data/lockem.log"
test "$(grep -c '^started$' "$CALLS")" = 1
rm -f "$data/disable"
touch "$CALLS.running" "$data/paused"
if sh "$tmp/lockem" lock; then exit 1; fi
rm -f "$CALLS.running"
sh "$tmp/lockem" stop
test -f "$data/disable"

for fail in '' 1; do
  : > "$CALLS"
  FAIL_DOWNLOAD="$fail" sh "$tmp/action.sh"
  grep -q '^am start -a android.intent.action.VIEW .*KsuWebUIStandalone/releases/latest' "$CALLS"
  grep -q '^timeout 60 busybox wget ' "$CALLS"
  if grep -q 'pm install ' "$CALLS" || compgen -G "$data/webui.*"; then exit 1; fi
done
# Exercise the successful path with the digest of the mock download.
: > "$CALLS"
hash=$(printf 'test APK' | sha256sum)
sed -i "s/^SHA256=.*/SHA256=${hash%% *}/" "$tmp/action.sh"
sh "$tmp/action.sh"
grep -q '^timeout 60 busybox wget ' "$CALLS"
grep -q '^timeout 60 pm install ' "$CALLS"
grep -q '^pm install -r -S 8$' "$CALLS"
test "$(cat "$CALLS.installed")" = 'test APK'
grep -q '^am start -n .*WebUIActivity' "$CALLS"

echo devopts_prev=1 > "$data/state"
if FAIL_PM=1 sh "$tmp/uninstall.sh"; then exit 1; fi
test -f "$data/packages.list"
test -f "$data/state"
if FAIL_STATE=1 sh "$tmp/uninstall.sh"; then exit 1; fi
test -f "$data/state"
mv "$tmp/bin/pm" "$tmp/bin/pm.off"
if sh "$tmp/uninstall.sh"; then exit 1; fi
test -f "$data/packages.list"
mv "$tmp/bin/pm.off" "$tmp/bin/pm"
if FAIL_USER=1 FAIL_PLAIN=1 sh "$tmp/uninstall.sh"; then exit 1; fi
touch "$CALLS.running"
if sh "$tmp/uninstall.sh"; then exit 1; fi
test -f "$data/packages.list"
rm "$CALLS.running"
: > "$CALLS"
touch "$data/locked"
FAIL_USER=1 sh "$tmp/uninstall.sh"
grep -Fxq "timeout 10 $tmp/bin/notify --notifications all" "$CALLS"
grep -q '^notify --notifications all$' "$CALLS"
test ! -e "$data/locked"
grep -q '^pm enable app.first$' "$CALLS"
grep -q '^pm enable app.last$' "$CALLS"
test ! -d "$data"
mkdir "$data"
echo devopts_prev=1 > "$data/state"
sh "$tmp/uninstall.sh"
grep -q '^settings put global development_settings_enabled 1' "$CALLS"
test ! -d "$data"
if grep -E '^pm .*bad|^pm .*#' "$CALLS"; then exit 1; fi
echo 'PASS: CLI recovery, AFU, stop, APK pin and uninstall'
