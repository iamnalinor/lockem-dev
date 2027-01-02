# Sourced by the checks. s = one bounded shell command as uid 2000.
s(){ timeout "${T:-30}" adb shell -T "$@" </dev/null; }
title(){ printf '\n===== %s\n' "$*"; }
# await <seconds> <command...>: waits for a condition, and says so when it never comes.
await(){ local n=$1 end=$((SECONDS+$1)); shift; until "$@"; do if ((SECONDS>=end)); then echo "TIMEOUT ${n}s: $*"; return 1; fi; sleep 0.3; done; }
lab(){ s logcat -d -v brief -s Lab:I | sed -E 's/^I\/Lab *\( *[0-9]+\): //'; }
has(){ lab | grep -qF -- "$1"; }
serial=0
# op <app|stranger> <operation>: runs it in a real app process and prints only its own log lines.
op(){
  local before; serial=$((serial+1)); before=$(lab | wc -l)
  s am start -W -f 0x10008000 -n "probe.$1/lab.L" --es op "$2" --es nonce "n$serial" >/dev/null || echo 'am start failed'
  await "${W:-30}" has "done n$serial" || true
  lab | tail -n +"$((before+1))" | sed "s/^/  [$1] /"
}
avc(){ echo '-- SELinux denials'; s logcat -d | grep -E 'avc: +denied' | grep -E "${1:-probe|shell|labd}" | grep -oE '\{.*' | sed -E 's/ (pid|ino|dev)=[^ ]+//g' | sort | uniq -c | head -20 || echo '  none'; s logcat -c || true; }
install(){ adb install -r "out/$1.apk" | tail -1; }
libdir(){ s pm path "$1" | sed 's/^package://;s/base.apk.*//'; }
