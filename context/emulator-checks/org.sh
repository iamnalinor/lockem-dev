#!/usr/bin/env bash
# Lock screen device-management disclosure: can shell replace it with a blank string?
. "$(dirname "$0")/lib.sh"
device_info
as_shell
install t.apk
adb push "$here/out/res.jar" /data/local/tmp/res.jar >/dev/null
section "SET DEVICE OWNER"
run 'dpm set-device-owner probe.t/.D'; run 'dpm list-owners'
q settings put system screen_off_timeout 600000
run 'locksettings set-pin 1234'

shot() {
  sleep_screen; sleep 3; wake_screen; sleep 6
  echo "-- $1"
  screen_state
  adb exec-out screencap -p > "$logs/$1.png"
  run 'rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml >/dev/null 2>&1; grep -oE "(text|content-desc)=\"[^\"]+\"" /sdcard/u.xml || echo "no text dumped"'
  run 'pidof com.android.systemui; logcat -d -b crash | grep -E "FATAL|systemui|KeyguardIndication" | head -10'
}
apply() { run "CLASSPATH=/data/local/tmp/res.jar app_process /system/bin Res $1"; sleep 8; }

section "BEFORE"; shot org_1_before
section "setStrings (single space) as shell"; apply set; shot org_2_after_set
section "AFTER REBOOT"; adb reboot; sleep 10; wait_boot; q settings put system screen_off_timeout 600000; shot org_3_after_reboot
section "resetStrings as shell"; apply reset; shot org_4_after_reset
section "setOrganizationName(Test) by the device owner, no override"
q logcat -c; run 'am start -W -n probe.t/.O --es name Test >/dev/null'; sleep 8; run 'logcat -d -s PORG'; shot org_5_named
