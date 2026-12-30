#!/usr/bin/env bash
# Shared by the disposable CI emulator scenarios. All paths refer to the guest.
mod=/data/adb/modules/lockem
data=/data/adb/lockem
daemon=$mod/bin/lockemd
cli=$mod/system/bin/lockem
log=$data/lockem.log
scratch=/data/local/tmp/lockem_smoke
boot=lockem.boot_escape
combo=lockem.combo_reminder
foreign=lockem.smoke.foreign
secret='click:KEY_VOLUMEUP,hold:KEY_VOLUMEDOWN'
declare -A nodes=() held=() original=()
profiles=()
smoke_tmp=""
daemon_pid="" daemon_adb="" observer_adb="" collector_adb=""
sentinel="" volume="" devopts="" stay_awake="" power="" sdk=""
user_limit_changed="" user_limit=""

device() { adb shell -T "$@" </dev/null; }
write_file() { adb shell -T "cat > $1"; }
read_file() { device cat "$data/$1"; }
mode() { [[ $(device stat -c %a "$1") == "$2" ]]; }
fail() { echo "FAIL: $*" >&2; return 1; }

wait_until() {
  local deadline=$((SECONDS + ${WAIT_SECONDS:-45}))
  until "$@"; do
    if (( SECONDS >= deadline )); then fail "timeout waiting for $*"; return 1; fi
    sleep 0.25
  done
}

# Sample a negative assertion over a full probe interval. SECONDS rounds down.
assert_stable() {
  local end=$((SECONDS + $1 + 1))
  shift
  while :; do
    "$@" || { fail "unstable: $*"; return 1; }
    (( SECONDS < end )) || return 0
    sleep 0.4
  done
}

write_config() {
  # Feed recipes on stdin, never through an adb command line or logcat.
  printf '%s\n' escape_window_sec=2 hold_ms=500 opt_combo_reminders=0 \
    "lock_pattern=$secret" 'unlock_pattern=click:KEY_VOLUMEDOWN,hold:KEY_VOLUMEUP' "$@" |
    write_file "$data/config"
}

write_packages() { printf '%s\n' "$@" | write_file "$data/packages.list"; }

# Only accept one exact argv match. Forked workers can briefly share that argv.
daemon_pids() { device "pgrep -f '^$daemon$'"; }
pid_gone() { device "test ! -d /proc/$1"; }
log_offset() { device "if [ -f $log ]; then wc -l < $log; else echo 0; fi"; }
log_since() { device "tail -n +$(( $1 + 1 )) $log" | grep -E "$2"; }

opened() {
  local pid
  pid=$(daemon_pids) || return 1
  [[ $pid =~ ^[0-9]+$ && $pid != "${2:-}" ]] || return 1
  log_since "$1" 'opened [1-9][0-9]* input device' || return 1
  daemon_pid=$pid
}

reload() {
  local offset
  offset=$(log_offset)
  device "$cli" reload
  wait_until log_since "$offset" 'config reloaded'
  device "test ! -e $data/ctl/reload && kill -0 $daemon_pid"
}

wait_daemon_ready() {
  wait_until opened "$@"
  reload
  device "$cli" status | grep -Fx 'daemon: running'
}

launch_daemon() {
  device rm -f "$data/disable"
  start_line=$(log_offset)
  adb shell -T "exec env $* $daemon" </dev/null &
  daemon_adb=$!
}

start_daemon() {
  launch_daemon "$@"
  wait_daemon_ready "$start_line"
}

stop_daemon() {
  local offset
  offset=$(log_offset)
  device "$cli" stop
  wait_until pid_gone "$daemon_pid"
  if [[ -n $daemon_adb ]]; then wait "$daemon_adb"; daemon_adb=; fi
  log_since "$offset" 'lockemd stopping'
  device "$cli" status | grep -Fx 'daemon: NOT running'
  daemon_pid=
}

package_state() {
  device dumpsys package "$1" | awk '
    $1 == "User" && $2 == "0:" && /installed=true/ {
      for (i=3; i<=NF; i++) {
        if ($i ~ /^hidden=/) h=$i
        if ($i ~ /^enabled=/) e=$i
      }
      if (h && e) print h, e
    }'
}

remember_package() {
  local state
  state=$(package_state "$1")
  [[ $state =~ ^hidden=false\ enabled=[01]$ ]] || fail "unsafe baseline for $1: $state"
  original[$1]=$state
}

locked() {
  local app
  device test -f "$data/locked" || return 1
  for app in "$@"; do
    [[ $(package_state "$app") =~ ^hidden=true\ enabled=[23]$ ]] || return 1
  done
}

unlocked() {
  local app
  device "test ! -e $data/locked && test ! -e $data/unlocking" || return 1
  for app in "$@"; do
    [[ $(package_state "$app") =~ ^hidden=false\ enabled=[01]$ ]] || return 1
  done
}

# A reload acknowledgment after locking also fences the last pm/am/custom child.
cli_lock() {
  device "$cli" lock
  wait_until locked "$@"
  reload
}

cli_unlock() {
  write_packages "$@"
  device "$cli" unlock
  wait_until unlocked "$@"
}

# getevent -lp wraps KEY capabilities and appends '*' to a held key.
key_nodes() {
  awk '
    /^add device / { dev=$NF; keys=0; next }
    /\([0-9a-fA-F]+\):/ { keys=($1=="KEY") }
    keys {
      for (i=1; i<=NF; i++) {
        sub(/\*$/, "", $i)
        if ($i=="KEY_VOLUMEUP") print 115, dev
        if ($i=="KEY_VOLUMEDOWN") print 114, dev
        if ($i=="KEY_POWER") print 116, dev
      }
    }'
}

discover_input_devs() {
  local fds devices code path
  fds=$(device "for f in /proc/$daemon_pid/fd/*; do readlink \"\$f\"; done")
  devices=$(device getevent -lp | key_nodes)
  nodes=()
  while read -r code path; do
    [[ $path =~ ^/dev/input/event[0-9]+$ ]] || continue
    if grep -Fxq "$path" <<< "$fds"; then nodes[$code]=$path; fi
  done <<< "$devices"
  for code in 115 114 116; do
    [[ -n ${nodes[$code]:-} ]] || fail "no open evdev node for code $code"
  done
}

# One remote shell per gesture. Only the gesture itself has timed durations.
# Register every possible down before injection so a partial failure is safe.
emit_evdev_seq() {
  local step code value node script='set -e; '
  for step in "$@"; do
    case $step in
      delay=*) script+="sleep ${step#*=}; " ;;
      *)
        code=${step%:*}; value=${step#*:}; node=${nodes[$code]}
        if [[ $value == 1 ]]; then held[$code]=1; fi
        script+="sendevent $node 1 $code $value; sendevent $node 0 0 0; "
        ;;
    esac
  done
  device "$script" || return 1
  for step in "$@"; do
    if [[ $step == *:0 ]]; then unset "held[${step%:*}]"; fi
  done
}

lock_gesture() { emit_evdev_seq 115:1 115:0 114:1 delay=0.8 114:0; }
unlock_gesture() { emit_evdev_seq 114:1 114:0 115:1 delay=0.8 115:0; }

request() {
  printf 'id=%s\naction=%s\nsession=smoke_session\n' "$1" "$2" |
    adb shell -T "cat > $data/ctl/request.tmp && mv $data/ctl/request.tmp $data/ctl/request"
}

result_is() {
  local result
  result=$(read_file record_result 2>/dev/null) || return 1
  grep -Fxq "id=$1" <<< "$result" && grep -Fxq "status=$2" <<< "$result"
}

begin_capture() {
  request "$1" "$2"
  wait_until result_is "$1" listening
}

live_has() {
  local live
  live=$(read_file live_events 2>/dev/null) || return 1
  grep -Fxq "id=$1" <<< "$live" && grep -Eq "^[0-9]+:$2$" <<< "$live"
}

observer_ready() {
  device "ls -l /proc/\$(cat ${scratch}_observer)/fd" | grep -Fq " -> ${nodes[115]}"
}

observed_taps() {
  awk '$1=="0001" && $2=="0073" && $3=="00000000" {n++} END {print n+0}' "$smoke_tmp/events"
}

tap_count_is() { [[ $(observed_taps) == "$1" ]]; }
control_tap() {
  emit_evdev_seq 115:1 115:0
  wait_until tap_count_is "$1"
}

# Only active Shell records for user 0 count. Android 10 also dumps enqueued,
# snoozed and historical records below the active section.
active_tags() {
  if (( $1 >= 30 )); then
    awk -F '[|]' '$1=="0" && $2=="com.android.shell" && $3~/^[0-9]+$/ {print $4}'
  else
    awk '
      /^  Notification List: *$/ { active=1; next }
      active && /^ ? ?[^ ]/ { active=0 }
      active && $1 ~ /^NotificationRecord\(/ && $2=="pkg=com.android.shell" &&
        $3=="user=UserHandle{0}" && $5 ~ /^tag=/ { print substr($5, 5) }'
  fi
}

tags_match() {
  local tags
  if (( sdk >= 30 )); then
    tags=$(device su 2000 cmd notification list | active_tags "$sdk") || return 1
  else
    tags=$(device dumpsys notification | active_tags "$sdk") || return 1
  fi
  awk -v b="$boot" -v c="$combo" -v f="$foreign" -v wb="$1" -v wc="$2" -v wf="${3:-1}" '
    {seen[$0]=1} END {exit !(seen[b]+0==wb && seen[c]+0==wc && seen[f]+0==wf)}
  ' <<< "$tags"
}

post() {
  local output
  output=$(device su 2000 cmd notification post -t Smoke "$1" Smoke 2>&1)
  [[ $output == *posting:* && $output != *Exception* ]] || fail "$output"
}

helper() {
  local output
  output=$(device "$daemon" --notifications "$1" 2>&1) || { fail "$output"; return 1; }
  [[ $output != *SecurityException* ]] || return 1
  if [[ $1 == visible ]]; then grep -Fx "$2" <<< "$output"; fi
}

tz_for_local_hour() {
  local utc offset zone
  utc=$(device date -u +%H) || return 1
  offset=$(( (10#$utc - $1 + 36) % 24 - 12 ))
  printf -v zone 'Etc/GMT%+d' "$offset"
  [[ $(device "TZ=$zone date +%H") == "$(printf '%02d' "$1")" ]] || return 1
  echo "$zone"
}

start_at_hour() {
  local zone hour attempt
  printf -v hour '%02d' "$1"
  for attempt in 1 2; do
    zone=$(tz_for_local_hour "$1")
    start_daemon "TZ=$zone"
    if log_since "$start_line" "^\[[0-9-]+ $hour:[0-9:]+\] lockemd starting"; then return 0; fi
    (( attempt == 1 )) || fail "daemon log hour did not match $hour"
    stop_daemon
  done
}

power_state() { device dumpsys power | grep -E "mWakefulness=($1)([[:space:]]|$)" >/dev/null; }
wake() { device input keyevent 224; wait_until power_state Awake; }
screen_off() { device input keyevent 223; wait_until power_state 'Asleep|Dozing'; }
dev_setting=development_settings_enabled
dev_is() { [[ $(device settings get global "$dev_setting") == "$1" ]]; }

# Terminate the remote reader first so adb drains its final output before exit.
stop_reader() {
  local pid rc=0
  pid=$(device cat "${scratch}_$1") || return 1
  [[ $pid =~ ^[0-9]+$ ]] || return 1
  device kill "$pid" || return 1
  wait "$2" || rc=$?
  (( rc == 143 || rc == 0 )) && wait_until pid_gone "$pid"
}

start_collector() {
  adb shell -T "echo \$\$ > ${scratch}_collector; exec logcat -T 1 -v brief" \
    </dev/null > "$smoke_tmp/logcat" &
  collector_adb=$!
  wait_until collector_ready
}

collector_ready() {
  if grep -Fq "begin-$collector_adb" "$smoke_tmp/logcat"; then return 0; fi
  device log -t LockemSmokeProbe "begin-$collector_adb"
  return 1
}

start_observer() {
  adb shell -T "echo \$\$ > ${scratch}_observer; exec getevent -q ${nodes[115]}" \
    </dev/null > "$smoke_tmp/events" &
  observer_adb=$!
  wait_until observer_ready
}

# The production helper deliberately cannot cancel arbitrary Shell tags.
prepare_sentinel_cleanup() {
  local sdk_root=${ANDROID_SDK_ROOT:-$ANDROID_HOME} jar d8
  jar=$(find "$sdk_root/platforms" -name android.jar | sort -V | tail -1)
  d8=$(find "$sdk_root/build-tools" -name d8 | sort -V | tail -1)
  javac -source 8 -target 8 -bootclasspath "$jar" -d "$smoke_tmp" tests/RemoveSentinel.java
  "$d8" --min-api 29 --lib "$jar" --output "$smoke_tmp" "$smoke_tmp/RemoveSentinel.class"
  adb push "$smoke_tmp/classes.dex" "${scratch}_cleanup.dex"
  device chmod 0444 "${scratch}_cleanup.dex"
}

remove_sentinel() {
  device "su 2000 env CLASSPATH=${scratch}_cleanup.dex app_process /system/bin RemoveSentinel $foreign" ||
    return 1
  wait_until tags_match 0 0 0
}

media_volume() {
  if (( sdk == 29 )); then device media volume --stream 3 "$@"
  else device cmd media_session volume --stream 3 "$@"; fi
}

get_volume() {
  media_volume --get 2>&1 | sed -n 's/.*volume is \([0-9]*\) .*/\1/p'
}

save_settings() {
  devopts=$(device settings get global "$dev_setting")
  stay_awake=$(device settings get global stay_on_while_plugged_in)
  power=$(device dumpsys power | sed -n 's/^ *mWakefulness=\([A-Za-z]*\)$/\1/p')
  volume=$(get_volume)
  [[ $devopts =~ ^(null|0|1)$ && $stay_awake =~ ^(null|[0-9]+)$ && $volume =~ ^[0-9]+$ ]]
  [[ $power =~ ^(Awake|Asleep|Dozing)$ ]]
  device settings put global stay_on_while_plugged_in 7
  wake
}

restore_setting() {
  if [[ $2 == null ]]; then device settings delete global "$1" || return 1
  else device settings put global "$1" "$2" || return 1; fi
  [[ $(device settings get global "$1") == "$2" ]]
}

restore_package() {
  local app=$1 state=${original[$1]} action=default-state
  [[ $(package_state "$app") != "$state" ]] || return 0
  if [[ $state == *enabled=1 ]]; then action=enable; fi
  device pm unhide --user 0 "$app" || return 1
  device pm "$action" --user 0 "$app" || return 1
  [[ $(package_state "$app") == "$state" ]]
}

# Some AVDs allow only one secondary user. Keep both profiles alive together.
reserve_profile_slots() {
  local max users needed
  max=$(device pm get-max-users)
  users=$(device pm list users)
  echo "$max"
  echo "$users"
  [[ $users == *'UserInfo{0:'* && $max =~ ([0-9]+)$ ]]
  max=${BASH_REMATCH[1]}
  needed=$(( $(grep -c 'UserInfo{' <<< "$users") + 2 ))
  if (( max < needed )); then
    user_limit=$(device getprop fw.max_users)
    [[ $user_limit =~ ^[0-9]*$ ]]
    user_limit_changed=1
    device setprop fw.max_users "$needed"
    device pm get-max-users | grep -E " $needed$"
  fi
}

supervisor_pids() { device "pgrep -f '(^|/)sh $mod/service.sh$'"; }
stopped() {
  device "test -z \"\$(pgrep -f '^$daemon$')\" && test -z \"\$(pgrep -f '(^|/)sh $mod/service.sh$')\""
}

cleanup() {
  local rc=$? key app id
  trap - ERR EXIT
  set +e
  if (( rc )); then device "test ! -f $log || tail -100 $log"; fi
  for key in "${!held[@]}"; do emit_evdev_seq "$key:0" || rc=1; done
  if [[ -n $observer_adb ]]; then stop_reader observer "$observer_adb" || rc=1; fi
  if [[ -n $collector_adb ]]; then stop_reader collector "$collector_adb" || rc=1; fi
  device "if [ -d $data ]; then touch $data/disable; fi" || rc=1
  if ! WAIT_SECONDS=8 wait_until stopped; then
    rc=1
    device "pkill -KILL -f '^$daemon$'; pkill -KILL -f '(^|/)sh $mod/service.sh$'"
  fi
  if [[ -n $daemon_adb ]]; then wait "$daemon_adb" || rc=1; fi
  if [[ -n $sentinel ]]; then
    helper all || rc=1
    remove_sentinel || rc=1
  fi
  for id in "${profiles[@]}"; do device pm remove-user --wait "$id" || rc=1; done
  if [[ -n $user_limit_changed ]]; then
    device "setprop fw.max_users '$user_limit'" || rc=1
    [[ $(device getprop fw.max_users) == "$user_limit" ]] || rc=1
  fi
  for app in "${!original[@]}"; do restore_package "$app" || rc=1; done
  if [[ -n $devopts ]]; then restore_setting "$dev_setting" "$devopts" || rc=1; fi
  if [[ -n $stay_awake ]]; then restore_setting stay_on_while_plugged_in "$stay_awake" || rc=1; fi
  if [[ -n $volume ]]; then
    media_volume --set "$volume" || rc=1
    [[ $(get_volume) == "$volume" ]] || rc=1
  fi
  case $power in
    Awake) wake || rc=1 ;;
    Asleep|Dozing) screen_off || rc=1 ;;
  esac
  device "rm -rf $mod $data ${scratch}_*" || rc=1
  rm -rf "$smoke_tmp" || rc=1
  exit "$rc"
}
