#!/usr/bin/env bash
# Accessibility key filtering enabled through adb: which states deliver volume keys?
. "$(dirname "$0")/lib.sh"
device_info
as_shell
install t.apk
section "ENABLE THROUGH ADB SHELL (uid 2000)"
run 'settings put secure enabled_accessibility_services probe.t/probe.t.K; settings put secure accessibility_enabled 1'
sleep 8
bound() { run 'settings get secure accessibility_enabled; settings get secure enabled_accessibility_services; dumpsys accessibility | grep -E "Bound services|Enabled services|Crashed services"'; run 'logcat -d -s PKEY | grep -E "connected|unbind"'; }
bound
q settings put system screen_off_timeout 1800000
as_root
section "INPUT DEVICES"
run 'getevent -pl | grep -E "add device|name:|KEY_VOLUME"'
dev=$(q getevent -pl | awk '/^add device/{d=$4} /KEY_VOLUMEUP/{print d; exit}' | tr -d '\r')
echo "volume key device: $dev"

press() { # $1 = sendevent | emu
  local k code
  for k in VOLUMEUP:115 VOLUMEDOWN:114; do
    code=${k#*:}
    if [[ $1 == emu ]]; then
      adb emu event send "EV_KEY:KEY_${k%:*}:1" EV_SYN:0:0; sleep 0.3
      adb emu event send "EV_KEY:KEY_${k%:*}:0" EV_SYN:0:0
    else
      q "sendevent $dev 1 $code 1; sendevent $dev 0 0 0; sleep 0.2; sendevent $dev 1 $code 0; sendevent $dev 0 0 0"
    fi
    sleep 2
  done
}
capture() { # label, command that injects
  local label=$1; shift
  echo "-- $label, before"; screen_state
  q logcat -c
  q "timeout 20 getevent -l $dev > /data/local/tmp/ge.txt" & local g=$!
  sleep 2
  "$@"
  sleep 5
  echo "-- $label, after"; screen_state
  wait $g
  echo "-- $label, kernel events (getevent)"; q cat /data/local/tmp/ge.txt
  echo "-- $label, events received by the service"; q 'logcat -d -s PKEY'
}
state() { capture "$1 / sendevent" press sendevent; capture "$1 / adb emu event send" press emu; }

section "UNLOCKED, SCREEN ON"; wake_screen; q wm dismiss-keyguard; sleep 3; state unlocked
run 'locksettings set-pin 1234'
section "LOCK SCREEN, SCREEN ON"; sleep_screen; wake_screen; state lockscreen
section "SCREEN OFF"; sleep_screen; sleep 5; state screen-off

chord() { q "sendevent $dev 1 115 1; sendevent $dev 1 114 1; sendevent $dev 0 0 0; sleep 4; sendevent $dev 1 115 0; sendevent $dev 1 114 0; sendevent $dev 0 0 0"; sleep 5; }
section "BOTH VOLUME KEYS HELD, unlocked, no shortcut target"
unlock_pin; capture "chord-no-target" chord; bound
section "BOTH VOLUME KEYS HELD, unlocked, shortcut target = this service"
run 'settings put secure accessibility_shortcut_target_service probe.t/probe.t.K; settings put secure accessibility_shortcut_dialog_shown 1'
sleep 3; capture "chord-own-target" chord; bound
run 'settings delete secure accessibility_shortcut_target_service; settings put secure enabled_accessibility_services probe.t/probe.t.K; settings put secure accessibility_enabled 1'

section "REBOOT, BEFORE FIRST UNLOCK"
adb reboot; sleep 10; wait_boot; as_root; wake_screen
bound; state before-first-unlock
section "REBOOT, AFTER FIRST UNLOCK"
unlock_pin; sleep 10; bound; state after-first-unlock
section "REBOOT, LOCKED AGAIN AFTER FIRST UNLOCK"
sleep_screen; wake_screen; state lockscreen-after-reboot
