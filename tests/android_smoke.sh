#!/usr/bin/env bash
# Destructive. Only run against the fresh x86_64 AVD provisioned by this job.
set -Eeuo pipefail
# shellcheck source=tests/android_lib.sh
source "$(dirname "$0")/android_lib.sh"
trap 'echo "Android smoke failed in ${FUNCNAME[0]:-main} at line $LINENO" >&2' ERR
[[ ${GITHUB_ACTIONS:-} == true ]] || fail 'CI emulator required'
export ANDROID_SERIAL="emulator-${EMULATOR_PORT:-5554}"
trace=${scratch}_trace
apps=()
roles=()

section() {
  local start=$SECONDS
  echo ">>> $1"
  "$1"
  echo "PASS: $1 ($((SECONDS - start))s)"
}

booted() { [[ $(device getprop sys.boot_completed) == 1 ]]; }

install_module() {
  # Re-stage the entire archive on upgrade: customize.sh consumes both ABI files.
  adb push module/. "$mod/"
  adb shell -T /system/bin/sh <<INSTALL
set -e
MODPATH=$mod
ABI=x86_64
ui_print() { echo "\$*"; }
abort() { echo "\$*" >&2; exit 1; }
set_perm() { chown "\$2:\$3" "\$1"; chmod "\$4" "\$1"; }
. "$mod/customize.sh"
INSTALL
  mode "$daemon" 755
  mode "$cli" 755
  mode "$mod/bin/labeldump.dex" 644
  adb exec-out cat "$daemon" | cmp module/bin/lockemd-x86_64 -
}

environment_and_install() {
  adb wait-for-device
  wait_until booted
  adb root
  adb wait-for-device
  [[ $(device id -u) == 0 && $(device su 2000 id -u) == 2000 ]]
  [[ $(device getprop ro.boot.qemu) == 1 || $(device getprop ro.kernel.qemu) == 1 ]]
  [[ $(device getprop ro.product.cpu.abi) == x86_64 ]]
  device "test ! -e $mod && test ! -e $data && ! ls ${scratch}_* >/dev/null 2>&1"
  smoke_tmp=$(mktemp -d)
  trap cleanup EXIT
  start_collector
  sdk=$(device getprop ro.build.version.sdk)
  [[ $sdk =~ ^(29|34|35)$ && $sdk == "${EXPECT_SDK:-$sdk}" ]]
  echo "SDK $sdk, expected page size ${EXPECT_PAGESIZE:-4096}"
  [[ $(device getconf PAGESIZE) == "${EXPECT_PAGESIZE:-4096}" ]]
  save_settings
  device mkdir -p "$mod"
  install_module
  device "cmp $mod/default-config $data/config && test ! -s $data/packages.list"
  device grep -Fx opt_lockdown=0 "$data/config"
  write_config opt_lockdown=1
  write_packages com.lockem.nonexistent.smoke
  device "cd $data && sha256sum config packages.list > upgrade.sha"
  install_module
  device "cd $data && sha256sum -c upgrade.sha && test -f locked && rm locked upgrade.sha"
  device grep -Fx opt_lockdown=1 "$data/config"
}

# Query the framework directly, independently of the daemon's role cache.
role_holder() {
  local query output name
  for query in "$@"; do
    output=$(device "timeout 15 $query 2>/dev/null") || continue
    name=$(awk -F/ '/^[a-zA-Z0-9_]+(\.[a-zA-Z0-9_]+)+(\/[^ ]+)?$/ {print $1; exit}' <<< "$output")
    if [[ -n $name ]]; then echo "$name"; return; fi
  done
  fail "no package returned for $*"
}

home_ready() {
  local h
  h=$(role_holder 'cmd role get-role-holders --user 0 android.app.role.HOME' \
    'pm resolve-activity --brief --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME') || return 1
  [[ $h != *sdksetup* && $h != *setupwizard* ]]
}

select_packages() {
  local home ime dialer enabled app
  # On Google APIs AVDs, googlesdksetup holds HOME briefly after first boot before handing off.
  wait_until home_ready
  home=$(role_holder 'cmd role get-role-holders --user 0 android.app.role.HOME' \
    'pm resolve-activity --brief --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME')
  ime=$(role_holder 'settings --user 0 get secure default_input_method')
  dialer=$(role_holder 'cmd role get-role-holders --user 0 android.app.role.DIALER' \
    'cmd telecom get-default-dialer' 'telecom get-default-dialer')
  if (( sdk == 29 )); then [[ $(role_holder 'telecom get-default-dialer') == "$dialer" ]]; fi
  roles=("$home" "$ime" "$dialer")
  for app in "${roles[@]}"; do remember_package "$app"; done
  enabled=$(device pm list packages -e --user 0)
  for app in com.android.calculator2 com.android.deskclock com.android.calendar com.android.egg; do
    if [[ -z ${original[$app]:-} ]] && grep -Fxq "package:$app" <<< "$enabled"; then
      remember_package "$app"
      apps+=("$app")
      if (( ${#apps[@]} == 2 )); then break; fi
    fi
  done
  (( ${#apps[@]} )) || fail 'no safe test package'
  pkg=${apps[0]}
  echo "Apps: ${apps[*]}; launcher, IME, dialer: ${roles[*]}"
  write_packages "$pkg"
}

webui_contracts() {
  local labels signature flag list
  for flag in -3 -s; do
    list=$(device "timeout 15 pm list packages $flag --user 0 2>/dev/null")
    awk 'NF && !/^package:[A-Za-z0-9._]+$/ {exit 1}' <<< "$list"
    if [[ $flag == -s ]]; then grep -Fxq 'package:com.android.settings' <<< "$list"; fi
  done
  device 'timeout 15 dumpsys user 2>/dev/null' | grep -E 'UserInfo\{0:'
  [[ -n $(device getprop ro.product.manufacturer) ]]
  select_packages
  labels=$(device "cd $data && CLASSPATH=$mod/bin/labeldump.dex app_process /system/bin com.lockem.LabelDump $data/icons $pkg com.android.settings")
  awk -F '\t' -v pkg="$pkg" 'NF==2 && length($2) {seen[$1]=1}
    END {exit !(seen[pkg] && seen["com.android.settings"])}' <<< "$labels"
  signature=$(adb exec-out "head -c 8 $data/icons/$pkg.png" | od -An -tx1 | tr -d '[:space:]')
  [[ $signature == 89504e470d0a1a0a ]]
}

shell_notifications() {
  prepare_sentinel_cleanup
  sentinel=1
  post "$foreign"
  post "$boot"
  post "$combo"
  wait_until tags_match 1 1
  helper boot
  wait_until tags_match 0 1
  post "$boot"
  wait_until tags_match 1 1
  helper combo
  wait_until tags_match 1 0
  post "$combo"
  wait_until tags_match 1 1
  helper all
  wait_until tags_match 0 0
}

package_protection() {
  local app missing=com.lockem.nonexistent.smoke
  [[ -z $(device pm list packages --user 0 "$missing") ]]
  write_packages "$missing" "${roles[@]}" "${apps[@]}"
  write_config
  start_daemon
  post "$boot"
  post "$combo"
  wait_until tags_match 1 1
  cli_lock "${apps[@]}"
  wait_until tags_match 0 0
  for app in "${roles[@]}"; do
    [[ $(package_state "$app") == "${original[$app]}" ]]
    device grep -F "'skip invalid or protected pkg: $app'" "$log"
  done
  for app in "${apps[@]}"; do device grep -F "'] locked: $app'" "$log"; done
  cli_unlock "${apps[@]}"
  stop_daemon
  write_packages "$pkg"
}

custom_actions() {
  local check output help
  device "settings put global $dev_setting 1 && : > $trace && chmod 0666 $trace"
  dev_is 1
  check="echo \$(id -u) \$(dumpsys package $pkg | grep 'User 0:.*installed=') >> $trace"
  write_config opt_disable_devopts=1 opt_lockdown=1 opt_vibrate=1 \
    lock_cmd_user=shell "lock_cmd=$check" unlock_cmd_user=root "unlock_cmd=$check"
  start_daemon
  discover_input_devs
  lock_gesture
  wait_until locked "$pkg"
  wait_until log_since "$start_line" 'custom lock cmd: rc=0'
  dev_is 0
  read_file state | grep -Fx devopts_prev=1
  wait_until log_since "$start_line" 'vibrate: (ok via|all methods failed)'
  help=$(device 'cmd lock_settings help 2>&1' || true)
  if (( sdk >= 34 )) || [[ $help == *require-strong-auth* ]]; then
    log_since "$start_line" 'lockdown \| Require strong auth .*STRONG_AUTH_REQUIRED_AFTER_USER_LOCKDOWN'
    log_since "$start_line" 'lockdown: rc=0'
  else
    log_since "$start_line" 'lockdown: rc=[0-9]+'
  fi
  unlock_gesture
  wait_until unlocked "$pkg"
  dev_is 1
  device test ! -e "$data/state"
  output=$(device cat "$trace")
  awk 'NR==1 && $1==2000 && /hidden=true/ {l=1}
       NR==2 && $1==0 && /hidden=true/ {u=1} END {exit !(l && u && NR==2)}' <<< "$output"
  stop_daemon
}

live_combos() {
  local report
  lock_gesture
  wait_until locked "$pkg"
  device "echo reason=manual > $data/paused"
  if report=$(device "$cli" lock); then fail 'lock accepted while paused'; fi
  grep -Fx 'lockem: paused' <<< "$report"
  device test ! -e "$data/ctl/lock_now"
  unlock_gesture
  wait_until unlocked "$pkg"
  device rm "$data/paused"
  write_config 'lock_pattern=press:KEY_VOLUMEUP,click:KEY_VOLUMEDOWN,unpress:KEY_VOLUMEUP'
  reload
  emit_evdev_seq 115:1 114:1 114:0 115:0
  wait_until locked "$pkg"
  reload
  cli_unlock "$pkg"
  write_config
  reload
}

record_draft() {
  local before count result
  before=$(device sha256sum "$data/config")
  start_observer
  control_tap 1
  begin_capture smoke_rec1 record_lock
  count=$(grep -c '^0001 0073 ' "$smoke_tmp/events")
  emit_evdev_seq 115:1
  wait_until live_has smoke_rec1 KEY_VOLUMEUP:1
  mode "$data/live_events" 600
  # The observed key must stay down beyond the configured 500 ms threshold.
  assert_stable 1 live_has smoke_rec1 KEY_VOLUMEUP:1
  emit_evdev_seq 115:0
  wait_until result_is smoke_rec1 ok
  [[ $(grep -c '^0001 0073 ' "$smoke_tmp/events") == "$count" ]]
  mode "$data/record_result" 600
  result=$(read_file record_result)
  grep -Fx 'lock_pattern=hold:KEY_VOLUMEUP' <<< "$result"
  grep -E '^events=0:KEY_VOLUMEUP:1,[0-9]+:KEY_VOLUMEUP:0$' <<< "$result"
  device test ! -e "$data/live_events"
  [[ $(device sha256sum "$data/config") == "$before" ]]
  control_tap 2
}

capture_controls() {
  # With hold_ms=3000 idle_ms is 3500 ms, so ok within 2 s proves finish took effect.
  write_config hold_ms=3000
  reload
  begin_capture smoke_fin1 record_lock
  local started=$SECONDS
  emit_evdev_seq 114:1 114:0
  wait_until live_has smoke_fin1 KEY_VOLUMEDOWN:0
  request smoke_fin1 finish
  WAIT_SECONDS=2 wait_until result_is smoke_fin1 ok
  (( SECONDS - started < 3 )) || fail "finish result too late to rule out idle timeout"
  read_file record_result | grep -Fx lock_pattern=click:KEY_VOLUMEDOWN
  write_config
  reload
  begin_capture smoke_can1 record_lock
  request smoke_can1 cancel
  wait_until result_is smoke_can1 cancelled
  control_tap 3
  stop_reader observer "$observer_adb"
  observer_adb=
}

practice() {
  begin_capture smoke_bad verify_lock
  emit_evdev_seq 114:1 114:0
  wait_until result_is smoke_bad mismatch
  unlocked "$pkg"
  request smoke_hint hint
  wait_until result_is smoke_hint ok
  begin_capture smoke_lock verify_lock
  lock_gesture
  wait_until result_is smoke_lock matched
  read_file record_result | grep -Fx complete=0
  unlocked "$pkg"
  begin_capture smoke_unlock verify_unlock
  unlock_gesture
  wait_until result_is smoke_unlock matched
  read_file record_result | grep -Fx complete=1
  read_file record_result | grep -Ex 'interval_days=([789]|10)'
  unlocked "$pkg"
}

evdev_and_practice() {
  write_config
  start_daemon
  discover_input_devs
  live_combos
  record_draft
  capture_controls
  practice
  stop_daemon
}

boot_escape() {
  write_config escape_key=KEY_VOLUMEUP escape_window_sec=4 \
    "unlock_cmd=echo SHOULD_NOT_RUN >> $trace" unlock_cmd_user=root
  device ": > $trace"
  start_daemon
  discover_input_devs
  cli_lock "$pkg"
  stop_daemon
  # The reload handshake completes *after* boot_escape. Inject during its window.
  launch_daemon
  wait_until opened "$start_line"
  emit_evdev_seq 115:1
  WAIT_SECONDS=6 wait_until device grep -Fx reason=boot_escape "$data/paused"
  emit_evdev_seq 115:0
  reload
  wait_until unlocked "$pkg"
  device test ! -s "$trace"
  wait_until tags_match 1 0
  device rm "$data/paused"
  wait_until tags_match 0 0
  stop_daemon
}

paused_asleep() { power_state 'Asleep|Dozing' && unlocked "$pkg"; }

power_locked() {
  power_state 'Asleep|Dozing' && log_since "$1" 'auto-lock: screen off' && locked "$pkg"
}

screen_autolock() {
  local started offset
  write_config opt_autolock_screenoff=1
  wake
  start_daemon
  discover_input_devs
  assert_stable 2 power_state Awake
  unlocked "$pkg"
  offset=$(log_offset)
  started=$SECONDS
  emit_evdev_seq 116:1 116:0
  WAIT_SECONDS=$((started + 8 - SECONDS)) wait_until power_locked "$offset"
  (( SECONDS - started <= 8 )) || fail 'Power lock exceeded eight seconds'
  wake
  cli_unlock "$pkg"
  stop_daemon

  # KEYCODE_SLEEP bypasses evdev. Only the periodic probe can see this transition.
  start_daemon
  discover_input_devs
  assert_stable 2 power_state Awake
  unlocked "$pkg"
  screen_off
  wait_until log_since "$start_line" 'auto-lock: screen off'
  wait_until locked "$pkg"
  wake
  cli_unlock "$pkg"
  device "echo reason=manual > $data/paused"
  reload
  emit_evdev_seq 116:1 116:0
  wait_until power_state 'Asleep|Dozing'
  assert_stable 17 paused_asleep
  wake
  device rm "$data/paused"
  stop_daemon
}

seed_overdue() {
  local now last due
  now=$(device date +%s)
  last=$(( now - 35*86400 ))
  due=$(( now - 60 ))
  printf '%s\n' "last_lock_ok=$last" "last_unlock_ok=$last" "due_at=$due" interval_days=21 \
    reminder_due=0 retry_count=0 used_hint=0 mistake=0 disabled=0 |
    write_file "$data/reminders"
}

retry_scheduled() {
  local history due now
  history=$(read_file reminders) || return 1
  due=$(sed -n 's/^due_at=//p' <<< "$history")
  now=$(device date +%s) || return 1
  grep -Fxq retry_count=1 <<< "$history" && grep -Fxq "reminder_due=$1" <<< "$history" &&
    [[ $due =~ ^[0-9]+$ && $due -gt $now ]]
}

daytime_reminder() {
  seed_overdue
  start_at_hour 14
  wait_until tags_match 0 1
  wait_until retry_scheduled 1
}

reminders() {
  wake
  write_config opt_combo_reminders=1 lock_saved_at=0 unlock_saved_at=0
  seed_overdue
  start_at_hour 3
  assert_stable 4 tags_match 0 0
  stop_daemon

  daytime_reminder
  request smoke_defer defer
  wait_until result_is smoke_defer ok
  wait_until tags_match 0 0
  retry_scheduled 0
  stop_daemon

  # Dismissing a post while stopped changes neither the next slot nor Check-in.
  daytime_reminder
  stop_daemon
  helper combo
  wait_until tags_match 0 0
  start_at_hour 14
  retry_scheduled 1
  tags_match 0 0
  stop_daemon

  daytime_reminder
  cli_lock "$pkg"
  tags_match 0 0
  retry_scheduled 0
  stop_daemon
  seed_overdue
  start_at_hour 14
  assert_stable 4 tags_match 0 0
  locked "$pkg"
  cli_unlock "$pkg"
  stop_daemon
}

create_profile() {
  local type=$1 output id
  output=$(device pm create-user --profileOf 0 --user-type "android.os.usertype.profile.$type" "Smoke$type")
  echo "$output"
  [[ $output =~ Success:.*[[:space:]]([1-9][0-9]*)$ ]]
  id=${BASH_REMATCH[1]}
  profiles+=("$id")
  device dumpsys user | awk -v id="$id" -v type="android.os.usertype.profile.$type" '
    $1 ~ /^UserInfo\{/ {owner=(index($1,"UserInfo{" id ":")==1 && / parentId=0( |$)/)}
    owner && $1=="Type:" && $2==type {found=1}
    END {exit !found}'
  device am start-user -w "$id"
  wait_until user_stopped "$id" false
}

user_stopped() { [[ $(device am is-user-stopped "$1") == "$2" ]]; }

profile_isolation() {
  if (( sdk >= 35 )); then
    reserve_profile_slots
    create_profile MANAGED
    create_profile PRIVATE
    user_stopped "${profiles[0]}" false
  fi
  write_config opt_private_space=1
  start_daemon
  cli_lock "$pkg"
  if (( sdk >= 35 )); then
    log_since "$start_line" 'stop private space: rc=0'
    wait_until user_stopped "${profiles[1]}" true
    user_stopped "${profiles[0]}" false
  elif log_since "$start_line" 'stop private space|WARNING: dumpsys user'; then
    fail 'unexpected Private Space action on a system without a private profile'
  fi
  cli_unlock "$pkg"
  stop_daemon
}

start_service() { device "sh $mod/service.sh </dev/null >/dev/null 2>&1"; }

supervisor() {
  local offset first supervisor_pid
  write_config
  device rm -f "$data/disable"
  offset=$(log_offset)
  start_service
  wait_daemon_ready "$offset"
  first=$daemon_pid
  supervisor_pid=$(supervisor_pids)
  [[ $supervisor_pid =~ ^[0-9]+$ ]]
  start_service
  [[ $(daemon_pids) == "$first" && $(supervisor_pids) == "$supervisor_pid" ]]
  offset=$(log_offset)
  device kill -9 "$first"
  wait_daemon_ready "$offset" "$first"
  stop_daemon
  wait_until log_since "$offset" '\[supervisor\] disable flag set; exiting'
  wait_until pid_gone "$supervisor_pid"
  stopped
}

supervisor_and_uninstall() {
  supervisor
  device settings put global "$dev_setting" 1
  dev_is 1
  write_config opt_disable_devopts=1
  start_daemon
  cli_lock "$pkg"
  dev_is 0
  read_file state | grep -Fx devopts_prev=1
  local diagnostics
  diagnostics=$(read_file lockem.log)
  [[ $diagnostics != *SecurityException* ]] || fail 'Android permission error'
  device sh "$mod/uninstall.sh"
  wait "$daemon_adb"
  daemon_adb=
  pid_gone "$daemon_pid"
  stopped
  device test ! -e "$data"
  unlocked "$pkg"
  dev_is 1
  tags_match 0 0
}

logcat_privacy() {
  local file=$smoke_tmp/logcat
  device log -t LockemSmokeProbe "end-$collector_adb"
  wait_until grep -Fq "end-$collector_adb" "$file"
  stop_reader collector "$collector_adb"
  grep -Fq "begin-$collector_adb" "$file"
  collector_adb=
  if grep -Fq "$secret" "$file" || grep -Eiq '^[VDIWEFA]/lockemd?[ (]|lockemd (starting|stopping)' "$file"; then
    fail 'private recipe or daemon diagnostics found in logcat'
  fi
}

section environment_and_install
section webui_contracts
section shell_notifications
section package_protection
section custom_actions
section evdev_and_practice
section boot_escape
section screen_autolock
section reminders
section profile_isolation
section supervisor_and_uninstall
section logcat_privacy
