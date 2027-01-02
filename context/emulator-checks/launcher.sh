#!/usr/bin/env bash
# Step 15 probe: Launcher3 icon placement DB under root on Android 11 (API 30) and Android 17 (API 37.0).
. "$(dirname "$0")/lib.sh"

TMPDIR=$(mktemp -d)
trap 'rm -rf "$TMPDIR"' EXIT

sql_q() {
  local db=$1 mode=$2 sql=$3
  printf '%s' "$sql" > "$TMPDIR/q.sql"
  adb push "$TMPDIR/q.sql" /data/local/tmp/q.sql >/dev/null 2>&1
  q "CLASSPATH=/data/local/tmp/sql.jar app_process /system/bin Sql '$db' '$mode' @/data/local/tmp/q.sql" | tr -d '\r'
}

dump_favs() {
  local db=$1 filter=${2:-1=1}
  local cols
  cols=$(python3 - "$TMPDIR/schema.tsv" <<'PY'
import sys
want = ["_id", "title", "container", "screen", "cellX", "cellY", "spanX", "spanY",
        "itemType", "rank", "profileId", "appWidgetId", "restored", "options", "intent"]
have = set()
with open(sys.argv[1]) as f:
    for line in f.read().splitlines()[1:]:
        parts = line.split("|")
        if len(parts) >= 2:
            have.add(parts[1])
chosen = [c for c in want if c in have]
print(", ".join(chosen))
PY
)
  sql_q "$db" ro "SELECT $cols FROM favorites WHERE $filter ORDER BY container, screen, cellY, cellX, rank, _id;"
}

dump_favs_all() {
  local db=$1
  dump_favs "$db" "1=1"
}

dump_favs_probes() {
  local db=$1
  dump_favs "$db" "intent LIKE '%probe.l%' OR title IN ('LOne','LTwo','LThree','ProbeFolder','ProbeFolder2') OR itemType=2"
}

ui_check() {
  local tag=$1 snap=${2:-0}
  q "rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml >/dev/null 2>&1" || true
  adb pull /sdcard/ui.xml "$logs/${tag}.xml" >/dev/null 2>&1 || true
  if [[ $snap == 1 ]]; then
    adb exec-out screencap -p > "$logs/${tag}.png" 2>/dev/null || true
  fi
  python3 - "$logs/${tag}.xml" "$tag" <<'PY'
import os, re, sys, xml.etree.ElementTree as ET
path, tag = sys.argv[1], sys.argv[2]
if not os.path.exists(path):
    print(f"[UI {tag}] no xml")
    sys.exit(0)
try:
    root = ET.parse(path).getroot()
except Exception as e:
    print(f"[UI {tag}] parse err: {e}")
    sys.exit(0)
hits = []
for node in root.iter("node"):
    txt = node.attrib.get("text", "")
    desc = node.attrib.get("content-desc", "")
    bounds = node.attrib.get("bounds", "")
    cls = node.attrib.get("class", "").split(".")[-1]
    if re.search(r"LOne|LTwo|LThree|ProbeFolder|Folder", txt + " " + desc):
        hits.append(f"  {cls} text={txt!r} desc={desc!r} bounds={bounds}")
print(f"[UI {tag}] matches={len(hits)}")
for h in hits:
    print(h)
PY
}

fix_db_perms() {
  q "chown $DB_UID_GID '$DB_DIR'/*.db* 2>/dev/null || true; chmod 660 '$DB_DIR'/*.db* 2>/dev/null || true; chcon '$DB_SECTX' '$DB_DIR'/*.db* 2>/dev/null || true"
}

# Stop Launcher3 before editing (note: Quickstep may auto-respawn via SystemUI binding!).
# Always pair with reload_launcher() AFTER finishing DB edits + fix_db_perms().
stop_launcher() {
  q "am start -W -n com.android.settings/.Settings >/dev/null 2>&1" || true
  sleep 1
  q "am force-stop $LAUNCHER_PKG"
  local p
  p=$(q "pidof $LAUNCHER_PKG" | tr -d '\r')
  echo "stop_launcher immediate pidof=${p:-<stopped>}"
}

# Force-stop Launcher3 AFTER edits are committed & permissions restored, so the fresh process
# loads the new DB from disk cleanly (avoiding stale in-memory BgDataModel from Quickstep respawn).
reload_launcher() {
  local prev_pid
  prev_pid=$(q "pidof $LAUNCHER_PKG" | tr -d '\r')
  fix_db_perms
  q "am force-stop $LAUNCHER_PKG"
  sleep 1
  q "am start -W -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1" || true
  local i p
  for i in $(seq 15); do
    p=$(q "pidof $LAUNCHER_PKG" | tr -d '\r')
    [[ -n $p ]] && break
    sleep 1
  done
  sleep 5
  echo "reload_launcher prev_pid=${prev_pid:-<none>} new_pid=${p:-<none>}"
}

# Step 6 daemon/src/android.c exact commands:
# Root hide: cmd package disable --user 0 <pkg> (fallback disable-user), then cmd package hide --user 0 <pkg>
# Root show: cmd package unhide --user 0 <pkg>, then cmd package enable --user 0 <pkg>
hide_root() {
  local pkg=$1
  run "cmd package disable --user 0 $pkg || cmd package disable-user --user 0 $pkg"
  run "cmd package hide --user 0 $pkg"
  run "dumpsys package $pkg | grep -E 'User 0:' | head -2"
}

show_root() {
  local pkg=$1
  run "cmd package unhide --user 0 $pkg"
  run "cmd package enable --user 0 $pkg"
  run "dumpsys package $pkg | grep -E 'User 0:' | head -2"
}

# Step 6 daemon/src/android.c Light commands:
hide_light() {
  local pkg=$1
  run "cmd package disable-user --user 0 $pkg"
  run "dumpsys package $pkg | grep -E 'User 0:' | head -2"
}

show_light() {
  local pkg=$1
  run "cmd package enable --user 0 $pkg"
  run "dumpsys package $pkg | grep -E 'User 0:' | head -2"
}

build_insert_sql() {
  local title=$1 intent=$2 container=$3 screen=$4 cx=$5 cy=$6 sx=$7 sy=$8 itype=$9 rank=${10}
  python3 - "$TMPDIR/schema.tsv" "$title" "$intent" "$container" "$screen" "$cx" "$cy" "$sx" "$sy" "$itype" "$rank" <<'PY'
import sys
schema_path, title, intent, container, screen, cx, cy, sx, sy, itype, rank = sys.argv[1:]
have = set()
with open(schema_path) as f:
    for line in f.read().splitlines()[1:]:
        parts = line.split("|")
        if len(parts) >= 2:
            have.add(parts[1])

def qstr(s):
    if s == "NULL":
        return "NULL"
    return "'" + s.replace("'", "''") + "'"

vals = {
    "title": qstr(title),
    "intent": qstr(intent),
    "container": container,
    "screen": screen,
    "cellX": cx,
    "cellY": cy,
    "spanX": sx,
    "spanY": sy,
    "itemType": itype,
    "appWidgetId": "-1",
    "profileId": "0",
    "rank": rank,
    "restored": "0",
    "options": "0",
}
cols = [k for k in vals if k in have]
vlist = [vals[k] for k in cols]
print(f"INSERT INTO favorites ({', '.join(cols)}) VALUES ({', '.join(vlist)});")
PY
}

build_insert_with_id_sql() {
  local id=$1 title=$2 intent=$3 container=$4 screen=$5 cx=$6 cy=$7 sx=$8 sy=$9 itype=${10} rank=${11}
  python3 - "$TMPDIR/schema.tsv" "$id" "$title" "$intent" "$container" "$screen" "$cx" "$cy" "$sx" "$sy" "$itype" "$rank" <<'PY'
import sys
schema_path, rid, title, intent, container, screen, cx, cy, sx, sy, itype, rank = sys.argv[1:]
have = set()
with open(schema_path) as f:
    for line in f.read().splitlines()[1:]:
        parts = line.split("|")
        if len(parts) >= 2:
            have.add(parts[1])

def qstr(s):
    if s == "NULL":
        return "NULL"
    return "'" + s.replace("'", "''") + "'"

vals = {
    "_id": rid,
    "title": qstr(title),
    "intent": qstr(intent),
    "container": container,
    "screen": screen,
    "cellX": cx,
    "cellY": cy,
    "spanX": sx,
    "spanY": sy,
    "itemType": itype,
    "appWidgetId": "-1",
    "profileId": "0",
    "rank": rank,
    "restored": "0",
    "options": "0",
}
cols = [k for k in vals if k in have]
vlist = [vals[k] for k in cols]
print(f"INSERT INTO favorites ({', '.join(cols)}) VALUES ({', '.join(vlist)});")
PY
}

app_intent() {
  local pkg=$1
  echo "#Intent;action=android.intent.action.MAIN;category=android.intent.category.LAUNCHER;launchFlags=0x10200000;package=${pkg};component=${pkg}/.Main;end"
}

# Canonical Launcher3 Intent.toUri(0) format observed in favorites:
# #Intent;action=android.intent.action.MAIN;category=android.intent.category.LAUNCHER;launchFlags=0x10200000;package=<pkg>;component=<pkg>/.Main;end
insert_app() {
  local db=$1 title=$2 pkg=$3 container=$4 screen=$5 cx=$6 cy=$7 rank=${8:-0}
  local intent sql
  intent=$(app_intent "$pkg")
  sql=$(build_insert_sql "$title" "$intent" "$container" "$screen" "$cx" "$cy" 1 1 0 "$rank")
  echo "SQL: $sql"
  sql_q "$db" exec "$sql"
}

# Atomically create a folder + its children in a single SQLite transaction so Quickstep respawn
# can never observe an empty or 1-item folder mid-write.
create_folder_tx() {
  local db=$1 title=$2 screen=$3 cx=$4 cy=$5
  shift 5
  # Remaining args: "Title:pkg" pairs
  local max_id fid sql_block rank=0 entry t p
  max_id=$(sql_q "$db" ro "SELECT COALESCE(MAX(_id), 0) FROM favorites;" | tail -1)
  fid=$((max_id + 1))
  sql_block=$(build_insert_with_id_sql "$fid" "$title" "NULL" -100 "$screen" "$cx" "$cy" 1 1 2 0)
  for entry in "$@"; do
    t=${entry%%:*}
    p=${entry#*:}
    sql_block+=$'\n'$(build_insert_sql "$t" "$(app_intent "$p")" "$fid" 0 "$rank" 0 1 1 0 "$rank")
    rank=$((rank + 1))
  done
  sql_q "$db" tx "$sql_block" >&2
  echo "$fid"
}

compute_nearest_free() {
  local db=$1 target_screen=$2 target_x=$3 target_y=$4 cols=$5 rows=$6 reserve_row0=${7:-0}
  dump_favs_all "$db" > "$TMPDIR/favs_now.tsv"
  python3 - "$TMPDIR/favs_now.tsv" "$target_screen" "$target_x" "$target_y" "$cols" "$rows" "$reserve_row0" <<'PY'
import sys
path, ts, tx, ty, cols, rows, r0 = sys.argv[1:]
ts, tx, ty, cols, rows, r0 = int(ts), int(tx), int(ty), int(cols), int(rows), int(r0)
with open(path) as f:
    lines = f.read().splitlines()
hdr = lines[0].split("|")
idx = {name: i for i, name in enumerate(hdr)}
occ = {}
screens = {ts}
for line in lines[1:]:
    p = line.split("|")
    if len(p) != len(hdr):
        continue
    try:
        cont = int(p[idx["container"]])
        scr = int(p[idx["screen"]])
        cx = int(p[idx["cellX"]])
        cy = int(p[idx["cellY"]])
        sx = max(1, int(p[idx["spanX"]]))
        sy = max(1, int(p[idx["spanY"]]))
    except ValueError:
        continue
    if cont != -100:
        continue
    screens.add(scr)
    s = occ.setdefault(scr, set())
    for dx in range(sx):
        for dy in range(sy):
            s.add((cx + dx, cy + dy))

def free_on(scr):
    used = occ.get(scr, set())
    cands = []
    for y in range(rows):
        if scr == 0 and r0 and y == 0:
            continue
        for x in range(cols):
            if (x, y) not in used:
                man = abs(x - tx) + abs(y - ty)
                euc = (x - tx) ** 2 + (y - ty) ** 2
                cands.append((man, euc, y, x))
    cands.sort()
    return cands

cands = free_on(ts)
if cands:
    _, _, y, x = cands[0]
    print(f"{ts} {x} {y}")
    sys.exit(0)
for scr in sorted(screens, key=lambda s: (abs(s - ts), s)):
    if scr == ts:
        continue
    cands = free_on(scr)
    if cands:
        _, _, y, x = cands[0]
        print(f"{scr} {x} {y}")
        sys.exit(0)
new_scr = max(screens) + 1
print(f"{new_scr} 0 0")
PY
}

# ============================================================================
device_info
as_root
q "wm dismiss-keyguard" || true
q "settings put system screen_off_timeout 600000" || true
q "am start -W -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1" || true
sleep 6

adb push "$here/out/sql.jar" /data/local/tmp/sql.jar >/dev/null
install l1.apk
install l2.apk
install l3.apk
sleep 5

# ============================================================================
section "Q1: LAUNCHER PACKAGE, FILES, SCHEMA, GRID SIZE, SQLITE3"
run "which sqlite3 || echo 'NO_SQLITE3_BINARY'"
run "cmd role get-role-holders android.app.role.HOME"
run "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"
run "pm list packages | grep -i launcher"

# Universal HOME package resolution (cmd role get-role-holders does not exist on API 30!)
LAUNCHER_PKG=$(q "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME" | tr -d '\r' | grep '/' | tail -1 | cut -d/ -f1)
echo "Detected LAUNCHER_PKG=$LAUNCHER_PKG"
DATA_DIR="/data/user/0/$LAUNCHER_PKG"
DB_DIR="$DATA_DIR/databases"

# Ensure launcher has created its DB
for _ in $(seq 15); do
  if [[ -n $(q "ls '$DB_DIR'/*.db 2>/dev/null" | tr -d '\r') ]]; then
    break
  fi
  sleep 2
done

run "dumpsys package $LAUNCHER_PKG | grep -E 'versionCode=|versionName=|userId=|appId='"
echo "--- Launcher3 declared ContentProviders & permissions ---"
run "dumpsys package $LAUNCHER_PKG | grep -A 5 -E 'Provider\\{.*(LauncherProvider|GridOptions|LauncherCustomization)|authority=.*launcher3|ACCESS_LAUNCHER_DATA|READ_SETTINGS|WRITE_SETTINGS|GRID_CONTROL' | head -60"
echo "--- Permission protection levels ---"
run "dumpsys package permission android.permission.ACCESS_LAUNCHER_DATA com.android.launcher3.permission.READ_SETTINGS com.android.launcher3.permission.WRITE_SETTINGS com.android.launcher3.permission.GRID_CONTROL 2>&1 | grep -E 'Permission \\[|prot=|sourcePackage=' | head -30"

run "ls -laZ '$DATA_DIR'"
run "ls -laZ '$DB_DIR'"
run "ls -laZ '$DATA_DIR/shared_prefs'"
run "ls -laZ '$DATA_DIR/files' '$DATA_DIR/cache' '$DATA_DIR/code_cache' 2>&1"

echo "--- shared_prefs contents ---"
for f in $(q "ls '$DATA_DIR/shared_prefs'/*.xml 2>/dev/null" | tr -d '\r'); do
  echo ">>> $f"
  q "cat '$f'"
done

echo "--- content grid_control (as root) ---"
run "content query --uri content://${LAUNCHER_PKG}.grid_control/list_options"
run "content query --uri content://${LAUNCHER_PKG}.grid_control/default_grid"
echo "--- dumpsys activity top (grid / CellLayout / InvariantDeviceProfile) ---"
run "dumpsys activity top | grep -iE 'CellLayout|InvariantDeviceProfile|mCountX|mCountY|numColumns|numRows|gridName|dbFile|Hotseat' | head -40"

echo "--- inspect every .db file in $DB_DIR ---"
ACTIVE_DB=""
for db in $(q "ls -t '$DB_DIR'/*.db 2>/dev/null" | tr -d '\r'); do
  echo ">>> DB: $db"
  sql_q "$db" ro "PRAGMA user_version;"
  sql_q "$db" ro "PRAGMA journal_mode;"
  sql_q "$db" ro "SELECT type, name, sql FROM sqlite_master;"
  has_fav=$(sql_q "$db" ro "SELECT name FROM sqlite_master WHERE type='table' AND name='favorites';" | tail -n +2)
  if [[ $has_fav == "favorites" ]]; then
    echo ">>> PRAGMA table_info(favorites) for $db:"
    sql_q "$db" ro "PRAGMA table_info(favorites);"
    echo ">>> favorites count for $db:"
    sql_q "$db" ro "SELECT COUNT(*) FROM favorites;"
    if [[ -z $ACTIVE_DB ]]; then
      ACTIVE_DB="$db"
    fi
  fi
done

PREF_DB=$(q "grep -hoE 'launcher[^<\" ]*\.db' '$DATA_DIR/shared_prefs'/*.xml 2>/dev/null | head -1" | tr -d '\r')
if [[ -n $PREF_DB ]] && [[ -n $(q "ls '$DB_DIR/$PREF_DB' 2>/dev/null" | tr -d '\r') ]]; then
  ACTIVE_DB="$DB_DIR/$PREF_DB"
fi
echo "Selected ACTIVE_DB=$ACTIVE_DB (PREF_DB=${PREF_DB:-<none>})"

sql_q "$ACTIVE_DB" ro "PRAGMA table_info(favorites);" > "$TMPDIR/schema.tsv"
echo "--- ALL current favorites in $ACTIVE_DB ---"
dump_favs_all "$ACTIVE_DB"

if [[ $(sql_q "$ACTIVE_DB" ro "SELECT name FROM sqlite_master WHERE type='table' AND name='workspaceScreens';" | tail -n +2) == "workspaceScreens" ]]; then
  echo "--- workspaceScreens ---"
  sql_q "$ACTIVE_DB" ro "SELECT * FROM workspaceScreens;"
fi

DB_UID_GID=$(q "stat -c '%u:%g' '$ACTIVE_DB'" | tr -d '\r')
DB_SECTX=$(q "ls -Z '$ACTIVE_DB'" | tr -d '\r' | awk '{print $1}')
echo "DB_UID_GID=$DB_UID_GID DB_SECTX=$DB_SECTX"

GRID_INFO=$(python3 - "$ACTIVE_DB" "$(q "content query --uri content://${LAUNCHER_PKG}.grid_control/list_options" | tr -d '\r')" "$(q "cat '$DATA_DIR/shared_prefs'/*.xml 2>/dev/null" | tr -d '\r')" <<'PY'
import re, sys
db, gc, prefs = sys.argv[1], sys.argv[2], sys.argv[3]
for line in gc.splitlines():
    if "is_default=true" in line:
        mc = re.search(r"cols=(\d+)", line)
        mr = re.search(r"rows=(\d+)", line)
        if mc and mr:
            print(f"{mc.group(1)} {mr.group(1)} grid_control")
            sys.exit(0)
m = re.search(r"launcher_(\d+)_by_(\d+)\.db", db)
if m:
    print(f"{m.group(1)} {m.group(2)} db_filename")
    sys.exit(0)
m = re.search(r"migration_src_workspace_size\">(\d+),(\d+)<", prefs)
if m:
    print(f"{m.group(1)} {m.group(2)} shared_prefs_workspace_size")
    sys.exit(0)
m = re.search(r"(\d+)_by_(\d+)", prefs)
if m:
    print(f"{m.group(1)} {m.group(2)} shared_prefs_grid_name")
    sys.exit(0)
print("4 5 fallback_4x5")
PY
)
read -r GRID_COLS GRID_ROWS GRID_SRC <<< "$GRID_INFO"
echo "Detected grid: ${GRID_COLS}x${GRID_ROWS} (source: $GRID_SRC)"

q "rm -rf /data/local/tmp/launcher_backup && mkdir -p /data/local/tmp/launcher_backup && cp -a '$DB_DIR'/. /data/local/tmp/launcher_backup/"

# ============================================================================
section "Q3: READING WITHOUT ROOT (UNPRIVILEGED APP WITHOUT/WITH <queries> + ADB SHELL)"
q "logcat -c"
run "am start -W -n probe.l1/.ReadProbe --es db_path '$ACTIVE_DB'"
sleep 2
run "logcat -d -s LPROBE"

q "logcat -c"
run "am start -W -n probe.l2/.ReadProbe"
sleep 2
run "logcat -d -s LPROBE2"

echo "--- Test as ADB shell (UID 2000, no root) ---"
as_shell
run "content query --uri content://${LAUNCHER_PKG}.settings/favorites"
run "content query --uri content://${LAUNCHER_PKG}.grid_control/list_options"
run "ls -la '$DB_DIR' 2>&1"
as_root

# ============================================================================
section "Q4a: FORCE-STOP BEHAVIOR (HOME FOREGROUND vs SETTINGS FOREGROUND)"
reload_launcher
echo "-- force-stop while HOME is in foreground:"
q "am force-stop $LAUNCHER_PKG"
sleep 1
run "pidof $LAUNCHER_PKG || echo 'stopped_1s'"
sleep 3
run "pidof $LAUNCHER_PKG || echo 'stopped_4s'"

echo "-- force-stop while Settings is in foreground:"
q "am start -W -n com.android.settings/.Settings >/dev/null 2>&1" || true
sleep 1
q "am force-stop $LAUNCHER_PKG"
sleep 1
run "pidof $LAUNCHER_PKG || echo 'stopped_1s'"
sleep 3
run "pidof $LAUNCHER_PKG || echo 'stopped_4s'"

# ============================================================================
section "Q4b: ROOT WRITE (STOP -> BACKUP -> INSERT -> FIX PERMS -> RELOAD), CACHE & CELL VERIFICATION"
stop_launcher
q "rm -rf /data/local/tmp/launcher_backup_q4 && mkdir -p /data/local/tmp/launcher_backup_q4 && cp -a '$DB_DIR'/. /data/local/tmp/launcher_backup_q4/"

sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%';"

read -r C1_SCR C1_X C1_Y <<< "$(compute_nearest_free "$ACTIVE_DB" 0 0 2 "$GRID_COLS" "$GRID_ROWS" 1)"
echo "Chosen C1 = screen=$C1_SCR cellX=$C1_X cellY=$C1_Y"
insert_app "$ACTIVE_DB" "LOne" "probe.l1" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0

read -r C2_SCR C2_X C2_Y <<< "$(compute_nearest_free "$ACTIVE_DB" 0 $((GRID_COLS - 1)) $((GRID_ROWS - 1)) "$GRID_COLS" "$GRID_ROWS" 1)"
echo "Chosen C2 = screen=$C2_SCR cellX=$C2_X cellY=$C2_Y"

echo "--- DB dir permissions right after root Sql write (BEFORE fix_db_perms) ---"
run "ls -laZ '$DB_DIR'"
fix_db_perms
echo "--- DB dir permissions AFTER fix_db_perms ---"
run "ls -laZ '$DB_DIR'"

# Reload launcher WITHOUT clearing any cache/app_icons.db
reload_launcher
echo "--- favorites after Q4b insert at C1 (no cache clear) ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q4_c1" 1

# Move LOne from C1 to C2 (still without clearing cache) to prove exact cell placement via UI bounds
stop_launcher
sql_q "$ACTIVE_DB" exec "UPDATE favorites SET screen=$C2_SCR, cellX=$C2_X, cellY=$C2_Y WHERE intent LIKE '%probe.l1%';"
reload_launcher
echo "--- favorites after Q4b move to C2 ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q4_c2" 1

# Check whether (screen=0, cellX=0, cellY=0) is accepted or reserved by QSB/Smartspace
echo "--- Check (screen=0, cellX=0, cellY=0) behavior ---"
ROW0_USED=$(sql_q "$ACTIVE_DB" ro "SELECT COUNT(*) FROM favorites WHERE container=-100 AND screen=0 AND cellY=0;" | tail -1)
echo "Rows in DB on screen=0 cellY=0: $ROW0_USED"
if [[ $ROW0_USED == 0 ]]; then
  stop_launcher
  sql_q "$ACTIVE_DB" exec "UPDATE favorites SET screen=0, cellX=0, cellY=0 WHERE intent LIKE '%probe.l1%';"
  reload_launcher
  echo "--- favorites after placing LOne at (0,0,0) ---"
  dump_favs_probes "$ACTIVE_DB"
  ui_check "q4_row0" 0
fi

# ============================================================================
section "Q2: HIDE & SHOW WITH STEP 6 COMMANDS (ROOT AND LIGHT)"
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%';"
insert_app "$ACTIVE_DB" "LOne" "probe.l1" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
insert_app "$ACTIVE_DB" "LTwo" "probe.l2" -100 "$C2_SCR" "$C2_X" "$C2_Y" 0
reload_launcher

echo "--- BEFORE hide (both LOne and LTwo MUST be visible in DB and UI) ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q2_before" 0

echo "--- Q2a: Hide probe.l1 with Root commands (disable + hide) ---"
hide_root probe.l1
q "input keyevent KEYCODE_HOME"
sleep 6
echo "--- WHILE probe.l1 hidden (Root) ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q2_root_hidden" 0

echo "--- Q2a: Show probe.l1 with Root commands (unhide + enable) ---"
show_root probe.l1
q "input keyevent KEYCODE_HOME"
sleep 8
echo "--- AFTER probe.l1 shown (Root, before launcher restart) ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q2_root_shown" 0

echo "--- Q2b: Hide probe.l2 with Light command (disable-user) ---"
hide_light probe.l2
q "input keyevent KEYCODE_HOME"
sleep 6
echo "--- WHILE probe.l2 hidden (Light) ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q2_light_hidden" 0

echo "--- Q2b: Show probe.l2 with Light command (enable) ---"
show_light probe.l2
q "input keyevent KEYCODE_HOME"
sleep 8
echo "--- AFTER probe.l2 shown (Light) ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q2_light_shown" 0

# ============================================================================
section "Q5: WRITING WHILE LAUNCHER IS RUNNING"
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%';"
insert_app "$ACTIVE_DB" "LThree" "probe.l3" -100 "$C2_SCR" "$C2_X" "$C2_Y" 0
fix_db_perms
q "rm -rf /data/local/tmp/launcher_backup_q5 && mkdir -p /data/local/tmp/launcher_backup_q5 && cp -a '$DB_DIR'/. /data/local/tmp/launcher_backup_q5/"
reload_launcher

PID_BEFORE=$(q "pidof $LAUNCHER_PKG" | tr -d '\r')
echo "Launcher PID before live write: $PID_BEFORE"
ui_check "q5_baseline" 0
q "logcat -c"

echo "--- Q5a: Insert LOne at C1 and move LThree to (0,1,2) in DB while Launcher3 is RUNNING ---"
insert_app "$ACTIVE_DB" "LOne" "probe.l1" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
sql_q "$ACTIVE_DB" exec "UPDATE favorites SET cellX=1, cellY=2 WHERE intent LIKE '%probe.l3%';"
run "ls -laZ '$DB_DIR'"
fix_db_perms
sleep 4
echo "Launcher PID after live write: $(q "pidof $LAUNCHER_PKG" | tr -d '\r')"
echo "Check UI WITHOUT restarting launcher (does LOne appear or LThree move?):"
ui_check "q5a_before_restart" 0

echo "--- Q5b: Trigger Launcher3 DB write while running (hide/show LThree) ---"
hide_root probe.l3
sleep 5
show_root probe.l3
sleep 5
echo "Launcher PID after trigger: $(q "pidof $LAUNCHER_PKG" | tr -d '\r')"
echo "--- favorites in DB after live write + launcher activity ---"
dump_favs_probes "$ACTIVE_DB"
sql_q "$ACTIVE_DB" ro "PRAGMA integrity_check;"
run "logcat -d | grep -iE 'SQLite|database|corrupt|readonly|ModelWriter|LauncherProvider|EACCES' | tail -25"

echo "--- Q5c: Replace DB file via cp while Launcher3 is running (stale FD / unlinked inode test) ---"
q "logcat -c"
q "cp /data/local/tmp/launcher_backup_q5/$(basename "$ACTIVE_DB") '$ACTIVE_DB'"
fix_db_perms
echo "Replaced $ACTIVE_DB with pre-Q5 backup while PID $(q "pidof $LAUNCHER_PKG" | tr -d '\r') still running."
dump_favs_probes "$ACTIVE_DB"
ui_check "q5c_after_cp_before_restart" 0
echo "Now hide/show LThree to see if running launcher writes to unlinked inode or new file:"
hide_root probe.l3
sleep 5
echo "DB contents on disk right after running launcher processed hide of LThree:"
dump_favs_probes "$ACTIVE_DB"
show_root probe.l3
sleep 5
sql_q "$ACTIVE_DB" ro "PRAGMA integrity_check;"
run "logcat -d | grep -iE 'SQLite|database|corrupt|readonly|ModelWriter|LauncherProvider|EACCES' | tail -25"

# Clean restore after Q5
stop_launcher
q "rm -f '$DB_DIR'/*.db* && cp -a /data/local/tmp/launcher_backup_q5/. '$DB_DIR'/"
reload_launcher

# ============================================================================
section "Q6: OCCUPIED CELL, NEAREST FREE CELL, FOLDER, 2-ITEM FOLDER, DELETED FOLDER"
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%' OR title IN ('ProbeFolder','ProbeFolder2');"
insert_app "$ACTIVE_DB" "LOne" "probe.l1" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
reload_launcher

echo "--- Q6a: Normal free spot restore ---"
echo "Saved LOne at ($C1_SCR, $C1_X, $C1_Y)"
ui_check "q6a_before" 0
hide_root probe.l1
sleep 5
show_root probe.l1
sleep 5
stop_launcher
read -r N_SCR N_X N_Y <<< "$(compute_nearest_free "$ACTIVE_DB" "$C1_SCR" "$C1_X" "$C1_Y" "$GRID_COLS" "$GRID_ROWS" 1)"
echo "Q6a nearest free for ($C1_SCR,$C1_X,$C1_Y) -> ($N_SCR,$N_X,$N_Y)"
insert_app "$ACTIVE_DB" "LOne" "probe.l1" -100 "$N_SCR" "$N_X" "$N_Y" 0
reload_launcher
dump_favs_probes "$ACTIVE_DB"
ui_check "q6a_normal" 0

echo "--- Q6b: Occupied spot (LTwo takes C1 while LOne is hidden) ---"
hide_root probe.l1
sleep 5
stop_launcher
insert_app "$ACTIVE_DB" "LTwo" "probe.l2" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
reload_launcher
echo "Foreign icon LTwo now occupies C1=($C1_SCR,$C1_X,$C1_Y):"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6b_before_restore" 0

show_root probe.l1
sleep 5
stop_launcher
read -r N_SCR N_X N_Y <<< "$(compute_nearest_free "$ACTIVE_DB" "$C1_SCR" "$C1_X" "$C1_Y" "$GRID_COLS" "$GRID_ROWS" 1)"
echo "Q6b target ($C1_SCR,$C1_X,$C1_Y) is occupied -> computed nearest free: ($N_SCR,$N_X,$N_Y)"
insert_app "$ACTIVE_DB" "LOne" "probe.l1" -100 "$N_SCR" "$N_X" "$N_Y" 0
reload_launcher
echo "After Q6b restore (LTwo MUST stay at C1, LOne at nearest free):"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6b_after_restore" 1

echo "--- Q6c-1: Inside a 3-item folder (LOne, LTwo, LThree) ---"
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%' OR title IN ('ProbeFolder','ProbeFolder2');"
F_ID=$(create_folder_tx "$ACTIVE_DB" "ProbeFolder" "$C1_SCR" "$C1_X" "$C1_Y" "LOne:probe.l1" "LTwo:probe.l2" "LThree:probe.l3")
echo "Created 3-item ProbeFolder _id=$F_ID at ($C1_SCR,$C1_X,$C1_Y) in single SQLite tx"
reload_launcher
echo "Before hiding LOne from 3-item folder:"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6c_3item_before" 0

hide_root probe.l1
sleep 6
echo "While LOne hidden from 3-item folder:"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6c_3item_hidden" 0

show_root probe.l1
sleep 6
stop_launcher
FOLDER_ALIVE=$(sql_q "$ACTIVE_DB" ro "SELECT COUNT(*) FROM favorites WHERE _id=$F_ID AND itemType=2;" | tail -1)
echo "3-item folder alive check: $FOLDER_ALIVE"
NEXT_RANK=$(sql_q "$ACTIVE_DB" ro "SELECT COALESCE(MAX(rank), -1) + 1 FROM favorites WHERE container=$F_ID;" | tail -1)
echo "Restoring LOne into folder $F_ID at rank=$NEXT_RANK"
insert_app "$ACTIVE_DB" "LOne" "probe.l1" "$F_ID" 0 "$NEXT_RANK" 0 "$NEXT_RANK"
reload_launcher
echo "After restoring LOne into 3-item folder:"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6c_3item_restored" 1

echo "--- Q6c-2: Inside a 2-item folder (LOne + LTwo) - does Launcher3 dissolve 1-item folder? ---"
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%' OR title IN ('ProbeFolder','ProbeFolder2');"
F2_ID=$(create_folder_tx "$ACTIVE_DB" "ProbeFolder2" "$C1_SCR" "$C1_X" "$C1_Y" "LOne:probe.l1" "LTwo:probe.l2")
echo "Created 2-item ProbeFolder2 _id=$F2_ID at ($C1_SCR,$C1_X,$C1_Y) in single SQLite tx"
reload_launcher
echo "Before hiding LOne from 2-item folder:"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6c_2item_before" 0

hide_root probe.l1
sleep 6
echo "While LOne hidden from 2-item folder (check if folder dissolved and LTwo promoted to desktop!):"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6c_2item_hidden" 0
show_root probe.l1
sleep 5

echo "--- Q6d: Deleted folder fallback + orphan negative control ---"
F_DEL=99999
stop_launcher
DEL_CHECK=$(sql_q "$ACTIVE_DB" ro "SELECT COUNT(*) FROM favorites WHERE _id=$F_DEL AND itemType=2;" | tail -1)
echo "Deleted folder _id=$F_DEL exists=$DEL_CHECK -> fallback to desktop near ($C1_SCR,$C1_X,$C1_Y)"
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%' OR title IN ('ProbeFolder','ProbeFolder2');"
insert_app "$ACTIVE_DB" "LTwo" "probe.l2" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
read -r FB_SCR FB_X FB_Y <<< "$(compute_nearest_free "$ACTIVE_DB" "$C1_SCR" "$C1_X" "$C1_Y" "$GRID_COLS" "$GRID_ROWS" 1)"
echo "Fallback desktop cell for deleted folder: ($FB_SCR,$FB_X,$FB_Y)"
insert_app "$ACTIVE_DB" "LOne" "probe.l1" -100 "$FB_SCR" "$FB_X" "$FB_Y" 0
# Negative control: insert LThree into nonexistent folder F_DEL to see what Launcher3 does to orphans
insert_app "$ACTIVE_DB" "LThree" "probe.l3" "$F_DEL" 0 0 0 0
reload_launcher
echo "After Q6d (LOne at desktop fallback, LTwo untouched at C1, check orphan LThree in container=$F_DEL):"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6d_deleted_folder" 0

# ============================================================================
section "Q7: UNKNOWN LAUNCHER & UNKNOWN SCHEMA PRE-WRITE GUARD"
q "cp '$ACTIVE_DB' /data/local/tmp/test_no_table.db && cp '$ACTIVE_DB' /data/local/tmp/test_bad_col.db && cp '$ACTIVE_DB' /data/local/tmp/test_bad_notnull.db"
sql_q /data/local/tmp/test_no_table.db exec "DROP TABLE favorites;"
sql_q /data/local/tmp/test_bad_col.db exec "DROP TABLE favorites;"
sql_q /data/local/tmp/test_bad_col.db exec "CREATE TABLE favorites (_id INTEGER PRIMARY KEY, title TEXT);"
sql_q /data/local/tmp/test_bad_notnull.db exec "DROP TABLE favorites;"
sql_q /data/local/tmp/test_bad_notnull.db exec "CREATE TABLE favorites (_id INTEGER PRIMARY KEY, title TEXT, intent TEXT, container INTEGER, screen INTEGER, cellX INTEGER, cellY INTEGER, spanX INTEGER, spanY INTEGER, itemType INTEGER, rank INTEGER, profileId INTEGER, mystery_req TEXT NOT NULL);"

HASH_BEFORE=$(q "sha256sum '$ACTIVE_DB'" | tr -d '\r')
validate_db() {
  local pkg=$1 db=$2
  local allow="com.android.launcher3 com.google.android.apps.nexuslauncher com.sec.android.app.launcher com.miui.home"
  local ok_pkg=0
  for a in $allow; do [[ $pkg == "$a" ]] && ok_pkg=1; done
  if [[ $ok_pkg == 0 ]]; then
    echo "GUARD REFUSE [$pkg / $db]: launcher package not in spec allowlist"
    return 1
  fi
  local ic tbl info
  ic=$(sql_q "$db" ro "PRAGMA quick_check;" | tail -1)
  if [[ $ic != "ok" ]]; then
    echo "GUARD REFUSE [$pkg / $db]: quick_check=$ic"
    return 1
  fi
  tbl=$(sql_q "$db" ro "SELECT name FROM sqlite_master WHERE type='table' AND name='favorites';" | tail -n +2)
  if [[ $tbl != "favorites" ]]; then
    echo "GUARD REFUSE [$pkg / $db]: missing favorites table"
    return 1
  fi
  info=$(sql_q "$db" ro "PRAGMA table_info(favorites);")
  python3 - "$pkg" "$db" "$info" <<'PY'
import sys
pkg, db, info = sys.argv[1], sys.argv[2], sys.argv[3]
required = {"_id", "title", "intent", "container", "screen", "cellX", "cellY", "spanX", "spanY", "itemType", "rank", "profileId"}
known_written = required | {"appWidgetId", "restored", "options"}
cols = {}
bad_notnull = []
for line in info.splitlines()[1:]:
    p = line.split("|")
    if len(p) < 6:
        continue
    cid, name, ctype, notnull, dflt, pk = p[:6]
    cols[name] = (ctype, notnull, dflt, pk)
    if notnull == "1" and dflt == "<NULL>" and pk == "0" and name not in known_written:
        bad_notnull.append(name)
missing = sorted(required - set(cols))
if missing:
    print(f"GUARD REFUSE [{pkg} / {db}]: missing columns {missing}")
    sys.exit(1)
if bad_notnull:
    print(f"GUARD REFUSE [{pkg} / {db}]: unknown NOT NULL without default {bad_notnull}")
    sys.exit(1)
print(f"GUARD PASS [{pkg} / {db}]: {len(cols)} columns validated")
PY
}

validate_db "$LAUNCHER_PKG" "$ACTIVE_DB" || true
validate_db "com.teslacoilsw.launcher" "$ACTIVE_DB" || true
validate_db "$LAUNCHER_PKG" "/data/local/tmp/test_no_table.db" || true
validate_db "$LAUNCHER_PKG" "/data/local/tmp/test_bad_col.db" || true
validate_db "$LAUNCHER_PKG" "/data/local/tmp/test_bad_notnull.db" || true
HASH_AFTER=$(q "sha256sum '$ACTIVE_DB'" | tr -d '\r')
echo "Real DB hash unchanged: before=$HASH_BEFORE after=$HASH_AFTER"

# ============================================================================
section "Q8: PERSISTENCE ACROSS APP UPDATE (v2) AND FULL REBOOT"
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%' OR title IN ('ProbeFolder','ProbeFolder2');"
insert_app "$ACTIVE_DB" "LOne" "probe.l1" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
F_PERSIST=$(create_folder_tx "$ACTIVE_DB" "ProbeFolder" "$C2_SCR" "$C2_X" "$C2_Y" "LTwo:probe.l2" "LThree:probe.l3")
echo "Created persist ProbeFolder _id=$F_PERSIST at ($C2_SCR,$C2_X,$C2_Y) in single SQLite tx"
reload_launcher
echo "--- Q8 baseline before update & reboot ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q8_baseline" 0

echo "--- Q8a: Update probe.l1 to versionCode=2 (l1_v2.apk) ---"
install l1_v2.apk
run "dumpsys package probe.l1 | grep -E 'versionCode=|versionName=' | head -2"
q "input keyevent KEYCODE_HOME"
sleep 8
echo "--- After app update (probe.l1 v2) ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q8_after_update" 0

echo "--- Q8b: Full emulator reboot ---"
adb reboot
sleep 10
wait_boot
as_root
q "wm dismiss-keyguard" || true
q "am start -W -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1" || true
sleep 6
echo "--- After reboot ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q8_after_reboot" 1
sql_q "$ACTIVE_DB" ro "PRAGMA integrity_check;"

section "DONE"
