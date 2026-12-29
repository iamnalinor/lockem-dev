#!/system/bin/sh
# Removal can run before the framework starts. Preserve recovery data on failure.
LDIR=/data/adb/lockem
[ -d "$LDIR" ] || exit 0
touch "$LDIR/disable" || exit 1
pkill -f '^/data/adb/modules/lockem/bin/lockemd$' 2>/dev/null || true

failed=0
if command -v pm >/dev/null 2>&1 && [ -f "$LDIR/packages.list" ]; then
  while IFS= read -r pkg || [ -n "$pkg" ]; do
    case "$pkg" in ''|\#*|*[!A-Za-z0-9._]*) continue ;; esac
    timeout 15 pm unhide "$pkg" </dev/null || failed=1
    timeout 15 pm enable "$pkg" </dev/null || failed=1
    timeout 15 pm enable --user 0 "$pkg" </dev/null || failed=1
  done < "$LDIR/packages.list" || failed=1
else
  failed=1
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
