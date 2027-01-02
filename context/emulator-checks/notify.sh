#!/usr/bin/env bash
# Alarms, Doze, reboot, clock changes and the notification permission, on Android 11 and 17.
# Usage: run.sh notify <misc|boot|doze>. The probe app (apps/n, targetSdk 36) logs with tag N and keeps every
# time in device terms, so the tables stay readable after a clock jump. A refusal is a result, not a failure.
. "$(dirname "$0")/lib.sh"

nreset() { q logcat -c; }
nlog() { adb logcat -d -v time -s N:I 2>&1 | sed -E 's/^([0-9-]+ [0-9:.]+) +[0-9]+ +[0-9]+ I N +: /\1 /'; }
nlines() { nlog | grep -E "$1" || echo "  (no lines match $1)"; }
mark() { echo "-- host $(date -u +%T), device uptime $(uptime_s) s, device clock $(q date </dev/null | tr -d '\r') -- $*"; }
uptime_s() { local u; u=$(q 'cut -d. -f1 /proc/uptime' | tr -d '\r'); echo "${u:-0}"; }

# ctl <variant> <op> [am extras]: one command to the probe app, prints what it answered.
ctl() {
  local v=$1 op=$2 t out hits; shift 2; t=$(date -u +%T)
  out=$(timeout 60 adb shell am broadcast -n "probe.$v/probe.n.Ctl" --es op "$op" "$@" </dev/null 2>&1 | tr -d '\r')
  hits=$(echo "$out" | grep -E 'Broadcast completed|rror|xception')
  if [[ -n $hits ]]; then echo "$hits" | sed "s/^/  [$t $v $op] /"; else echo "$out" | head -3 | sed "s/^/  [$t $v $op, raw] /"; fi
}
now_ms() { timeout 30 adb shell am broadcast -n probe.n/probe.n.Ctl --es op status </dev/null 2>/dev/null | tr -d '\r' | grep -oE 'wall=[0-9]+' | head -1 | cut -d= -f2; }
host_ms() { echo $(( $(date -u +%s) * 1000 )); }
sleep_until_ms() { local n; n=$(now_ms); (( ${n:-0} < $1 )) && sleep $(( ( $1 - n ) / 1000 + 1 )); return 0; }
sleep_until_uptime() { local u; while (( $(uptime_s) < $1 )); do sleep 5; done; }

# Table of every alarm that ran since the last reset: meant, actual, how late, local time, deep idle.
fire_table() {
  nlog | python3 -I -c '
import re, sys, datetime
utc = datetime.timezone.utc
def hms(ms):
    return datetime.datetime.fromtimestamp(int(ms) / 1000, utc).strftime("%H:%M:%S.%f")[:-3]
print("  id  app  tag  meant(UTC)  actual(UTC)  late_s  uptime_at_fire_s  local time at fire  deep-idle")
for line in sys.stdin:
    m = re.search(r"probe\.(\S+) FIRE id=(\d+) tag=(\S+) sched=(\d+) now=(\d+) late_ms=(-?\d+) local=(\S+) (\S+) .*?elapsed=(\d+) .*?unlocked=(\w+) idle=(\w+)", line)
    if not m:
        continue
    app, i, tag, sched, now, late, clock, zone, elapsed, unlocked, idle = m.groups()
    if int(sched) < 10 ** 11:
        meant, actual = "elapsed+%d" % (int(sched) // 1000), "elapsed+%d" % (int(now) // 1000)
    else:
        meant, actual = hms(sched), hms(now)
    print("  %3d  %s  %s  %s  %s  %+.1f  %d  %s %s  %s" % (int(i), app, tag, meant, actual, int(late) / 1000, int(elapsed) // 1000, clock, zone, idle))
'
}

set_zone() {
  run "cmd alarm set-timezone $1"
  local z; z=$(q getprop persist.sys.timezone | tr -d '\r')
  [[ $z == "$1" ]] || run "setprop persist.sys.timezone $1"
  run 'getprop persist.sys.timezone; date'
}
# set_time_ms <epoch ms>: cmd alarm where it exists, the date command otherwise; the app clock confirms it.
set_time_ms() {
  run "cmd alarm set-time $1"
  local after; after=$(now_ms)
  if (( ${after:-0} < $1 - 5000 || ${after:-0} > $1 + 5000 )); then
    run "date -u $(date -u -d "@$(( $1 / 1000 ))" +%m%d%H%M%Y.%S)"
  fi
  run 'date; date +%s'
}

# The notification pages of Settings, switched by a tap: the first checkable node is the switch on top.
checkables() {
  q 'rm -f /sdcard/w.xml; uiautomator dump /sdcard/w.xml >/dev/null 2>&1; cat /sdcard/w.xml' > "$logs/w.xml"
  python3 -I - "$logs/w.xml" <<'P'
import re, sys
def centre(n):
    a, b, c, d = map(int, re.findall(r'\d+', n['bounds']))
    return (a + c) // 2, (b + d) // 2
for n in (dict(re.findall(r'([\w-]+)="([^"]*)"', x)) for x in re.findall(r'<node [^>]*>', open(sys.argv[1]).read())):
    if n.get('checkable') == 'true':
        x, y = centre(n)
        print(f"{x} {y} checked={n.get('checked')} class={n.get('class')} text={n.get('text')!r} id={n.get('resource-id')}")
P
}
tap_switch() { # tap_switch <settings action> [extras]: open the page, list its switches, tap the first, go home
  local page=$1 x y; shift
  run "am start -W -a $page $* | grep -E 'Status|Error'"; sleep 4
  checkables | tee "$logs/taps"
  if read -r x y _ < "$logs/taps"; then q input tap "$x" "$y"; sleep 3; else echo "  no switch found"; fi
  adb exec-out screencap -p > "$logs/${page##*.}.png"
  q input keyevent KEYCODE_HOME; sleep 2
}

idle_state() { q 'dumpsys deviceidle get deep' | tr -d '\r'; }
light_state() { q 'dumpsys deviceidle get light' | tr -d '\r'; }
force_idle() { # puts the device into deep idle and says how long that took
  run 'dumpsys deviceidle force-idle'
  local i s; for i in $(seq 60); do s=$(idle_state); [[ $s == IDLE ]] && break; sleep 3; done
  echo "-- deep idle after about $((i * 3)) s: deep=$s light=$(light_state)"
  run 'dumpsys deviceidle | grep -E "mState=|mLightState=|mScreenOn=|mCharging=|mForceIdle=|mDeepEnabled=" | head'
}
unforce() { run 'dumpsys deviceidle unforce; dumpsys deviceidle reset'; sleep 3; echo "deep=$(idle_state) light=$(light_state)"; }
series() { # series <first id> <count> <spacing s> <op> <tag>: count alarms, the first one a minute out; waits for the last
  local id=$1 n=$2 sp=$3 op=$4 tag=$5 t i; t=$(now_ms); [[ -n $t ]] || { echo "no clock"; return 1; }
  for ((i = 0; i < n; i++)); do
    ctl n "$op" --ei id $((id + i)) --el at $((t + 60000 + i * sp * 1000)) --es tag "$tag$i" --ez notif false
  done
  echo "series $tag: ids $id..$((id + n - 1)), first at +60 s, last at +$((60 + (n - 1) * sp)) s"
  sleep_until_ms $((t + 60000 + (n - 1) * sp * 1000 + 1000))
}

poll_start() { # device uptime, boot, credential storage and user state, about once a second, through a reboot
  rm -f "$logs/poll.txt"
  while :; do
    printf '%s ' "$(date -u +%T)"
    timeout 6 adb shell 'echo "up=$(cut -d. -f1 /proc/uptime) $(date -u +%T) boot=$(getprop sys.boot_completed) ce=$(getprop sys.user.0.ce_available) $(am get-started-user-state 0)"' </dev/null 2>&1 | tr '\r\n' '  '
    echo; sleep 1
  done >> "$logs/poll.txt" &
  poll_pid=$!
}
poll_stop() { kill "$poll_pid" 2>/dev/null; wait "$poll_pid" 2>/dev/null; sed -E 's/ +/ /g' "$logs/poll.txt" | uniq -f3; }
boot_marks() { run 'logcat -d -v time -b system -b events | grep -E "UserController|boot_progress|BOOT_COMPLETED|unlocked" | head -24'; }

open_app() { install "$1.apk"; run "am start -W -n probe.$1/probe.n.Open | grep -E 'Status|Error|Warning'"; }
unlock_checked() {
  unlock_pin
  local s; s=$(q am get-started-user-state 0 | tr -d '\r')
  if [[ $s != RUNNING_UNLOCKED ]]; then
    q input swipe 540 1600 540 400 300; sleep 2; q input text 1234; sleep 1; q input keyevent KEYCODE_ENTER; sleep 8
  fi
  run 'am get-started-user-state 0; getprop sys.user.0.ce_available'
}

# ---------------------------------------------------------------------------------------------
misc() {
  wake_screen; q wm dismiss-keyguard
  device_info
  as_root
  section "TOOLS AND DEFAULTS"
  run 'cmd alarm 2>&1 | head -14'
  run 'cmd notification 2>&1 | head -30'
  run 'settings put global auto_time 0; settings get global auto_time'
  set_zone UTC
  for v in n nx nb nu; do open_app "$v"; done
  run 'dumpsys package probe.n | sed -n "/requested permissions:/,/^$/p" | head -14'
  run 'appops get probe.n SCHEDULE_EXACT_ALARM; appops get probe.n POST_NOTIFICATION; appops get probe.n | grep -iE "EXACT|NOTIF"'

  section "Q8. Notification permission: fresh install, nobody asked"
  for v in n nx nu; do ctl "$v" status; done
  ctl n notif --ei id 7 --es text fresh
  ctl n status
  run 'dumpsys notification --noredact | grep -c "probe\.n"'

  section "Q8. Granted by adb, which is what the permission window does; then revoked"
  run 'pm grant probe.n android.permission.POST_NOTIFICATIONS; appops get probe.n POST_NOTIFICATION'
  ctl n status
  ctl n notif --ei id 7 --es text granted; ctl n status
  run 'pm revoke probe.n android.permission.POST_NOTIFICATIONS; appops get probe.n POST_NOTIFICATION'
  ctl n status

  section "Q8. Blocked for the whole application through appops"
  run 'appops set probe.n POST_NOTIFICATION ignore; appops get probe.n POST_NOTIFICATION'
  ctl n status
  ctl n notif --ei id 8 --es text blocked
  run 'cmd notification list 2>&1 | head -5'
  run 'appops set probe.n POST_NOTIFICATION allow; appops get probe.n POST_NOTIFICATION'
  ctl n status

  section "Q8. Switches in Settings: all notifications of the app off, then on again, then the channel c_high off"
  tap_switch android.settings.APP_NOTIFICATION_SETTINGS --es android.provider.extra.APP_PACKAGE probe.n
  ctl n status
  tap_switch android.settings.APP_NOTIFICATION_SETTINGS --es android.provider.extra.APP_PACKAGE probe.n
  ctl n status
  tap_switch android.settings.CHANNEL_NOTIFICATION_SETTINGS --es android.provider.extra.APP_PACKAGE probe.n --es android.provider.extra.CHANNEL_ID c_high
  ctl n status

  section "Q7. cancel() takes it from the shade; history keeps a copy"
  run 'settings get secure notification_history_enabled; settings put secure notification_history_enabled 1; settings get secure notification_history_enabled'
  ctl n notif --ei id 7 --es text seven
  ctl n notif --ei id 8 --es text eight --ez ongoing true
  ctl n notif --ei id 9 --es ch c_default --es text nine
  sleep 4; ctl n status
  run 'cmd notification list 2>&1 | head -6; dumpsys notification --noredact | grep -E "NotificationRecord\(.*probe\.n" | head -6'
  adb exec-out screencap -p > "$logs/q7-before.png"
  ctl n cancelnotif --ei id 7
  sleep 4; ctl n status
  run 'dumpsys notification --noredact | grep -E "NotificationRecord\(.*probe\.n" | head -6'
  adb exec-out screencap -p > "$logs/q7-after.png"
  ctl n cancelnotif --ei id 8; ctl n cancelnotif --ei id 9; sleep 4
  run 'dumpsys notification --noredact | grep -iE -A40 "history" | head -70'

  section "Q1. setExactAndAllowWhileIdle at targetSdk 36: nx without the permission in the manifest, n declared but not given, nu USE_EXACT_ALARM"
  nreset
  for v in nx n nu; do
    echo "-- $v"; ctl "$v" status
    ctl "$v" exact --ei id 1 --el delay 60000 --es tag "$v-exact" --ez notif false
    sleep 2
    run "dumpsys alarm | grep -B5 -A1 'probe\.$v' | head -24"
  done
  sleep 75; fire_table
  nlines ' CTL|EXC'
  section "Q1. SCHEDULE_EXACT_ALARM given to n through appops, then taken away while an exact alarm is pending"
  run 'appops set probe.n SCHEDULE_EXACT_ALARM allow; appops get probe.n SCHEDULE_EXACT_ALARM'
  nreset; ctl n status
  run 'dumpsys alarm | grep -B5 -A1 "probe\.n" | head -30'
  sleep 3; nlines 'EVT'
  ctl n exact --ei id 2 --el delay 60000 --es tag granted --ez notif false
  ctl n exact --ei id 3 --el delay 150000 --es tag pending --ez notif false
  sleep 70; fire_table
  run 'appops set probe.n SCHEDULE_EXACT_ALARM deny; appops get probe.n SCHEDULE_EXACT_ALARM'
  sleep 5; nlines 'EVT'; ctl n status
  run 'dumpsys alarm | grep -B5 -A1 "probe\.n" | head -30'
  sleep 90; fire_table
  run 'appops set probe.n SCHEDULE_EXACT_ALARM default; appops get probe.n SCHEDULE_EXACT_ALARM'; ctl n status
  run 'appops set probe.n SCHEDULE_EXACT_ALARM allow'
  ctl n cancelall

  section "Q5. Clock and zone against an RTC alarm and an elapsed alarm (n, exact)"
  set_time_ms "$(host_ms)"; set_zone UTC
  nreset
  local t0 e0; t0=$(now_ms); e0=$(uptime_s)
  mark "t0=$t0: RTC at t0+240 s, elapsed at +240 s, RTC at t0+200 s"
  ctl n exact --ei id 10 --el at $((t0 + 240000)) --es tag rtc-fwd --ez notif false
  ctl n exact --ei id 11 --es type elapsed_wakeup --el delay 240000 --es tag elapsed --ez notif false
  ctl n exact --ei id 12 --el at $((t0 + 200000)) --es tag rtc-zone --ez notif false
  sleep 30; mark "zone UTC -> Asia/Tokyo"; set_zone Asia/Tokyo
  sleep 20; mark "clock to t0+250 s: past both RTC times"; set_time_ms $((t0 + 250000))
  sleep 5; fire_table; nlines 'EVT'
  mark "waiting for the elapsed alarm, due at uptime $((e0 + 240)) s"
  sleep_until_uptime $((e0 + 265))
  fire_table; nlines 'EVT'
  set_zone UTC
  ctl n cancelall

  section "Q5 and Q6. 11:00 in one zone is 03:00 in another: the alarm stays on the instant, not on the local hour"
  local day t; day=$(date -u +%F); t=$(date -u -d "$day 10:59:00" +%s)
  set_time_ms $((t * 1000)); set_zone UTC
  nreset
  ctl n exact --ei id 14 --el at $(((t + 60) * 1000)) --es tag at-11-utc --ez notif false
  sleep 20; mark "zone UTC -> America/Los_Angeles: 10:59:20 UTC is 02:59:20 there"; set_zone America/Los_Angeles
  sleep_until_ms $(((t + 70) * 1000)); fire_table; nlines 'EVT'
  ctl n cancelall

  section "Q6. An alarm outside the 10-21 window runs as soon as the clock reaches it"
  t=$(date -u -d "$day 21:50:00" +%s)
  set_time_ms $((t * 1000)); set_zone UTC
  nreset
  ctl n inexact --ei id 20 --el at $(((t + 600) * 1000)) --es tag at-22-00 --ez notif false
  ctl n exact --ei id 21 --el at $(((t + 13 * 3600 + 600) * 1000)) --es tag tomorrow-11-00 --ez notif false
  sleep 15; mark "clock 21:50:00 -> 22:00:05"; set_time_ms $(((t + 605) * 1000))
  sleep 10; fire_table
  ctl n cancelall

  section "Q5. Clock moved back: the alarm waits for the wall clock to come round again"
  set_time_ms "$(host_ms)"; set_zone UTC
  nreset
  local t1; t1=$(now_ms)
  ctl n exact --ei id 13 --el at $((t1 + 120000)) --es tag rtc-back --ez notif false
  sleep 20; mark "clock back by 180 s: the wall clock reads t1-160 s, the alarm at t1+120 s is 280 s away in real time"
  set_time_ms $((t1 - 160000))
  run 'dumpsys alarm | grep -B5 -A1 "probe\.n" | head -14'
  sleep 310; fire_table; nlines 'EVT'
  set_time_ms "$(host_ms)"; set_zone UTC; mark "clock restored"
}

# ---------------------------------------------------------------------------------------------
boot() {
  wake_screen; q wm dismiss-keyguard
  device_info
  as_root
  for v in n nb; do open_app "$v"; done
  run 'pm grant probe.n android.permission.POST_NOTIFICATIONS; appops set probe.n SCHEDULE_EXACT_ALARM allow; appops get probe.n SCHEDULE_EXACT_ALARM'

  section "REBOOT 1. No lock screen. Alarm at T1 = now + 4 min, saved in files/state"
  local T1; T1=$(( $(now_ms) + 240000 ))
  echo "T1=$T1 = $(date -u -d @$((T1 / 1000)) +%T) UTC"
  ctl n inexact --ei id 1 --el at $T1 --es tag r1 --ez persist true
  run 'dumpsys alarm | grep -B5 -A1 "probe\.n" | head -12'
  nreset; poll_start; mark "reboot"
  adb reboot </dev/null >/dev/null 2>&1 || true
  wait_boot; as_root; sleep 20
  poll_stop
  nlines 'EVT|BOOT|REARM|EARLY|OPEN'
  boot_marks
  sleep_until_ms $((T1 + 60000))
  fire_table; nlines 'FIRE-SHOWN'; run 'cmd notification list 2>&1 | head -5'

  section "REBOOT 2. PIN 1234. Alarm at T2 = now + 8 min. The phone stays locked 120 s after boot"
  run 'locksettings set-pin 1234'
  local T2; T2=$(( $(now_ms) + 480000 ))
  echo "T2=$T2 = $(date -u -d @$((T2 / 1000)) +%T) UTC"
  ctl n inexact --ei id 2 --el at $T2 --es tag r2 --ez persist true
  ctl nb inexact --ei id 2 --el at $T2 --es tag r2nb --ez persist true
  nreset; poll_start; mark "reboot"
  adb reboot </dev/null >/dev/null 2>&1 || true
  wait_boot; as_root
  mark "boot completed, still locked"
  run 'am get-started-user-state 0; getprop sys.user.0.ce_available; dumpsys window policy | grep -E "showing="'
  sleep 120
  nlines 'EARLY'
  mark "unlocking"; unlock_checked
  sleep 30
  poll_stop
  nlines 'EVT|BOOT|REARM'
  boot_marks
  sleep_until_ms $((T2 + 60000))
  fire_table; nlines 'FIRE-SHOWN'; run 'cmd notification list 2>&1 | head -5'

  section "REBOOT 3. Reboot 90 s before the reminder, PIN kept, unlocked as soon as boot completes"
  local T3; T3=$(( $(now_ms) + 150000 ))
  echo "T3=$T3 = $(date -u -d @$((T3 / 1000)) +%T) UTC"
  ctl n inexact --ei id 3 --el at $T3 --es tag r3 --ez persist true
  ctl nb inexact --ei id 3 --el at $T3 --es tag r3nb --ez persist true
  nreset; poll_start
  sleep_until_ms $((T3 - 90000))
  mark "reboot, 90 s before T3"
  adb reboot </dev/null >/dev/null 2>&1 || true
  wait_boot; as_root
  mark "boot completed"; unlock_checked
  sleep 30; poll_stop
  nlines 'EVT|BOOT|REARM|EARLY'; boot_marks
  sleep_until_ms $((T3 + 60000))
  fire_table; nlines 'FIRE-SHOWN'; run 'cmd notification list 2>&1 | head -5'
}

# ---------------------------------------------------------------------------------------------
doze() {
  wake_screen; q wm dismiss-keyguard
  device_info
  as_root
  open_app n
  run 'appops set probe.n SCHEDULE_EXACT_ALARM allow; appops get probe.n SCHEDULE_EXACT_ALARM'
  run 'dumpsys deviceidle enabled 2>&1'
  echo "deep=$(idle_state) light=$(light_state)"
  q settings put system screen_off_timeout 600000

  section "The windows Android picks for inexact alarms 1 min, 1 h, 1 d and 7 d out"
  local t i; t=$(now_ms); i=90
  for d in 60000 3600000 86400000 604800000; do
    ctl n inexact --ei id $i --el at $((t + d)) --es tag "w$((d / 1000))" --ez notif false; i=$((i + 1))
  done
  run 'dumpsys alarm | grep -B6 -A1 "probe\.n" | head -70'
  ctl n cancelall
  run 'dumpsys alarm | grep -c "probe\.n"'

  section "BASELINE. Screen off, not idle, 5 inexact alarms 60 s apart"
  sleep_screen
  echo "deep=$(idle_state) light=$(light_state)"
  series 1 5 60 inexact base
  echo "deep=$(idle_state) light=$(light_state)"
  fire_table; nreset

  section "DOZE WITHOUT THE BATTERY EXEMPTION. 20 inexact alarms 45 s apart, force-idle"
  run 'dumpsys deviceidle whitelist -probe.n; dumpsys deviceidle whitelist | grep -c probe\.n'
  sleep_screen; force_idle
  mark "scheduling"
  series 10 20 45 inexact dz
  echo "deep=$(idle_state)"; run 'dumpsys alarm | grep -B5 -A1 "probe\.n" | head -40'
  mark "4 more minutes in idle"
  sleep 240; echo "deep=$(idle_state)"
  fire_table; nreset
  mark "leaving idle"
  unforce; sleep 20
  fire_table

  section "DOZE WITH THE BATTERY EXEMPTION (dumpsys deviceidle whitelist +probe.n). 20 inexact alarms 45 s apart"
  run 'dumpsys deviceidle whitelist +probe.n; dumpsys deviceidle whitelist | grep probe\.n'; ctl n status
  sleep_screen; force_idle
  series 30 20 45 inexact dzwhite
  echo "deep=$(idle_state)"
  fire_table; nreset
  unforce; sleep 20; fire_table

  section "EXACT ALARMS IN DOZE WITHOUT THE EXEMPTION. 3 alarms 3 min apart"
  run 'dumpsys deviceidle whitelist -probe.n'; sleep_screen; force_idle
  series 50 3 180 exact ex
  echo "deep=$(idle_state)"
  fire_table; nreset
  unforce; sleep 20; fire_table

  section "EXACT ALARMS IN DOZE WITH THE EXEMPTION. 3 alarms 60 s apart"
  run 'dumpsys deviceidle whitelist +probe.n'; sleep_screen; force_idle
  series 60 3 60 exact exwhite
  fire_table; nreset
  unforce; run 'dumpsys deviceidle whitelist -probe.n'
}

case ${1:-} in
  misc) misc ;;
  boot) boot ;;
  doze) doze ;;
  *) echo "usage: run.sh notify <misc|boot|doze>" >&2; exit 2 ;;
esac
echo; echo "CHECK notify-$1 COMPLETE"
