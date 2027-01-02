set -euo pipefail
s(){ timeout 20 adb shell -T "$@" </dev/null; }
[[ $(s getprop ro.kernel.qemu) == 1 || $(s getprop ro.boot.qemu) == 1 ]]
[[ $(s id -u) == 2000 && $(s getenforce) == Enforcing ]]
s id
for p in owner peer; do timeout 30 adb install probe/out/$p.apk; done
s logcat -c
log(){ s logcat -d -s Proof:I; }
trap log EXIT
# NEW_TASK | CLEAR_TASK ensures onCreate receives this operation, even on a hot launch.
start(){
  s am start -W -f 0x10008000 -n "probe.$1/lab.A" --es op "$2"
  if [[ $2 != network ]]; then log | grep -F "done probe.$1 $2"; fi
}
for p in owner peer; do start "$p" id; done
s content call --uri content://probe.owner.identity --method id
log | grep 'sameUid=true'
log | grep 'sameUid=false'
log | grep 'caller=2000'
if [[ $(s getprop ro.build.version.sdk) == 37 ]]; then
  start owner network
  s ps -AZ | grep probe.owner
  until log | grep -E "resolved match|registration error|network error|discovery error|resolve error"; do
    (( SECONDS < 50 )) || break
    sleep 1
  done
  log | grep "loopback echo=42"
  log | grep "closed failure"
  s am force-stop probe.owner
fi
s ps -AZ | grep -E "untrusted_app.*probe"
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
  s pm enable --user 0 probe.peer || echo "enable failed"
  state
  s pm install-existing --user 0 probe.peer || echo "install-existing failed"
  state
  if state | grep -q "hidden=true"; then
    adb install -r probe/out/peer.apk || echo "reinstall failed"
    state
  fi
  if state | grep -q "hidden=false"; then
    s am start -W -n probe.peer/lab.A | grep "Status: ok"
    start owner hide
    state | grep "hidden=true"
  fi
  start owner restore
else
  s am start -W -n probe.peer/lab.A | grep 'Status: ok'
  start owner hide
  state | grep 'hidden=true'
  start owner restore
fi
state | grep 'hidden=false'
s am start -W -n probe.peer/lab.A | grep 'Status: ok'
if [[ $(s getprop ro.build.version.sdk) == 34 ]]; then bash probe/compat.sh; fi
