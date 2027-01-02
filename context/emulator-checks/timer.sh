# Runs in the guest as root, outside adbd's cgroup, so it outlives adbd.
echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
echo $$ > /acct/cgroup.procs 2>/dev/null
out=/data/local/tmp/timer.txt
record() {
  echo "--- $1 uptime=$(cut -d' ' -f1 /proc/uptime)"
  echo "adb_enabled=$(settings get global adb_enabled) adb_wifi_enabled=$(settings get global adb_wifi_enabled) init.svc.adbd=$(getprop init.svc.adbd) adbd_pid=$(pidof adbd)"
  while read -r name pid; do
    if [ -d /proc/$pid ]; then echo "$name $pid ALIVE cgroup=$(tr '\n' ' ' < /proc/$pid/cgroup)"; else echo "$name $pid GONE"; fi
  done < /data/local/tmp/pids
}
{
  echo "timer cgroup: $(cat /proc/$$/cgroup)"
  i=0; while [ ! -f /data/local/tmp/go ] && [ $i -lt 300 ]; do sleep 2; i=$((i+1)); done
  sleep 5
  record "A: before switching anything"
  settings put global adb_enabled 0
  sleep 25
  record "B: adb_enabled=0, wireless switch left as it was"
  settings put global adb_wifi_enabled 0
  sleep 25
  record "C: both switches off"
  settings put global adb_enabled 1
  sleep 20
  record "D: adb_enabled=1 again"
  echo done
} > $out 2>&1
