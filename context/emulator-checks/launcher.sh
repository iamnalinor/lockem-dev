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

stop_launcher() {
  q "am start -W -n com.android.settings/.Settings >/dev/null 2>&1" || true
  sleep 1
  q "am force-stop $LAUNCHER_PKG"
  sleep 2
  local p
  p=$(q "pidof $LAUNCHER_PKG" | tr -d '\r')
  echo "stop_launcher pidof=${p:-<stopped>}"
}

start_launcher() {
  q "am start -W -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1" || true
  local i p
  for i in $(seq 15); do
    p=$(q "pidof $LAUNCHER_PKG" | tr -d '\r')
    [[ -n $p ]] && break
    sleep 1
  done
  sleep 5
  echo "start_launcher pidof=${p:-<none>}"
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

insert_app() {
  local db=$1 title=$2 comp=$3 container=$4 screen=$5 cx=$6 cy=$7 rank=${8:-0}
  local intent="#Intent;action=android.intent.action.MAIN;category=android.intent.category.LAUNCHER;launchFlags=0x10200000;component=${comp};end"
  local sql
  sql=$(build_insert_sql "$title" "$intent" "$container" "$screen" "$cx" "$cy" 1 1 0 "$rank")
  echo "SQL: $sql"
  sql_q "$db" exec "$sql"
}

insert_folder() {
  local db=$1 title=$2 screen=$3 cx=$4 cy=$5
  local sql
  sql=$(build_insert_sql "$title" "NULL" -100 "$screen" "$cx" "$cy" 1 1 2 0)
  echo "SQL: $sql"
  sql_q "$db" exec "$sql" >/dev/null
  sql_q "$db" ro "SELECT MAX(_id) FROM favorites WHERE itemType=2 AND title='$title';" | tail -1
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

LAUNCHER_PKG=$(q "cmd role get-role-holders android.app.role.HOME" | tr -d '\r' | awk '{print $1}' | head -1)
if [[ -z $LAUNCHER_PKG ]]; then
  LAUNCHER_PKG=$(q "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME" | tr -d '\r' | tail -1 | cut -d/ -f1)
fi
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

run "dumpsys package $LAUNCHER_PKG | grep -E 'versionCode=|versionName=|userId=|appId=|Provider\\{|authority=|readPermission=|writePermission=|exported='"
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
    echo ">>> favorites count & sample for $db:"
    sql_q "$db" ro "SELECT COUNT(*) FROM favorites;"
    if [[ -z $ACTIVE_DB ]]; then
      ACTIVE_DB="$db"
    fi
  fi
done

# Prefer DB matching grid preference in shared_prefs if multiple launcher*.db exist
PREF_DB=$(q "grep -hoE 'launcher[^<\" ]*\.db' '$DATA_DIR/shared_prefs'/*.xml 2>/dev/null | head -1" | tr -d '\r')
if [[ -n $PREF_DB ]] && [[ -n $(q "ls '$DB_DIR/$PREF_DB' 2>/dev/null" | tr -d '\r') ]]; then
  ACTIVE_DB="$DB_DIR/$PREF_DB"
fi
echo "Selected ACTIVE_DB=$ACTIVE_DB (PREF_DB=${PREF_DB:-<none>})"

sql_q "$ACTIVE_DB" ro "PRAGMA table_info(favorites);" > "$TMPDIR/schema.tsv"
echo "--- ALL current favorites in $ACTIVE_DB ---"
dump_favs_all "$ACTIVE_DB"

# Check workspaceScreens table if present
if [[ $(sql_q "$ACTIVE_DB" ro "SELECT name FROM sqlite_master WHERE type='table' AND name='workspaceScreens';" | tail -n +2) == "workspaceScreens" ]]; then
  echo "--- workspaceScreens ---"
  sql_q "$ACTIVE_DB" ro "SELECT * FROM workspaceScreens;"
fi

DB_UID_GID=$(q "stat -c '%u:%g' '$ACTIVE_DB'" | tr -d '\r')
DB_SECTX=$(q "ls -Z '$ACTIVE_DB'" | tr -d '\r' | awk '{print $1}')
echo "DB_UID_GID=$DB_UID_GID DB_SECTX=$DB_SECTX"

# Determine grid dimensions (cols x rows)
GRID_INFO=$(python3 - "$ACTIVE_DB" "$(q "content query --uri content://${LAUNCHER_PKG}.grid_control/list_options" | tr -d '\r')" "$(q "cat '$DATA_DIR/shared_prefs'/*.xml 2>/dev/null" | tr -d '\r')" <<'PY'
import re, sys
db, gc, prefs = sys.argv[1], sys.argv[2], sys.argv[3]
# 1. grid_control is_default=true
for line in gc.splitlines():
    if "is_default=true" in line:
        mc = re.search(r"cols=(\d+)", line)
        mr = re.search(r"rows=(\d+)", line)
        if mc and mr:
            print(f"{mc.group(1)} {mr.group(1)} grid_control")
            sys.exit(0)
# 2. db filename launcher_C_by_R.db
m = re.search(r"launcher_(\d+)_by_(\d+)\.db", db)
if m:
    print(f"{m.group(1)} {m.group(2)} db_filename")
    sys.exit(0)
# 3. shared_prefs idp_grid_name (e.g., 4_by_5 or normal/default)
m = re.search(r"(\d+)_by_(\d+)", prefs)
if m:
    print(f"{m.group(1)} {m.group(2)} shared_prefs")
    sys.exit(0)
print("4 5 fallback_4x5")
PY
)
read -r GRID_COLS GRID_ROWS GRID_SRC <<< "$GRID_INFO"
echo "Detected grid: ${GRID_COLS}x${GRID_ROWS} (source: $GRID_SRC)"

# Backup clean initial DB state
q "rm -rf /data/local/tmp/launcher_backup && mkdir -p /data/local/tmp/launcher_backup && cp -a '$DB_DIR'/. /data/local/tmp/launcher_backup/"

# ============================================================================
section "Q3: READING WITHOUT ROOT (UNPRIVILEGED APP + ADB SHELL)"
# Discover any additional provider authorities declared by launcher
EXTRA_URIS=$(q "dumpsys package $LAUNCHER_PKG | grep -oE 'authority=[^ ]+' | cut -d= -f2 | sort -u" | tr -d '\r' | awk '{printf "content://%s/favorites,content://%s/list_options,", $1, $1}' | sed 's/,$//')
echo "Extra candidate URIs: $EXTRA_URIS"
q "logcat -c"
run "am start -W -n probe.l1/.ReadProbe --es db_path '$ACTIVE_DB' --es extra_uris '$EXTRA_URIS'"
sleep 3
run "logcat -d -s LPROBE"

echo "--- Test as ADB shell (UID 2000, no root) ---"
as_shell
run "content query --uri content://${LAUNCHER_PKG}.settings/favorites"
run "content query --uri content://${LAUNCHER_PKG}.grid_control/list_options"
run "ls -la '$DB_DIR' 2>&1"
as_root

# ============================================================================
section "Q4a: FORCE-STOP BEHAVIOR (HOME FOREGROUND vs SETTINGS FOREGROUND)"
start_launcher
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
section "Q4b: ROOT WRITE (STOP -> BACKUP -> INSERT -> START), CACHE & CELL VERIFICATION"
stop_launcher
# Checkpoint WAL if any before backup
sql_q "$ACTIVE_DB" rw "PRAGMA wal_checkpoint(TRUNCATE);" || true
q "rm -rf /data/local/tmp/launcher_backup_q4 && mkdir -p /data/local/tmp/launcher_backup_q4 && cp -a '$DB_DIR'/. /data/local/tmp/launcher_backup_q4/"

# Clean any auto-added probe.l1/l2/l3 rows first so we start from a clean slate
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%';"

# Pick two distinct free cells on screen 0 (avoiding row 0 first so QSB cannot interfere)
read -r C1_SCR C1_X C1_Y <<< "$(compute_nearest_free "$ACTIVE_DB" 0 0 2 "$GRID_COLS" "$GRID_ROWS" 1)"
echo "Chosen C1 = screen=$C1_SCR cellX=$C1_X cellY=$C1_Y"
insert_app "$ACTIVE_DB" "LOne" "probe.l1/probe.l1.Main" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0

read -r C2_SCR C2_X C2_Y <<< "$(compute_nearest_free "$ACTIVE_DB" 0 $((GRID_COLS - 1)) $((GRID_ROWS - 1)) "$GRID_COLS" "$GRID_ROWS" 1)"
echo "Chosen C2 = screen=$C2_SCR cellX=$C2_X cellY=$C2_Y"

echo "--- DB dir permissions right after root Sql write (BEFORE fix_db_perms) ---"
run "ls -laZ '$DB_DIR'"
fix_db_perms
echo "--- DB dir permissions AFTER fix_db_perms ---"
run "ls -laZ '$DB_DIR'"

# Start launcher WITHOUT clearing any cache/app_icons.db
start_launcher
echo "--- favorites after Q4b insert at C1 (no cache clear) ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q4_c1" 1

# Now move LOne from C1 to C2 (still without clearing cache) to prove exact cell placement via UI bounds
stop_launcher
sql_q "$ACTIVE_DB" exec "UPDATE favorites SET screen=$C2_SCR, cellX=$C2_X, cellY=$C2_Y WHERE intent LIKE '%probe.l1%';"
fix_db_perms
start_launcher
echo "--- favorites after Q4b move to C2 ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q4_c2" 1

# Also check if (screen=0, cellX=0, cellY=0) is free or reserved by QSB/Smartspace
echo "--- Check (screen=0, cellX=0, cellY=0) behavior ---"
ROW0_USED=$(sql_q "$ACTIVE_DB" ro "SELECT COUNT(*) FROM favorites WHERE container=-100 AND screen=0 AND cellY=0;" | tail -1)
echo "Rows in DB on screen=0 cellY=0: $ROW0_USED"
if [[ $ROW0_USED == 0 ]]; then
  stop_launcher
  sql_q "$ACTIVE_DB" exec "UPDATE favorites SET screen=0, cellX=0, cellY=0 WHERE intent LIKE '%probe.l1%';"
  fix_db_perms
  start_launcher
  echo "--- favorites after placing LOne at (0,0,0) ---"
  dump_favs_probes "$ACTIVE_DB"
  ui_check "q4_row0" 0
fi

# Move LOne back to C1 and add LTwo at C2 for Q2
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%';"
insert_app "$ACTIVE_DB" "LOne" "probe.l1/probe.l1.Main" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
insert_app "$ACTIVE_DB" "LTwo" "probe.l2/probe.l2.Main" -100 "$C2_SCR" "$C2_X" "$C2_Y" 0
fix_db_perms
start_launcher

# ============================================================================
section "Q2: HIDE & SHOW WITH STEP 6 COMMANDS (ROOT AND LIGHT)"
echo "--- BEFORE hide ---"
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
# Save clean backup before Q5
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%';"
insert_app "$ACTIVE_DB" "LThree" "probe.l3/probe.l3.Main" -100 "$C2_SCR" "$C2_X" "$C2_Y" 0
fix_db_perms
q "rm -rf /data/local/tmp/launcher_backup_q5 && mkdir -p /data/local/tmp/launcher_backup_q5 && cp -a '$DB_DIR'/. /data/local/tmp/launcher_backup_q5/"
start_launcher

PID_BEFORE=$(q "pidof $LAUNCHER_PKG" | tr -d '\r')
echo "Launcher PID before live write: $PID_BEFORE"
q "logcat -c"

echo "--- Q5a: Insert LOne at C1 while Launcher3 is RUNNING (with fix_db_perms) ---"
insert_app "$ACTIVE_DB" "LOne" "probe.l1/probe.l1.Main" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
run "ls -laZ '$DB_DIR'"
fix_db_perms
sleep 4
echo "Launcher PID after live write: $(q "pidof $LAUNCHER_PKG" | tr -d '\r')"
ui_check "q5a_before_restart" 0
echo "--- Trigger Launcher3 DB activity while running (hide/show LThree) ---"
hide_root probe.l3
sleep 4
show_root probe.l3
sleep 4
echo "Launcher PID after trigger: $(q "pidof $LAUNCHER_PKG" | tr -d '\r')"
echo "--- favorites in DB after live write + launcher activity ---"
dump_favs_probes "$ACTIVE_DB"
sql_q "$ACTIVE_DB" ro "PRAGMA integrity_check;"
run "logcat -d | grep -iE 'SQLite|database|corrupt|readonly|Launcher|ModelDb' | tail -25"

echo "--- Restart launcher after Q5a live write: did LOne survive? ---"
stop_launcher
start_launcher
dump_favs_probes "$ACTIVE_DB"
ui_check "q5a_after_restart" 0
sql_q "$ACTIVE_DB" ro "PRAGMA integrity_check;"

echo "--- Q5b: Write while Launcher3 is RUNNING WITHOUT fix_db_perms (root-owned WAL/SHM risk) ---"
q "logcat -c"
insert_app "$ACTIVE_DB" "LTwo" "probe.l2/probe.l2.Main" -100 "$C2_SCR" "$C2_X" "$C2_Y" 0
run "ls -laZ '$DB_DIR'"
hide_root probe.l1
sleep 4
show_root probe.l1
sleep 4
echo "Launcher PID after Q5b: $(q "pidof $LAUNCHER_PKG" | tr -d '\r')"
sql_q "$ACTIVE_DB" ro "PRAGMA integrity_check;"
run "logcat -d | grep -iE 'SQLite|database|corrupt|readonly|EACCES|Permission' | tail -25"

# Restore clean backup after Q5
stop_launcher
q "rm -f '$DB_DIR'/*.db* && cp -a /data/local/tmp/launcher_backup_q5/. '$DB_DIR'/"
fix_db_perms
start_launcher

# ============================================================================
section "Q6: OCCUPIED CELL, NEAREST FREE CELL, FOLDER, 2-ITEM FOLDER, DELETED FOLDER"
# Clean probe rows
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%' OR title IN ('ProbeFolder','ProbeFolder2');"
insert_app "$ACTIVE_DB" "LOne" "probe.l1/probe.l1.Main" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
fix_db_perms
start_launcher

echo "--- Q6a: Normal free spot restore ---"
echo "Saved LOne at ($C1_SCR, $C1_X, $C1_Y)"
hide_root probe.l1
sleep 5
show_root probe.l1
sleep 5
stop_launcher
read -r N_SCR N_X N_Y <<< "$(compute_nearest_free "$ACTIVE_DB" "$C1_SCR" "$C1_X" "$C1_Y" "$GRID_COLS" "$GRID_ROWS" 1)"
echo "Q6a nearest free for ($C1_SCR,$C1_X,$C1_Y) -> ($N_SCR,$N_X,$N_Y)"
insert_app "$ACTIVE_DB" "LOne" "probe.l1/probe.l1.Main" -100 "$N_SCR" "$N_X" "$N_Y" 0
fix_db_perms
start_launcher
dump_favs_probes "$ACTIVE_DB"
ui_check "q6a_normal" 0

echo "--- Q6b: Occupied spot (LTwo takes C1 while LOne is hidden) ---"
hide_root probe.l1
sleep 5
stop_launcher
insert_app "$ACTIVE_DB" "LTwo" "probe.l2/probe.l2.Main" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
fix_db_perms
start_launcher
echo "Foreign icon LTwo now occupies C1=($C1_SCR,$C1_X,$C1_Y):"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6b_before_restore" 0

show_root probe.l1
sleep 5
stop_launcher
read -r N_SCR N_X N_Y <<< "$(compute_nearest_free "$ACTIVE_DB" "$C1_SCR" "$C1_X" "$C1_Y" "$GRID_COLS" "$GRID_ROWS" 1)"
echo "Q6b target ($C1_SCR,$C1_X,$C1_Y) is occupied -> computed nearest free: ($N_SCR,$N_X,$N_Y)"
insert_app "$ACTIVE_DB" "LOne" "probe.l1/probe.l1.Main" -100 "$N_SCR" "$N_X" "$N_Y" 0
fix_db_perms
start_launcher
echo "After Q6b restore (LTwo MUST stay at C1, LOne at nearest free):"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6b_after_restore" 1

echo "--- Q6c-1: Inside a 3-item folder (LOne, LTwo, LThree) ---"
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%' OR title IN ('ProbeFolder','ProbeFolder2');"
F_ID=$(insert_folder "$ACTIVE_DB" "ProbeFolder" "$C1_SCR" "$C1_X" "$C1_Y")
echo "Created 3-item ProbeFolder _id=$F_ID at ($C1_SCR,$C1_X,$C1_Y)"
insert_app "$ACTIVE_DB" "LOne" "probe.l1/probe.l1.Main" "$F_ID" 0 0 0 0
insert_app "$ACTIVE_DB" "LTwo" "probe.l2/probe.l2.Main" "$F_ID" 0 1 0 1
insert_app "$ACTIVE_DB" "LThree" "probe.l3/probe.l3.Main" "$F_ID" 0 2 0 2
fix_db_perms
start_launcher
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
insert_app "$ACTIVE_DB" "LOne" "probe.l1/probe.l1.Main" "$F_ID" 0 "$NEXT_RANK" 0 "$NEXT_RANK"
fix_db_perms
start_launcher
echo "After restoring LOne into 3-item folder:"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6c_3item_restored" 1

echo "--- Q6c-2: Inside a 2-item folder (LOne + LTwo) - does Launcher3 dissolve 1-item folder? ---"
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%' OR title IN ('ProbeFolder','ProbeFolder2');"
F2_ID=$(insert_folder "$ACTIVE_DB" "ProbeFolder2" "$C1_SCR" "$C1_X" "$C1_Y")
echo "Created 2-item ProbeFolder2 _id=$F2_ID at ($C1_SCR,$C1_X,$C1_Y)"
insert_app "$ACTIVE_DB" "LOne" "probe.l1/probe.l1.Main" "$F2_ID" 0 0 0 0
insert_app "$ACTIVE_DB" "LTwo" "probe.l2/probe.l2.Main" "$F2_ID" 0 1 0 1
fix_db_perms
start_launcher
echo "Before hiding LOne from 2-item folder:"
dump_favs_probes "$ACTIVE_DB"

hide_root probe.l1
sleep 6
echo "While LOne hidden from 2-item folder (check if folder dissolved and LTwo promoted to desktop!):"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6c_2item_hidden" 0
show_root probe.l1
sleep 5

echo "--- Q6d: Deleted folder fallback ---"
# Saved metadata: LOne was in folder F_DEL (no longer exists), whose desktop cell was C1 (now occupied by LTwo if dissolved, or free)
F_DEL=99999
stop_launcher
# First verify what happens if we check folder existence before writing:
DEL_CHECK=$(sql_q "$ACTIVE_DB" ro "SELECT COUNT(*) FROM favorites WHERE _id=$F_DEL AND itemType=2;" | tail -1)
echo "Deleted folder _id=$F_DEL exists=$DEL_CHECK -> fallback to desktop near ($C1_SCR,$C1_X,$C1_Y)"
# Ensure LTwo is at C1 to also test deleted-folder + occupied-cell together
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%' OR title IN ('ProbeFolder','ProbeFolder2');"
insert_app "$ACTIVE_DB" "LTwo" "probe.l2/probe.l2.Main" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
read -r FB_SCR FB_X FB_Y <<< "$(compute_nearest_free "$ACTIVE_DB" "$C1_SCR" "$C1_X" "$C1_Y" "$GRID_COLS" "$GRID_ROWS" 1)"
echo "Fallback desktop cell for deleted folder: ($FB_SCR,$FB_X,$FB_Y)"
insert_app "$ACTIVE_DB" "LOne" "probe.l1/probe.l1.Main" -100 "$FB_SCR" "$FB_X" "$FB_Y" 0
# Also test negative control: insert LThree into nonexistent folder F_DEL to see what Launcher3 does to orphans
insert_app "$ACTIVE_DB" "LThree" "probe.l3/probe.l3.Main" "$F_DEL" 0 0 0 0
fix_db_perms
start_launcher
echo "After Q6d (LOne at desktop fallback, LTwo untouched at C1, check what happened to orphan LThree in container=$F_DEL):"
dump_favs_probes "$ACTIVE_DB"
ui_check "q6d_deleted_folder" 0

# ============================================================================
section "Q7: UNKNOWN LAUNCHER & UNKNOWN SCHEMA PRE-WRITE GUARD"
# Verify pre-write guard logic on: real DB, unknown launcher pkg, missing column copy, unexpected NOT NULL copy
q "cp '$ACTIVE_DB' /data/local/tmp/test_bad_col.db && cp '$ACTIVE_DB' /data/local/tmp/test_bad_notnull.db"
sql_q /data/local/tmp/test_bad_col.db exec "DROP TABLE favorites; CREATE TABLE favorites (_id INTEGER PRIMARY KEY, title TEXT);"
sql_q /data/local/tmp/test_bad_notnull.db exec "ALTER TABLE favorites ADD COLUMN mystery_req INTEGER NOT NULL DEFAULT 0;"
# Create a truly NOT NULL without default table to test strict guard
sql_q /data/local/tmp/test_bad_notnull.db exec "DROP TABLE favorites; CREATE TABLE favorites (_id INTEGER PRIMARY KEY, title TEXT, intent TEXT, container INTEGER, screen INTEGER, cellX INTEGER, cellY INTEGER, spanX INTEGER, spanY INTEGER, itemType INTEGER, rank INTEGER, profileId INTEGER, mystery_req TEXT NOT NULL);"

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
validate_db "$LAUNCHER_PKG" "/data/local/tmp/test_bad_col.db" || true
validate_db "$LAUNCHER_PKG" "/data/local/tmp/test_bad_notnull.db" || true
HASH_AFTER=$(q "sha256sum '$ACTIVE_DB'" | tr -d '\r')
echo "Real DB hash unchanged: before=$HASH_BEFORE after=$HASH_AFTER"

# ============================================================================
section "Q8: PERSISTENCE ACROSS APP UPDATE (v2) AND FULL REBOOT"
stop_launcher
sql_q "$ACTIVE_DB" exec "DELETE FROM favorites WHERE intent LIKE '%probe.l%' OR title IN ('ProbeFolder','ProbeFolder2');"
insert_app "$ACTIVE_DB" "LOne" "probe.l1/probe.l1.Main" -100 "$C1_SCR" "$C1_X" "$C1_Y" 0
F_PERSIST=$(insert_folder "$ACTIVE_DB" "ProbeFolder" "$C2_SCR" "$C2_X" "$C2_Y")
insert_app "$ACTIVE_DB" "LTwo" "probe.l2/probe.l2.Main" "$F_PERSIST" 0 0 0 0
insert_app "$ACTIVE_DB" "LThree" "probe.l3/probe.l3.Main" "$F_PERSIST" 0 1 0 1
fix_db_perms
start_launcher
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
start_launcher
echo "--- After reboot ---"
dump_favs_probes "$ACTIVE_DB"
ui_check "q8_after_reboot" 1
sql_q "$ACTIVE_DB" ro "PRAGMA integrity_check;"

section "DONE"
