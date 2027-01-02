#!/usr/bin/env bash
# Does enabling an accessibility service through adb stick, and does the delay after install matter?
. "$(dirname "$0")/lib.sh"
svc=probe.t/probe.t.K
device_info
as_shell
look() { run 'settings get secure accessibility_enabled; settings get secure enabled_accessibility_services; dumpsys accessibility | grep -E "Bound services|Enabled services"'; }
put() { run "settings put secure enabled_accessibility_services $svc; settings put secure accessibility_enabled 1; settings get secure enabled_accessibility_services"; }
off() { run 'settings delete secure enabled_accessibility_services; settings put secure accessibility_enabled 0'; sleep 5; }
q logcat -c

for delay in 0 1 3 10 30; do
  section "FRESH INSTALL, WRITE AFTER ${delay}s"
  off; q pm uninstall probe.t; sleep 3
  install t.apk; sleep "$delay"
  put; sleep 2; look; sleep 6; look
done
section "WRITE AGAIN WITHOUT REINSTALLING"
off; put; sleep 8; look
section "ACCESSIBILITY_ENABLED FIRST, THEN THE LIST"
off; run "settings put secure accessibility_enabled 1; settings put secure enabled_accessibility_services $svc"; sleep 8; look
section "UPDATE THE APP WHILE ENABLED"
put; sleep 5; install t.apk; sleep 2; look; sleep 10; look
section "REBOOT"
adb reboot; sleep 10; wait_boot; look
section "LOG"
run 'settings list secure | grep -i -E "accessib|restrict"; appops get probe.t | grep -i -E "restrict|access"; logcat -d | grep -i -E "AccessibilityManager|AccessibilityUser|restricted" | tail -60'
