#!/usr/bin/env bash
# Does a detached process started through adb survive debugging being switched off?
# Also: does losing Wi-Fi reset the wireless debugging switch?
. "$(dirname "$0")/lib.sh"
device_info
as_root
section "ROOT-SIDE TIMER (moved out of adbd's cgroup), waits for a go file"
adb push "$here/timer.sh" /data/local/tmp/timer.sh >/dev/null
run 'rm -f /data/local/tmp/pids /data/local/tmp/timer.txt /data/local/tmp/go; setsid sh /data/local/tmp/timer.sh </dev/null >/dev/null 2>&1 &'
sleep 3
as_shell
section "START PROCESSES AS uid 2000"
run 'setsid sleep 1001 </dev/null >/dev/null 2>&1 & echo "setsid $!" >> /data/local/tmp/pids; sleep 1'
run 'setsid sh -c "echo \$\$ > /sys/fs/cgroup/cgroup.procs; echo v2-move-rc=\$?; echo \$\$ > /acct/cgroup.procs; echo acct-move-rc=\$?; echo moved \$\$ >> /data/local/tmp/pids; cat /proc/\$\$/cgroup; exec sleep 1002 </dev/null >/dev/null 2>&1" & sleep 3'
run 'cat /data/local/tmp/pids'
alive() { run 'while read -r n p; do if [ -d /proc/$p ]; then echo "$n $p ALIVE $(tr "\n" " " < /proc/$p/cgroup)"; else echo "$n $p GONE"; fi; done < /data/local/tmp/pids'; }
section "AFTER adb shell EXIT"; alive

wstate() { run 'echo adb_wifi_enabled=$(settings get global adb_wifi_enabled) adb_enabled=$(settings get global adb_enabled); cmd wifi status | head -4'; }
tap_allow() { # accept the "allow wireless debugging on this network" dialog if it is shown
  run 'dumpsys window | grep mCurrentFocus'
  q 'rm -f /sdcard/w.xml; uiautomator dump /sdcard/w.xml >/dev/null 2>&1; cat /sdcard/w.xml' > "$logs/wifi_dialog.xml"
  adb exec-out screencap -p > "$logs/wifi_dialog.png"
  python3 -I - "$logs/wifi_dialog.xml" <<'P' > "$logs/taps"
import re, sys
nodes = [dict(re.findall(r'([\w-]+)="([^"]*)"', n)) for n in re.findall(r'<node [^>]*>', open(sys.argv[1]).read())]
def centre(n):
    a, b, c, d = map(int, re.findall(r'\d+', n['bounds']))
    print((a + c) // 2, (b + d) // 2)
for n in nodes:
    if n.get('checkable') == 'true' and 'CheckBox' in n.get('class', ''): centre(n)
for n in nodes:
    if n.get('text', '').lower() == 'allow': centre(n)
P
  while read -r x y; do echo "tap $x $y"; q input tap "$x" "$y"; sleep 2; done < "$logs/taps"
}
section "ENABLE WIRELESS DEBUGGING"
run 'svc wifi enable'; sleep 15; wake_screen; q wm dismiss-keyguard; wstate
run 'settings put global adb_wifi_enabled 1'; sleep 8
tap_allow; sleep 10
echo "-- BEFORE (wireless debugging requested and dialog handled)"; wstate
section "WI-FI OFF"
run 'svc wifi disable'; sleep 20; echo "-- AFTER Wi-Fi off"; wstate; alive
section "WI-FI ON AGAIN"
run 'svc wifi enable'; sleep 25; wstate
section "ANOTHER NETWORK"
run 'cmd wifi start-scan; sleep 8; cmd wifi list-scan-results'
section "ENABLE AGAIN for the switch-off test"
run 'settings put global adb_wifi_enabled 1'; sleep 8; tap_allow; sleep 8; wstate

section "SWITCH OFF: adb_enabled=0, then both, then on again (driven by the root timer)"
run 'touch /data/local/tmp/go'
sleep 100
adb kill-server >/dev/null 2>&1; adb start-server >/dev/null 2>&1
rc=0; timeout 120 adb wait-for-device || rc=$?; echo "wait-for-device exit $rc"
run 'cat /data/local/tmp/timer.txt'
alive
