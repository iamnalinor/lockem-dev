#!/usr/bin/env bash
# A script written BY THE APP into its external directory, run with `adb shell sh`.
. "$(dirname "$0")/lib.sh"
device_info
as_shell
install t.apk
section "APP WRITES THE SCRIPT"
q logcat -c
run 'am start -W -n probe.t/.W >/dev/null'; sleep 5
run 'logcat -d -s PW'
base=/sdcard/Android/data/probe.t
look() { run "id; ls -ld $base $base/files; ls -l $base/run.sh $base/files/run.sh"; }
exec_script() {
  local p pid out rc
  for p in "$base/files/run.sh" "$base/run.sh"; do
    echo "\$ adb shell sh $p"
    rc=0
    out=$(q sh "$p") || rc=$?
    echo "$out"; echo "[exit $rc]"
    pid=$(sed -n 's/^child=//p' <<<"$out" | tr -d '\r')
    sleep 5
    if [[ -n $pid ]]; then
      echo "-- background child $pid, looked up from a new adb shell"
      run "cat /proc/$pid/cmdline | tr '\\0' ' '; echo; grep -E '^(Name|State|Uid)' /proc/$pid/status; cat /proc/$pid/cgroup"
      q kill "$pid"
    fi
  done
}
section "APP ENABLED"; look; exec_script
section "APP DISABLED (pm disable-user)"; run 'pm disable-user --user 0 probe.t'; sleep 5; look; exec_script; run 'pm enable probe.t'
section "APP HIDDEN (pm hide)"; sleep 3; run 'pm hide probe.t'; sleep 5; run 'dumpsys package probe.t | grep -E "hidden="'; look; exec_script; run 'pm unhide probe.t'

section "NATIVE EXECUTABLE FROM THE APK'S EXTRACTED LIB DIR (extractNativeLibs=true)"
path=$(q pm path probe.t | sed -n 's/^package://p' | tr -d '\r')
echo "apk path: $path"
libdir=$(dirname "$path")/lib/x86_64
run "ls -l $libdir 2>&1; dumpsys package probe.t | grep -iE 'legacyNativeLibraryDir|primaryCpuAbi'"
so="$libdir/libnative.so"
echo "\$ adb shell $so --hello"
out=$(q "$so --hello") || true
echo "$out"
