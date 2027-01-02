#!/usr/bin/env bash
# Can the shell user remove an account so that a device owner can be set?
. "$(dirname "$0")/lib.sh"
device_info
as_shell
section "SHELL PERMISSION"
run 'dumpsys package com.android.shell | grep -E "REMOVE_ACCOUNTS|MANAGE_ACCOUNTS" || echo "no REMOVE_ACCOUNTS / MANAGE_ACCOUNTS line"'
install acct.apk; install t.apk
adb push "$here/out/rm.jar" /data/local/tmp/rm.jar >/dev/null
accounts() { run 'dumpsys account | grep -E "Account \{" || echo "no accounts"'; }
add_account() { q logcat -c; run "am start -W -n probe.acct/.A --ez refuse $1 >/dev/null"; sleep 5; run 'logcat -d -s PACCT'; accounts; }
set_owner() { run 'dpm set-device-owner probe.t/.D'; run 'dpm list-owners'; }
remove() {
  q logcat -c
  run 'CLASSPATH=/data/local/tmp/rm.jar app_process /system/bin Rm test probe.acct.type'
  sleep 3
  run 'logcat -d -s PACCT'
}

section "VARIANT 1: authenticator REFUSES removal"
add_account true
section "set-device-owner with the account present"; set_owner
section "removeAccountAsUser as shell"; remove; accounts
section "set-device-owner retry"; set_owner
section "EXTRA: disable the authenticator package as shell, then look at accounts"
run 'pm disable-user --user 0 probe.acct'; sleep 8; accounts
run 'pm enable probe.acct'; sleep 5; accounts

section "VARIANT 2: authenticator ALLOWS removal"
add_account false
section "set-device-owner with the account present"; set_owner
section "removeAccountAsUser as shell"; remove; accounts
section "set-device-owner retry"; set_owner
