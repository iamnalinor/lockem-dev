#!/system/bin/sh
# Removal can run before the framework starts. Preserve recovery data on failure.
LDIR=/data/adb/lockem
[ -d "$LDIR" ] || exit 0
touch "$LDIR/disable" || exit 1
daemon='^/data/adb/modules/lockem/bin/lockemd$'
pkill -f "$daemon" 2>/dev/null || true
left=5
while pgrep -f "$daemon" >/dev/null 2>&1; do
  if [ "$left" = 0 ]; then
    echo "lockem: daemon still running, keeping $LDIR for recovery"
    exit 1
  fi
  sleep 1
  left=$((left - 1))
done

# AOSP has no cmd notification cancel. As in the daemon, cancel only our two
# Shell tags. The notification service may not exist during early boot.
CLASSPATH=/data/adb/modules/lockem/bin/labeldump.dex timeout 3 app_process /system/bin \
  com.lockem.ShellNotifications all </dev/null >/dev/null 2>&1 || true
failed=0
if [ -e "$LDIR/packages.list" ]; then
  if [ ! -f "$LDIR/packages.list" ] || ! command -v pm >/dev/null 2>&1; then
    failed=1
  else
    while IFS= read -r pkg || [ -n "$pkg" ]; do
      # Match config_load trimming, including CRLF and tabs.
      pkg=${pkg#"${pkg%%[![:space:]]*}"}
      pkg=${pkg%"${pkg##*[![:space:]]}"}
      case "$pkg" in ''|\#*|*[!A-Za-z0-9._]*) continue ;; esac
      timeout 15 pm unhide "$pkg" </dev/null || failed=1
      timeout 15 pm enable --user 0 "$pkg" </dev/null ||
        timeout 15 pm enable "$pkg" </dev/null || failed=1
    done < "$LDIR/packages.list" || failed=1
  fi
fi

if [ -f "$LDIR/state" ]; then
  prev=$(sed -n 's/^devopts_prev=//p' "$LDIR/state")
  case "$prev" in
    null) timeout 15 settings delete global development_settings_enabled || failed=1 ;;
    0|1) timeout 15 settings put global development_settings_enabled "$prev" || failed=1 ;;
    *) failed=1 ;;
  esac
fi

if [ "$failed" = 0 ]; then
  rm -rf "$LDIR"
else
  echo "lockem: rollback incomplete, keeping $LDIR for recovery"
  exit 1
fi
