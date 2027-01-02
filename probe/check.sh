set -euo pipefail
s(){ adb shell -T "$@" </dev/null; }
[[ $(s getprop ro.kernel.qemu) == 1 || $(s getprop ro.boot.qemu) == 1 ]]
[[ $(s id -u) == 2000 && $(s getenforce) == Enforcing ]]
s id
for p in owner peer; do adb install probe/out/$p.apk; done
s logcat -c
log(){ s logcat -d -s Proof:I; }
trap log EXIT
start(){ s am start -W -n "probe.$1/lab.A" --es op "$2"; }
for p in owner peer; do start "$p" id; done
s content call --uri content://probe.owner.identity --method id
log | grep 'sameUid=true'
log | grep 'sameUid=false'
log | grep 'caller=2000'
s dpm set-device-owner probe.owner/lab.Admin
s dumpsys package probe.owner | grep -E 'targetSdk|flags=\[' | head -5
state(){ s dumpsys package probe.peer | grep 'User 0:'; }
state | grep 'hidden=false'
start owner hide
state | grep 'hidden=true'
s am start -W -n probe.peer/lab.A || echo 'blocked'
s pm unhide --user 0 probe.peer || echo 'unhide failed'
state
if state | grep -q 'hidden=true'; then
  s pm enable --user 0 probe.peer || echo 'enable failed'
  state
  start owner restore
else
  s am start -W -n probe.peer/lab.A | grep 'Status: ok'
  start owner hide
  state | grep 'hidden=true'
  start owner restore
fi
state | grep 'hidden=false'
s am start -W -n probe.peer/lab.A | grep 'Status: ok'
start owner network
s ps -AZ | grep probe.owner
timeout 35 adb shell 'logcat -s Proof:I | grep -m1 -E "resolved match|registration error|network error|discovery error|resolve error"' || log
log | grep 'loopback echo=42'
