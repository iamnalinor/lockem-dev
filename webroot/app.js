"use strict";

/* lockem WebUI. Runs inside a root manager's WebUI (KsuWebUI / KernelSU / MMRL),
   which injects `ksu.exec` for synchronous-ish root shell. All device work goes
   through sh(); the daemon owns the buttons (we never touch evdev from here).

   App labels + icons come from a small helper (bin/labeldump.dex) run via
   app_process (the mechanism pm/am use) — a plain shell can't call PackageManager.
   Without the helper, the list falls back to package names. */

const DIR = "/data/adb/lockem";
const PAUSED = DIR + "/paused";
const REMINDERS = DIR + "/reminders";
const MIN_VALID_EPOCH = 1735689600; // 2025-01-01 UTC, same floor as the daemon
const CFG = DIR + "/config";
const PKG = DIR + "/packages.list";
const CTL = DIR + "/ctl";
const RELOAD = "mkdir -p " + shq(CTL) + " && : > " + shq(CTL + "/reload");
const RESULT = DIR + "/record_result";
const REQUEST = CTL + "/request";
const LOGFILE = DIR + "/lockem.log";
const DAEMON = "/data/adb/modules/lockem/bin/lockemd";
const DEX = "/data/adb/modules/lockem/bin/labeldump.dex";
// Icons are rendered into the module's webroot so the host's (rooted) asset loader
// serves them straight to the WebView as a relative URL — no base64 over the bridge.
const ICON_WEBDIR = "/data/adb/modules/lockem/webroot/icons";
const ICON_URL = "icons/";

const LIVE = DIR + "/live_events";
const CODES = { power: "KEY_POWER", up: "KEY_VOLUMEUP", down: "KEY_VOLUMEDOWN" };
const keyFor = (code) => KEYS.find((k) => CODES[k] === code);

/* Root managers + WebUI hosts + known Magisk forks. Shown in a separate
   "Magisk-related" group with an explicit confirm before they can be locked
   (hiding these is a deliberate anti-detection choice, not the daemon's default). */
const MAGISK_PKGS = new Set([
  "com.topjohnwu.magisk", // Magisk
  "io.github.vvb2060.magisk", // Magisk Alpha
  "io.github.huskydg.magisk", // KitsuneMagisk / Delta
  "me.weishu.kernelsu", // KernelSU
  "me.bmax.apatch", // APatch
  "io.github.a13e300.ksuwebui", // KsuWebUI host
  "com.dergoogler.mmrl", // MMRL
  "com.dergoogler.mmrl.wx", // WebUI X
]);

/* ---- root shell bridge (autodetect) ------------------------------------- */
let cbSeq = 0;
function sh(cmd) {
  // KernelSU / KsuWebUI (standalone) and MMRL all inject a global `ksu.exec`
  // that invokes window[callbackName](errno, stdout, stderr).
  if (typeof ksu !== "undefined" && ksu && typeof ksu.exec === "function") {
    return new Promise((resolve) => {
      const cb = "__lockem_cb_" + cbSeq++;
      window[cb] = (errno, stdout, stderr) => {
        delete window[cb];
        resolve({ errno: Number(errno), stdout: stdout || "", stderr: stderr || "" });
      };
      try {
        ksu.exec(cmd, "{}", cb);
      } catch (e) {
        delete window[cb];
        resolve({ errno: -1, stdout: "", stderr: String(e) });
      }
    });
  }
  // No bridge: opened in a plain browser (preview only).
  return Promise.resolve({ errno: -1, stdout: "", stderr: "no root WebUI bridge" });
}

const HAS_BRIDGE = typeof ksu !== "undefined" && ksu && typeof ksu.exec === "function";

const h = () => document.documentElement.style.setProperty("--screen-h", innerHeight + "px");
h();
addEventListener("resize", h);
const $ = (s, r = document) => r.querySelector(s),
  $$ = (s, r = document) => [...r.querySelectorAll(s)];
const app = $("#app"),
  scroller = document.scrollingElement;
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b),
  clone = (x) => JSON.parse(JSON.stringify(x));
const esc = (s) => s.replace(/[&<>"]/g, (c) => `&#${c.charCodeAt()};`);

function b64(str) {
  return btoa(unescape(encodeURIComponent(str)));
}
function shq(s) {
  return "'" + String(s).replace(/'/g, "'\\''") + "'";
}
async function writeFile(path, content, guard = "") {
  // base64 payload is [A-Za-z0-9+/=] only, safe to pass unquoted.
  // Write to a temp file and rename, so a crash mid-write can't truncate the
  // real file (a half-written packages.list would silently drop apps on unlock).
  const tmp = path + ".ui.tmp";
  const write = `echo ${b64(content)} | base64 -d > ${shq(tmp)}`;
  const rename = `mv -f ${shq(tmp)} ${shq(path)}`;
  const r = await sh([write, guard, rename].filter(Boolean).join(" && "));
  return r.errno === 0;
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function parseConfig(text) {
  const cfg = Object.create(null);
  text.split("\n").forEach((line) => {
    line = line.trim();
    if (!line || line[0] === "#") return;
    const i = line.indexOf("=");
    if (i < 0) return;
    cfg[line.slice(0, i).trim()] = line.slice(i + 1).trim();
  });
  return cfg;
}

function parseRecipe(str = "") {
  return str.split(",").flatMap((token) => {
    const [action, code] = token.split(":").map((s) => s.trim());
    const key = keyFor(code);
    return key && ["click", "hold", "press", "unpress"].includes(action) ? [key + " " + action] : [];
  });
}
function recipeToString(tokens) {
  return tokens
    .map((token) => {
      const [key, action] = token.split(" ");
      return action + ":" + CODES[key];
    })
    .join(",");
}

const BOOL_OPTS = {
  remind: "opt_combo_reminders",
  vibrate: "opt_vibrate",
  privateSpace: "opt_private_space",
  lockdown: "opt_lockdown",
  hideDev: "opt_disable_devopts",
  screenOff: "opt_autolock_screenoff",
  idle: "opt_autolock_timeout",
};
const NUM_OPTS = {
  idleMin: ["autolock_timeout_min", 5, 1, 1440],
  holdMs: ["hold_ms", 500, 100, 3000],
  escapeSec: ["escape_window_sec", 6, 2, 30],
};
function settings(cfg) {
  const d = {
    apps: [],
    lock: parseRecipe(cfg.lock_pattern),
    unlock: parseRecipe(cfg.unlock_pattern),
    escapeKey: keyFor(cfg.escape_key) || "up",
    cmdLock: cfg.lock_cmd || "",
    cmdUnlock: cfg.unlock_cmd || "",
  };
  for (const [key, name] of Object.entries(BOOL_OPTS))
    d[key] = (cfg[name] ?? (key === "remind" ? "1" : "0")) === "1";
  for (const [key, [name, fallback, min, max]] of Object.entries(NUM_OPTS)) {
    const value = parseInt(cfg[name], 10);
    d[key] = Number.isFinite(value) ? Math.min(max, Math.max(min, value)) : fallback;
  }
  for (const kind of ["Lock", "Unlock"])
    d["as" + kind] = (cfg[kind.toLowerCase() + "_cmd_user"] || cfg.cmd_user) === "root" ? "root" : "shell";
  return d;
}
function buildConfig(d) {
  const lines = ["# lockem configuration (written by WebUI)"];
  for (const [key, name] of Object.entries(BOOL_OPTS)) lines.push(name + "=" + Number(d[key]));
  for (const [key, [name]] of Object.entries(NUM_OPTS)) lines.push(name + "=" + d[key]);
  lines.push("escape_key=" + CODES[d.escapeKey]);
  for (const kind of ["Lock", "Unlock"]) {
    const k = kind.toLowerCase();
    lines.push(
      k + "_cmd=" + d["cmd" + kind].replace(/[\r\n]+/g, " ").trim(),
      k + "_cmd_user=" + d["as" + kind],
    );
    const recipe = recipeToString(d[k]);
    const savedAt =
      recipe === recipeToString(parseRecipe(disk[k + "_pattern"]))
        ? Number(disk[k + "_saved_at"])
        : Math.floor(Date.now() / 1000);
    lines.push(k + "_pattern=" + recipe);
    if (savedAt) lines.push(k + "_saved_at=" + savedAt);
  }
  return lines.join("\n") + "\n";
}

let statusSequence = 0;
let disk = {},
  packagesReady = false,
  loadSequence = 0,
  packageError = false,
  apps = [];
const unlockResults = new Map();
let saving = false,
  toggling = false,
  dismissed = false,
  pendingReload = false,
  active = null;
const S = {
  saved: settings({}),
  draft: settings({}),
  on: false,
  boot: false,
  dead: true,
  err: false,
  nobridge: !HAS_BRIDGE,
  log: "",
};
const ui = { rec: null, settled: null, build: {}, open: {}, system: false, query: "", advanced: false };
let ck = null,
  view = "set",
  configReady = false;
const dirty = () => pendingReload || Object.keys(S.draft).some((k) => !same(S.saved[k], S.draft[k]));
const canPractice = () => configReady && S.saved.lock.length && S.saved.unlock.length;
window.addEventListener("beforeunload", (event) => {
  if (!dirty()) return;
  event.preventDefault();
  event.returnValue = "";
});

const WHERE = {
  "power-top": "Power above volume",
  "vol-top": "volume above Power",
  split: "volume left, Power right",
};

const device = { detected: "vol-top", layout: "auto", maker: "" };
const chassis = () => (device.layout === "auto" ? device.detected : device.layout);
async function detectLayout() {
  let maker = (await sh("getprop ro.product.manufacturer")).stdout.trim();
  if (!maker || maker.toLowerCase() === "unknown")
    maker = (await sh("getprop ro.product.brand")).stdout.trim();
  device.maker = maker;
  const brand = maker.toLowerCase();
  device.detected =
    brand === "google" ? "power-top" : ["oneplus", "oppo", "realme"].includes(brand) ? "split" : "vol-top";
  try {
    const saved = localStorage.getItem("lockem.layout");
    if (saved === "auto" || Object.keys(WHERE).includes(saved)) device.layout = saved;
  } catch {}
}
const FOLD = 7; /* longer app groups start folded; selected apps come first */

/* ---------- shared bits ---------- */
const say = (t) => {
  const [k, a] = t.split(" ");
  return NAME[k] + " " + a;
};
const chip = (t, i) => {
  const [k, a] = t.split(" ");
  return `<li class="tok"><span><b>${NAME[k]}</b>${a}</span>${i == null ? "" : `<button data-rm="${i}" aria-label="Remove ${say(t)}"><svg class="ico" width="10" height="10" viewBox="0 0 10 10"><path d="M1.5 1.5l7 7M8.5 1.5l-7 7"/></svg></button>`}</li>`;
};
let toastTimer;
function toast(m) {
  const t = $("#toast");
  t.textContent = m;
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => (t.hidden = true), 3200);
}

function setLayout(l) {
  device.layout = l;
  try {
    localStorage.setItem("lockem.layout", l);
  } catch {
    toast("Layout changed for this session only.");
  }
  syncLayout();
}
function syncLayout() {
  const c = chassis();
  app.dataset.chassis = c;
  $$(".fit [data-layout]").forEach((b) => b.setAttribute("aria-pressed", b.dataset.layout === c));
  $$(".picks [data-layout]").forEach((b) =>
    b.setAttribute("aria-pressed", b.dataset.layout === device.layout),
  );
  $("#layoutSub").textContent =
    (device.layout === "auto"
      ? `Auto picked ${WHERE[c]} for this ${device.maker ? device.maker + " " : ""}phone.`
      : `Set to ${WHERE[c]}.`) + " Changes only the drawing, right away.";
  ["lock", "unlock"].forEach((k) => drawThumb($(`[data-combo=${k}] [data-role=thumb]`), S.draft[k], c));
  Object.values(strips).forEach((s) => {
    if (!s.on) s.fit();
  });
}

/* ---------- settings ---------- */
const strips = {
  check: new Strip($("#ckStrip")),
  doneLock: new Strip($("#doneLock"), true),
  doneUnlock: new Strip($("#doneUnlock"), true),
  lock: new Strip($("[data-combo=lock] [data-role=recorder]"), true),
  unlock: new Strip($("[data-combo=unlock] [data-role=recorder]"), true),
};

function openSettings() {
  ck = null;
  view = "set";
  strips.check.wipe();
  show();
  syncSettings();
  scroller.scrollTop = 0;
}
function needsRoleConfirmation() {
  return !!ui.roleWarning && S.draft.apps.some((id) => !ui.savedPackages.includes(id));
}
function failedRemovals() {
  return [...unlockResults.keys()].filter(
    (id) => unlockResults.get(id) === "failed" && !S.draft.apps.includes(id),
  );
}
function syncBusy() {
  const off = !configReady || S.err || S.nobridge;
  const busy = saving || toggling || !!active;
  $("#master").disabled = off || saving || toggling;
  $("#master").setAttribute("aria-disabled", off || busy);
  $("#practice").disabled = saving || toggling || S.dead || !canPractice();
  $("#practice").setAttribute("aria-disabled", busy || S.dead || !canPractice());
  $("[data-do=lockNow]").setAttribute("aria-disabled", busy || S.dead || !S.on);
  $("[data-do=unlockNow]").setAttribute("aria-disabled", busy);
  $("#saveBtn").disabled =
    off || busy || !packagesReady || !S.draft.lock.length || !S.draft.unlock.length || invalidNumber() ||
    (needsRoleConfirmation() && !$("#acceptRoles").checked) ||
    (failedRemovals().length > 0 && !$("#acceptForget").checked);
  $("[data-do=discard]").disabled = saving || pendingReload;
  $("[data-do=refreshApps]").disabled = saving;
  $("#showSystem").disabled = saving;
  for (const k of ["lock", "unlock"]) {
    const rec = $(`[data-combo=${k}] [data-do=record]`);
    rec.disabled = off || S.dead || saving || toggling || (!!active && ui.rec !== k);
    rec.setAttribute("aria-pressed", ui.rec === k);
  }
  if (ck) {
    $("#ckMain").disabled = busy && ck.state !== "live";
    for (const id of ["#ckReveal", "#ckLater", "#ckMute"]) $(id).disabled = busy && ck.state !== "live";
  }
}
function show() {
  $("#settings").hidden = $("#saveBar").hidden = view !== "set";
  $("#checkin").hidden = $("#ckFoot").hidden = view !== "ck";
}
function syncSettings() {
  const off = !configReady || S.err || S.nobridge;
  const st = $("#daemon");
  st.textContent = off ? "Not connected" : S.dead ? "Daemon stopped" : "Daemon running";
  st.className = S.dead ? "dead" : "";
  $("#master").checked = S.on && !off;
  $("#masterSub").textContent = off
    ? "Unknown"
    : S.dead && S.on
      ? "On, but the daemon has to run first."
      : S.on
        ? "Lock combo and auto-lock are active."
        : "Nothing will lock. Your unlock combo still works.";
  $("#noteBoot").hidden = off || !S.boot;
  $("#noteDead").hidden = off || !S.dead;
  $("#noteLoad").hidden = !S.err;
  $("#noteBridge").hidden = !S.nobridge;
  $("#bootKey").textContent = NAME[S.saved.escapeKey];
  $("#controls").inert = off;
  ["lock", "unlock"].forEach(syncCombo);
  syncApps();
  syncOptions();
  syncLayout();
  syncSave();
  if ($("#log").textContent !== S.log) $("#log").textContent = S.log;
}
function syncCombo(k) {
  const el = $(`[data-combo=${k}]`),
    r = (n) => $(`[data-role=${n}]`, el),
    t = S.draft[k],
    rec = ui.rec === k,
    settled = ui.settled === k && t.length > 0;
  el.classList.toggle("recording", rec);
  r("status").textContent = rec
    ? active?.listening
      ? "Press the new combo on your phone’s buttons"
      : "Connecting to the daemon…"
    : same(S.saved[k], t)
      ? r("status").dataset.default
      : "Draft, not saved yet";
  r("thumb").style.display = rec || settled || !t.length ? "none" : "";
  r("recorder").hidden = !(rec || settled);
  r("tokens").hidden = rec || !t.length;
  r("tokens").innerHTML = t.map(chip).join("");
  r("empty").hidden = rec || t.length > 0;
  r("reclabel").textContent = rec ? "Stop recording" : "Record combo";
  const b = $("[data-do=record]", el);
  b.classList.toggle("quiet", !rec);
  $("[data-do=build]", el).hidden = rec;
  $("[data-do=build]", el).setAttribute("aria-expanded", !!ui.build[k]);
  $(".build", el).hidden = rec || !ui.build[k];
  if (settled && !same(ui.drawn, t)) {
    strips[k].show(t, "idle");
    ui.drawn = clone(t);
  }
  drawThumb(r("thumb"), t, chassis());
}

const systemPackages = new Set();
// Resolve the (possibly repackaged/hidden) Magisk manager package name so we can
// group it under Magisk-related even when it has a random id.
async function magiskHiddenPkg() {
  const r = await sh("magisk --sqlite \"SELECT value FROM strings WHERE key='requester'\" 2>/dev/null");
  const out = r.stdout.trim();
  if (!out) return null;
  const m = out.match(/value=([A-Za-z0-9._]+)/); // magisk prints "value=<pkg>"
  if (m) return m[1];
  return /^[A-Za-z0-9._]+$/.test(out) ? out : null;
}

// Fetch real app labels for the given packages via the app_process helper, which
// also (re)renders their icons into the module's webroot (served to the WebView as
// a relative icons/<pkg>.png URL). Returns a {pkg: label} map; degrades to an empty
// map if the helper dex is missing or the bridge is unavailable (caller falls back
// to package names, and missing icons retain their letter placeholder).
async function resolveLabels(names) {
  const labels = Object.create(null);
  if (!HAS_BRIDGE || !names.length) return labels;

  const has = await sh("[ -f " + shq(DEX) + " ] && echo yes || echo no");
  if (has.stdout.trim() !== "yes") return labels;

  const args = names.map(shq).join(" ");
  // cwd = a writable root dir so app_process's dalvik-cache setup is happy
  const dump = await sh(
    "mkdir -p " +
      shq(ICON_WEBDIR) +
      "; cd " +
      shq(DIR) +
      " && CLASSPATH=" +
      shq(DEX) +
      " app_process /system/bin com.lockem.LabelDump " +
      shq(ICON_WEBDIR) +
      " " +
      args +
      " 2>/dev/null",
  );
  dump.stdout.split("\n").forEach((ln) => {
    const t = ln.indexOf("\t");
    if (t > 0) labels[ln.slice(0, t)] = ln.slice(t + 1).trim();
  });
  return labels;
}

// The daemon acts on the saved list without resolving roles at lock time.
const BLOCKLIST = new Set([
  "android",
  "com.android.systemui",
  "com.android.settings",
  "com.android.launcher3",
  "com.google.android.apps.nexuslauncher",
  "com.google.android.gms",
  "com.android.phone",
  "com.android.shell",
]);

async function rolePackages(command, ...fallbacks) {
  const r = await sh("timeout 15 " + command + " 2>/dev/null");
  const names =
    r.errno === 0
      ? r.stdout
          .split(/[,\r\n]/)
          .map((s) => s.split("/", 1)[0].trim())
          .filter((name) => name.length < 160 && /^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$/.test(name))
      : [];
  return names.length || !fallbacks.length ? names : rolePackages(...fallbacks);
}

async function protectedPackages() {
  const [home, dialer] = await Promise.all([
    rolePackages(
      "cmd role get-role-holders --user 0 android.app.role.HOME",
      "pm resolve-activity --brief --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME",
    ),
    rolePackages(
      "cmd role get-role-holders --user 0 android.app.role.DIALER",
      "cmd telecom get-default-dialer",
      "telecom get-default-dialer",
    ),
  ]);
  const missing = [];
  if (!home.length) missing.push("launcher");
  if (!dialer.length) missing.push("dialer");
  return { excluded: new Set([...BLOCKLIST, ...home, ...dialer]), missing };
}

function hasPrivateSpace(dump) {
  let users = false,
    profile = false,
    owner = false,
    privateType = false;
  for (const raw of dump.split(/[\r\n]+/)) {
    let line = raw.trim();
    if (!line) continue;
    if (!users) {
      users = line === "Users:";
      continue;
    }
    if (!/^[ \t]/.test(raw)) break;
    if (line.startsWith("UserInfo{")) {
      profile = /^UserInfo\{[1-9]\d{0,8}:.*\}/.test(line);
      owner = privateType = false;
      line = line.slice(line.lastIndexOf("}") + 1);
    }
    if (!profile) continue;
    if (/(?:^|\s)(?:parentId|parent|profileGroupId|profile group)\s*[:=]\s*0(?:\s|$)/i.test(line))
      owner = true;
    const type = line.match(/(?:^|\s)type\s*[:=]\s*(\S+)/i);
    if (type && type[1] === "android.os.usertype.profile.PRIVATE") privateType = true;
    if (owner && privateType) return true;
  }
  return false;
}

async function loadPackages(refresh = false) {
  if (saving || !configReady) return;
  const sequence = ++loadSequence;
  packagesReady = packageError = false;
  syncBusy();
  syncApps();
  if (refresh) await sh("rm -rf " + shq(ICON_WEBDIR));
  const [inst, selected, sys, hidden, protectedApps] = await Promise.all([
    sh("timeout 15 pm list packages -3 --user 0 2>/dev/null"),
    sh("cat " + shq(PKG) + " 2>/dev/null"),
    ui.system ? sh("timeout 15 pm list packages -s --user 0 2>/dev/null") : { errno: 0, stdout: "" },
    magiskHiddenPkg(),
    protectedPackages(),
  ]);
  if (sequence !== loadSequence) return;
  if ([inst, selected, sys].some((r) => r.errno !== 0)) {
    packageError = true;
    syncApps();
    syncBusy();
    return;
  }
  const packages = (r) =>
    r.stdout
      .split("\n")
      .map((s) => s.trim().replace(/^package:/, ""))
      .filter((s) => /^[A-Za-z0-9._]+$/.test(s));
  const saved = [
    ...new Set(
      selected.stdout
        .split("\n")
        .map((s) => s.trim())
        .filter((s) => s && s[0] !== "#"),
    ),
  ];
  // Keep hidden apps and drafts, excluding packages now reserved by Android.
  const allowed = (id) => !protectedApps.excluded.has(id);
  ui.roleWarning = protectedApps.missing.length
    ? "Lockem couldn’t identify the default " + protectedApps.missing.join(" or ") + ". I’ve checked my selection."
    : "";
  $("#roleMessage").textContent = ui.roleWarning;
  $("#acceptRoles").checked = false;
  // Unlock reads the unfiltered file, even after Discard resets the visible draft.
  ui.savedPackages = saved;
  if (!ui.appsLoaded || !dirty()) {
    S.saved.apps = saved;
    S.draft.apps = [...saved];
    ui.appsLoaded = true;
  }
  ui.excluded = new Set(saved.filter((id) => !allowed(id)));
  ui.cleanupDismissed = false;
  unlockResults.clear();
  $("#acceptForget").checked = false;
  S.saved.apps = S.saved.apps.filter(allowed);
  S.draft.apps = S.draft.apps.filter(allowed);
  const all = new Set([...packages(inst), ...S.draft.apps, ...S.saved.apps]);
  packages(sys).forEach((id) => {
    systemPackages.add(id);
    all.add(id);
  });
  if (hidden) all.add(hidden);
  const names = [...all].filter(allowed).sort();
  const labels = await resolveLabels(names);
  if (sequence !== loadSequence) return;
  apps = names.map((id) => ({
    id,
    label: labels[id] || id,
    group: MAGISK_PKGS.has(id) || hidden === id ? "magisk" : systemPackages.has(id) ? "system" : "apps",
  }));
  packagesReady = true;
  syncApps();
  syncSave();
  if (refresh) toast("App list refreshed.");
}

const iconColors = [
  "#8A5A3C",
  "#A65A33",
  "#4C6E91",
  "#4E7A4A",
  "#8C4A45",
  "#3F7A5C",
  "#66568F",
  "#44659A",
  "#3B7C9C",
  "#3A4640",
];
function appRow(a) {
  const checked = S.draft.apps.includes(a.id);
  const failure = unlockResults.get(a.id) === "failed" ? '<span class="unlock-error">Unlock failed</span>' : "";
  const color = iconColors[a.label.codePointAt(0) % iconColors.length];
  return `<label class="app"><input type="checkbox" class="box" data-app="${esc(a.id)}" ${checked ? "checked" : ""} aria-label="${esc(a.label)}">
    <span class="app-icon" style="background:${color}" aria-hidden="true">${esc(Array.from(a.label)[0].toUpperCase())}</span>
    <span><span class="app-name">${esc(a.label)}</span>${a.label === a.id ? "" : `<span class="app-id">${esc(a.id)}</span>`}${failure}</span></label>`;
}
function syncApps() {
  const q = ui.query.trim().toLowerCase(),
    first = (a) => (S.draft.apps.includes(a.id) ? 0 : 1);
  let any = false;
  for (const el of $$("[data-group]")) {
    const g = el.dataset.group;
    const matches = apps
      .filter(
        (a) =>
          a.group === g &&
          (!q || (a.label + " " + a.id).toLowerCase().includes(q)),
      )
      .sort((a, b) => first(a) - first(b) || a.label.localeCompare(b.label));
    el.hidden = !packagesReady || !matches.length || (g === "system" && !ui.system);
    if (el.hidden) {
      $("[data-role=list]", el).innerHTML = "";
      continue;
    }
    any = true;
    const rest = q || ui.open[g] ? 0 : Math.max(0, matches.length - FOLD);
    $("[data-role=list]", el).innerHTML =
      matches
        .slice(0, matches.length - rest)
        .map(appRow)
        .join("") + (rest ? `<button class="more" data-more="${g}">Show ${rest} more</button>` : "");
    for (const input of $$("[data-app]", el)) {
      const slot = input.nextElementSibling;
      const image = document.createElement("img");
      image.alt = "";
      image.className = "app-icon";
      image.onload = () => slot.replaceWith(image);
      image.src = ICON_URL + encodeURIComponent(input.dataset.app) + ".png";
    }
  }
  $("#noApps").textContent = packageError
    ? "Couldn’t load apps. Refresh the list before saving."
    : packagesReady
      ? "No apps match your search."
      : "Loading apps…";
  $("#noApps").hidden = any;
  $("#showSystem").checked = ui.system;
  countApps();
}
function selectApp(id, checked) {
  const a = apps.find((p) => p.id === id);
  if (!packagesReady || !a) return false;
  if (checked && a.group !== "apps") {
    try {
      if (
        !confirm(
          a.group === "magisk"
            ? 'Hide "' + id + '"?\n\nYou may lose the WebUI and new root prompts until you unlock.'
            : 'Hide system app "' +
                id +
                '"?\n\nDisabling a system app can interrupt essential phone functions.',
        )
      )
        return false;
    } catch {
      return false;
    }
  }
  $("#acceptRoles").checked = false;
  $("#acceptForget").checked = false;
  const draftSelected = new Set(S.draft.apps);
  if (checked) draftSelected.add(id);
  else draftSelected.delete(id);
  S.draft.apps = same([...draftSelected].sort(), [...S.saved.apps].sort())
    ? [...S.saved.apps]
    : [...draftSelected];
  countApps();
  syncSave();
  return true;
}
function invalidNumber() {
  return Object.entries(NUM_OPTS).some(([k, [, , min, max]]) => {
    const v = S.draft[k];
    return !Number.isInteger(v) || v < min || v > max;
  });
}
const countApps = () => ($("#appCount").textContent = `${S.draft.apps.length} selected`);
function syncOptions() {
  $$("[data-opt]").forEach((i) => {
    const v = S.draft[i.dataset.opt];
    if (i.type === "checkbox") i.checked = v;
    else if (i.type === "radio") i.checked = i.value === v;
    else if (i.value !== String(v)) i.value = v;
  });
  $("[data-opt=idleMin]").disabled = !S.draft.idle;
  ["Lock", "Unlock"].forEach((k) => ($(`[data-rootnote=${k}]`).hidden = S.draft["as" + k] !== "root"));
  $("#s-adv").setAttribute("aria-expanded", ui.advanced);
  $("#advanced").hidden = !ui.advanced;
}
function syncSave() {
  const empty = ["lock", "unlock"].find((k) => !S.draft[k].length),
    bad = invalidNumber();
  const suggestCleanup = ui.excluded?.size && !ui.cleanupDismissed;
  $("#saveBar").hidden = view !== "set" || !!ui.rec || (!dirty() && !suggestCleanup) || S.err || S.nobridge;
  const forget = failedRemovals();
  $("#forgetWarning").hidden = !forget.length;
  $("#forgetMessage").textContent = forget.length
    ? "Remove " + forget.join(", ") + " from recovery. These apps may stay hidden."
    : "";
  const [title, detail] = pendingReload
    ? ["Save incomplete.", "Retry Save & apply."]
    : empty
      ? [`Your ${empty} combo is empty.`, "Add one before saving."]
      : bad
        ? ["Check the number outlined in red.", ""]
        : ui.excluded?.size
          ? [forget.length ? "Check the list." : "Unlock first.", "Saving will remove protected apps from the saved list."]
          : ["Unsaved changes.", "Not applied until you save."];
  $("#roleWarning").hidden = !needsRoleConfirmation();
  $("#saveTitle").textContent = title;
  $("#saveDetail").textContent = detail;
  syncBusy();
}

/* ---------- check-in ---------- */
const which = () => ["lock", "unlock"][ck.step];

function practice(due = false) {
  if (ck || active || saving || toggling || S.dead) return;
  if (!canPractice()) return toast("Save both combos before practicing.");
  view = "ck";
  ck = {
    step: 0,
    state: "idle",
    hint: false,
    looked: false,
    said: [],
    due,
    session: requestId(),
    recipes: { lock: S.saved.lock, unlock: S.saved.unlock },
  };
  show();
  drawCheckin();
  scroller.scrollTop = 0;
}
function drawCheckin() {
  const done = ck.state === "done";
  $("#checkin").classList.toggle("is-done", done);
  $("#ckTry").hidden = done;
  $("#ckDone").hidden = !done;
  if (done) {
    strips.doneLock.show(ck.recipes.lock, "ok");
    strips.doneUnlock.show(ck.recipes.unlock, "ok");
  } else {
    strips.check.show(ck.hint ? ck.recipes[which()] : [], ck.hint ? "hint" : "idle");
  }
  syncCheckin();
  syncLayout();
}
function syncCheckin() {
  const w = which(),
    s = ck.state,
    seen = ck.looked;
  const [title, text] = {
    idle: ck.step
      ? ["Now your unlock combo", "Still practice. Nothing on your phone changes."]
      : [
          "Press your lock combo",
          "Use the real buttons on the side of your phone. This is practice, so nothing gets locked.",
        ],
    live: [
      "Press your buttons now",
      "Until you finish or stop, they won’t change the volume or turn off the screen.",
    ],
    bad: [
      `That’s not your ${w} combo`,
      `Here’s what you pressed. Nothing was ${ck.step ? "unlocked" : "locked"}.<span class="vh"> ${ck.said.map(say).join(", ")}.</span>`,
    ],
    ok: [`That’s your ${w} combo`, ck.step ? "Nothing was unlocked." : "Nothing was locked. One more to go."],
    done: [seen ? "Both combos work" : "You remember both", "Nothing was locked or unlocked."],
  }[s];
  $("#ckCount").textContent = s === "done" ? "Done" : `${ck.step + 1} of 2`;
  $("#ckTitle").textContent = title;
  $("#ckText").innerHTML = text;
  $("#ckFit").hidden = s === "ok";
  $("#ckReveal").hidden = ck.hint || s === "ok";
  $("#ckRecipe").hidden = !ck.hint || s === "ok";
  $("#ckTokens").innerHTML = (ck.hint ? ck.recipes[w] : []).map((t) => chip(t)).join("");
  $("#ckCadence").hidden = !S.saved.remind;
  const [act, label] = {
    idle: ["go", "Start"],
    live: ["stop", "Stop"],
    bad: ["go", "Try again"],
    ok: ["next", ck.step ? "Finish" : "Continue to unlock combo"],
    done: ["close", "Done"],
  }[s];
  $("#ckMain").dataset.do = act;
  $("#ckMain").textContent = label;
  $("#ckLater").style.visibility = s === "done" ? "hidden" : "";
  $("#ckMute").textContent = S.saved.remind ? "Turn off reminders" : "Reminders are off. Turn on";
  $("#nextLabel").hidden = !S.saved.remind;
  $("#nextDate").textContent = S.saved.remind
    ? dates(...(ck.short ? [7, 10] : [21, 30]))
    : "No more reminders";
  $("#nextWhy").textContent = !S.saved.remind
    ? "You can still practice any time from Combos."
    : seen
      ? "Sooner than usual, because you looked at a combo."
      : ck.short
        ? "Sooner than usual after a missed attempt."
        : "You can practice sooner from Combos.";
  syncBusy();
}
function dates(a, b) {
  const at = (n) => new Date(Date.now() + n * 864e5),
    f = (d) => d.toLocaleDateString("en-GB", { day: "numeric", month: "long" }),
    A = at(a),
    B = at(b);
  return A.getMonth() === B.getMonth() ? `${A.getDate()} to ${f(B)}` : `${f(A)} to ${f(B)}`;
}

function requestId() {
  return "r" + Date.now() + "_" + Math.floor(Math.random() * 1e6);
}

// A poll can contain several transitions, including an entire click. Anchor the
// first snapshot to the WebView clock, then use kernel deltas for every mark.
function plot(strip, trace, lines, final = false) {
  // Validate before choosing the clock origin. A truncated last event would
  // otherwise give every mark in an otherwise valid snapshot a NaN timestamp.
  // The daemon records at most 256 events in a 21-second capture.
  lines = lines.slice(0, 256).filter((line) => {
    const match = /^(\d{1,5}):([A-Z_]+):[01]$/.exec(line);
    return match && keyFor(match[2]);
  });
  if (!lines.length) {
    if (final) strip.wipe();
    return;
  }
  if (!trace.lines.every((line, i) => line === lines[i])) {
    strip.start();
    trace.lines = [];
    trace.origin = null;
  }
  if (!strip.on) strip.start();
  if (trace.origin == null) {
    const last = Number(lines[lines.length - 1].split(":")[0]) / 1000;
    trace.origin = performance.now() / 1000 - last;
  }
  for (const line of lines.slice(trace.lines.length)) {
    const [ms, code, dir] = line.split(":"),
      k = keyFor(code);
    const t = trace.origin + Number(ms) / 1000;
    if (dir === "1") {
      strip.press(k);
      const mark = strip.marks.find((m) => m.k === k && m.t1 == null);
      if (mark) mark.t0 = t;
    } else {
      const mark = strip.marks.find((m) => m.k === k && m.t1 == null);
      strip.release(k);
      if (mark) mark.t1 = Math.max(t, mark.t0);
    }
  }
  trace.lines = lines;
  if (final) strip.freeze(final);
}
function stopCapture(after, finish = false) {
  if (!active?.strip || active.cancelled) return;
  active.cancelled = true;
  active.after = after;
  active.finish = finish;
  if (active.listening) return cancel(active);
}
async function cancel(job) {
  job.sentCancel = true;
  if (!(await writeFile(REQUEST, "id=" + job.id + "\naction=" + (job.finish ? "finish" : "cancel") + "\n")))
    toast("Couldn’t stop. Waiting for the daemon.");
}

// Only the daemon can acknowledge a grab, decide a match or normalize a draft.
// Read both files with one bridge invocation and correlate them independently.
async function request(action, strip = null) {
  if (active || S.dead) return {};
  const id = requestId();
  const job = (active = { id, strip, lines: [] });
  syncBusy();
  try {
    if ((await sh("mkdir -p " + shq(CTL))).errno) return {};
    const session = ck ? "session=" + ck.session + "\n" : "";
    if (!(await writeFile(REQUEST, "id=" + id + "\naction=" + action + "\n" + session))) return {};
    const poll =
      "cat " +
      shq(RESULT) +
      " 2>/dev/null" +
      (strip ? "; echo __live__; cat " + shq(LIVE) + " 2>/dev/null || :" : "");
    let deadline = performance.now() + 12000;
    while (performance.now() < deadline) {
      const start = performance.now();
      const { stdout } = await sh(poll);
      const [result, live = ""] = stdout.split("__live__");
      const fields = parseConfig(result);
      if (fields.id === id && fields.status) {
        if (fields.status !== "listening") {
          if (strip && fields.events) {
            const mode = { ok: "idle", matched: "ok", mismatch: "bad" }[fields.status];
            if (mode) plot(strip, job, fields.events.split(","), mode);
          }
          // Consume only our reply. Never include a trace in a shell command.
          await sh("grep -qx " + shq("id=" + id) + " " + shq(RESULT) + " && rm -f " + shq(RESULT));
          return fields;
        }
        if (strip && !job.listening) {
          job.listening = true;
          deadline = performance.now() + 23500;
          strip.start();
          if (ck) {
            ck.state = "live";
            syncCheckin();
          } else syncCombo(ui.rec);
          if (document.hidden) job.cancelled = true;
          if (job.cancelled) await cancel(job);
        }
        const [owner, ...events] = live.trim().split(/\r?\n/);
        if (strip && owner === "id=" + id) plot(strip, job, events);
      }
      await sleep(Math.max(10, 110 - (performance.now() - start)));
    }
    if (strip && !job.sentCancel) {
      job.finish = false;
      await cancel(job);
    }
    return {};
  } finally {
    strip?.stop();
    active = null;
    syncBusy();
    if (job.after && ck)
      setTimeout(() => {
        if (ck && !active) job.after();
      }, 0);
  }
}
function captureError(status) {
  if (status === "empty") return "No buttons detected. Try again when you’re ready.";
  if (status === "cancelled") return "Listening stopped. Previous combos kept.";
  return "Couldn’t capture buttons. Check the daemon and try again.";
}
async function record(k) {
  if (ui.rec === k) return stopCapture(null, true);
  if (active || saving || toggling || S.dead || ck) return;
  ui.rec = k;
  ui.settled = null;
  ui.drawn = null;
  const strip = strips[k];
  strip.show([], "idle");
  syncSettings();
  strip.el.scrollIntoView({ block: "nearest" });
  const result = await request("record_" + k, strip);
  ui.rec = null;
  const tokens = parseRecipe(result[k + "_pattern"]);
  if (result.status === "ok" && tokens.length) {
    S.draft[k] = tokens;
    ui.settled = k;
    if (result.events) ui.drawn = clone(tokens);
  } else toast(captureError(result.status));
  syncSettings();
}
async function verify() {
  if (!ck || active || saving) return;
  const k = which(),
    strip = strips.check;
  Strip.holdMs = S.saved.holdMs;
  ck.state = "idle";
  drawCheckin();
  $("#ckMain").textContent = "Connecting…";
  const result = await request("verify_" + k, strip);
  if (result.status === "matched") {
    if (ck.step && result.complete !== "1") {
      ck.step = 0;
      ck.hint = false;
      ck.state = "idle";
      ck.session = requestId();
      drawCheckin();
      return toast("Your session changed. Try both combos again.");
    }
    if (ck.step) ck.short = Number(result.interval_days) < 21;
    ck.state = "ok";
    ck.hint = false;
    if (!result.events) strip.show(ck.recipes[k], "ok");
  } else if (result.status === "mismatch") {
    ck.state = "bad";
    ck.hint = false;
    if (!result.events) strip.freeze("bad");
    ck.said = strip.tokens();
  } else {
    ck.state = "idle";
    drawCheckin();
    if (result.status !== "cancelled") toast(captureError(result.status));
    return;
  }
  syncCheckin();
}
async function revealHint() {
  if (active) return stopCapture(revealHint);
  const step = which();
  const current = ck;
  const cfg = await sh("cat " + shq(CFG) + " 2>/dev/null");
  if (current !== ck || active || saving || step !== which()) return;
  const tokens = parseRecipe(parseConfig(cfg.stdout)[step + "_pattern"]);
  if (cfg.errno || !tokens.length || (await request("hint")).status !== "ok")
    return toast("Couldn’t load the saved combo. Please try again.");
  ck.recipes[step] = tokens;
  ck.state = "idle";
  ck.hint = ck.looked = true;
  drawCheckin();
}
function closeCheckin() {
  dismissed = true;
  openSettings();
}
async function notNow() {
  if (active) return stopCapture(notNow);
  const deferred = !ck.due || (await request("defer")).status === "ok";
  closeCheckin();
  if (!deferred) toast("Couldn’t snooze the notification. You can dismiss it in Android.");
}
async function toggleReminders() {
  if (active) return stopCapture(toggleReminders);
  if (saving || !ck) return;
  saving = true;
  syncBusy();
  try {
    const enabled = !S.saved.remind;
    const cfg = await sh("cat " + shq(CFG) + " 2>/dev/null");
    const updated = cfg.stdout.replace(/^[ \t]*opt_combo_reminders[ \t]*=.*(?:\n|$)/gm, "");
    if (
      cfg.errno ||
      !(await writeFile(
        CFG,
        updated + (updated.endsWith("\n") ? "" : "\n") + "opt_combo_reminders=" + Number(enabled) + "\n",
      ))
    ) {
      return toast("Couldn’t save. Check root access and try again.");
    }
    S.saved.remind = S.draft.remind = enabled;
    const r = await sh(RELOAD);
    if (!enabled && (r.errno || S.dead)) await cancelNotice("combo");
    if (!enabled) closeCheckin();
    else syncCheckin();
    toast(
      r.errno
        ? "Saved, but the daemon needs a reload."
        : enabled
          ? "Combo reminders are on."
          : "Combo reminders are off.",
    );
  } finally {
    saving = false;
    syncBusy();
  }
}
async function cancelNotice(which) {
  await sh("timeout 10 " + shq(DAEMON) + " --notifications " + shq(which));
}
async function setLocking(on) {
  if (!configReady || active || saving || toggling) return;
  statusSequence++;
  toggling = true;
  syncBusy();
  try {
    if (on) {
      // Signal first: a failed reload must leave the recovery marker intact.
      const r = await sh(RELOAD + " && rm -f " + shq(PAUSED));
      if (r.errno) return toast("Couldn’t change locking. Check root permissions.");
      if (S.boot) {
        if (S.dead) await cancelNotice("boot");
        toast("Locking resumed.");
      }
    } else {
      if (!(await writeFile(PAUSED, "reason=manual\n")))
        return toast("Couldn’t change locking. Check root permissions.");
      if ((await sh(RELOAD)).errno) toast("Locking is off. Couldn’t signal the daemon.");
    }
    S.on = on;
    S.boot = false;
  } finally {
    toggling = false;
    syncSettings();
  }
}

async function refreshDaemon() {
  if (!configReady || toggling) return;
  const seq = ++statusSequence;
  const [daemon, paused, reminder] = await Promise.all([
    sh("pgrep -f " + shq("^" + DAEMON + "$") + " >/dev/null 2>&1 && echo up || echo down"),
    sh("cat " + shq(PAUSED) + " 2>/dev/null"),
    sh("cat " + shq(REMINDERS) + " 2>/dev/null"),
  ]);
  if (toggling || seq !== statusSequence) return;
  S.dead = daemon.stdout.trim() !== "up";
  S.on = !!paused.errno;
  S.boot = !S.on && paused.stdout.trim() !== "reason=manual";
  syncSettings();
  const { reminder_due } = parseConfig(reminder.stdout);
  const now = Math.floor(Date.now() / 1000);
  if (
    !reminder.errno &&
    !S.boot &&
    !dismissed &&
    S.saved.remind &&
    canPractice() &&
    now >= MIN_VALID_EPOCH &&
    reminder_due === "1"
  )
    practice(true);
}

// Check before writing config and again just before replacing the recovery list.
function removalGuard(selected, forget) {
  const removed = ui.savedPackages.filter((id) => !selected.includes(id));
  if (!removed.length) return "";
  const locked = shq(DIR + "/locked"), unlocking = shq(DIR + "/unlocking");
  // The CLI leaves unlocking on partial failure. Allow only acknowledged failures
  // and excluded apps the same attempt explicitly reported as restored.
  const partial = forget.length && removed.every(
    (id) => forget.includes(id) || (ui.excluded.has(id) && unlockResults.get(id) === "restored"),
  );
  return partial
    ? `( [ -f ${unlocking} ] || [ ! -e ${locked} ] )`
    : `[ ! -e ${locked} ] && [ ! -e ${unlocking} ]`;
}

async function save() {
  if (!configReady || !packagesReady) return toast("Load settings and apps before saving.");
  if (active || saving || toggling || ck) return;
  const d = clone(S.draft);
  if (!d.lock.length || !d.unlock.length) return toast("Set both combos first.");
  if (d.lock.length > 32 || d.unlock.length > 32) return toast("Each combo can have up to 32 actions.");
  if (same(d.lock, d.unlock)) return toast("Choose different Lock and Unlock combos.");
  for (const kind of ["Lock", "Unlock"]) {
    if (new TextEncoder().encode(d["cmd" + kind]).length > 511)
      return toast("The " + kind + " command exceeds 511 UTF-8 bytes.");
  }
  if (invalidNumber()) return toast("Check the number outlined in red.");
  if (d.apps.length > 256) return toast("Select up to 256 apps.");
  if (needsRoleConfirmation() && !$("#acceptRoles").checked)
    return toast("Check your selection for default apps before saving.");
  const forget = failedRemovals();
  if (forget.length && !$("#acceptForget").checked) return toast("Confirm removal from recovery first.");
  const guard = removalGuard(d.apps, forget);
  saving = true;
  syncBusy();
  try {
    if (guard && (await sh(guard)).errno !== 0)
      return toast(forget.length ? "Retry Unlock now or remove only failed apps." : "Unlock before removing apps, then save again.");
    const config = buildConfig(d);
    if (!(await writeFile(CFG, config))) return toast("Save incomplete. Check root permissions and retry.");
    disk = parseConfig(config);
    pendingReload = true;
    if (!(await writeFile(PKG, d.apps.join("\n") + "\n", guard)))
      return toast(guard ? "Save incomplete. Unlock and retry." : "Save incomplete. Check root permissions and retry.");
    S.saved = d;
    ui.savedPackages = d.apps;
    unlockResults.clear();
    $("#acceptForget").checked = false;
    ui.excluded.clear();
    if (!d.remind && S.dead) await cancelNotice("combo");
    if ((await sh(RELOAD)).errno)
      return toast("Saved to disk, but failed to signal daemon. Retry Save & apply.");
    pendingReload = false;
    ui.settled = null;
    if (forget.length) return toast("Saved. Tap Unlock now again to finish recovery.");
    toast(
      dirty()
        ? "Saved. Newer edits are still drafts."
        : !S.on
          ? "Saved. Locking is still off."
          : S.dead
            ? "Saved. Daemon stopped."
            : "Saved and reload requested.",
    );
  } finally {
    saving = false;
    syncSettings();
  }
}

async function loadLog() {
  const r = await sh("lockem log 200 2>/dev/null");
  S.log = r.errno ? "Couldn’t read the log." : r.stdout.trim();
  $("#log").textContent = S.log;
  $("#log").scrollTop = 1e6;
}
async function debugLock() {
  unlockResults.clear();
  const r = await sh("lockem lock");
  toast(r.errno ? "Couldn’t request lock. Check daemon status." : "Lock requested.");
  await refreshDaemon();
}
async function debugUnlock() {
  if (saving || active || toggling) return;
  saving = true;
  syncBusy();
  unlockResults.clear();
  $("#acceptForget").checked = false;
  try {
    const r = await sh("lockem unlock");
    if (!r.errno) return toast("Unlocked all packages.");
    for (const line of r.stdout.split(/\r?\n/)) {
      const match = /^(FAILED unlock|unlocked): ([A-Za-z0-9._]+)$/.exec(line);
      if (match && ui.savedPackages?.includes(match[2]))
        unlockResults.set(match[2], match[1] === "unlocked" ? "restored" : "failed");
    }
    toast([...unlockResults.values()].includes("failed")
      ? "Unlock incomplete. Retry or deselect failed apps to remove them from recovery."
      : "Unlock incomplete. Check the log and retry.");
  } finally {
    saving = false;
    syncApps();
    syncSave();
  }
}

const comboOf = (b) => b.closest("[data-combo]").dataset.combo;
const DO = {
  practice: () => practice(),
  go: verify,
  stop: () => stopCapture(),
  reveal: revealHint,
  next() {
    if (ck.step) {
      ck.state = "done";
      drawCheckin();
      return;
    }
    ck.step = 1;
    ck.hint = false;
    return verify();
  },
  later: notNow,
  close: closeCheckin,
  mute: toggleReminders,
  record: (b) => record(comboOf(b)),
  build(b) {
    const k = comboOf(b);
    ui.build[k] = !ui.build[k];
    syncCombo(k);
  },
  add(b) {
    const k = comboOf(b),
      c = b.closest(".build");
    if (S.draft[k].length >= 32) return toast("Each combo can have up to 32 actions.");
    S.draft[k].push($("[data-role=key]", c).value + " " + $("[data-role=type]", c).value);
    syncCombo(k);
    syncSave();
  },
  clear(b) {
    const k = comboOf(b);
    S.draft[k] = [];
    syncCombo(k);
    syncSave();
  },
  lockNow: debugLock,
  unlockNow: debugUnlock,
  retry: init,
  refreshApps: () => loadPackages(true),
  advanced() {
    ui.advanced = !ui.advanced;
    syncOptions();
  },
  refreshLog: loadLog,
  async clearLog() {
    if ((await sh(": > " + shq(LOGFILE))).errno) return toast("Couldn’t clear the log.");
    await loadLog();
  },
  discard() {
    ui.cleanupDismissed = true;
    $("#acceptForget").checked = false;
    S.draft = clone(S.saved);
    ui.settled = null;
    syncSettings();
  },
  save,
};
app.addEventListener("click", (e) => {
  const t = e.target;
  if (!configReady && !t.closest("[data-do=retry]")) return;
  if (t.closest("[aria-disabled=true]")) {
    e.preventDefault();
    return toast(
      active ? "Stop recording first." : !S.on ? "Turn on locking first." : "Action unavailable right now.",
    );
  }
  const b = t.closest("[data-do]");
  if (b) return DO[b.dataset.do](b);
  const l = t.closest("[data-layout]");
  if (l) return setLayout(l.dataset.layout);
  const m = t.closest("[data-more]");
  if (m) {
    ui.open[m.dataset.more] = true;
    return syncApps();
  }
  const x = t.closest("[data-rm]");
  if (x) {
    /* removing one half of a press / unpress pair removes both */
    const k = comboOf(x),
      a = S.draft[k],
      i = +x.dataset.rm,
      [key, act] = a[i].split(" ");
    let j = -1;
    if (act === "press") j = a.indexOf(key + " unpress", i);
    if (act === "unpress") j = a.lastIndexOf(key + " press", i);
    S.draft[k] = a.filter((_, n) => n !== i && n !== j);
    syncCombo(k);
    return syncSave();
  }
  if (t.closest("#ckStrip .tab")) toast("Use the real button, just past this edge of the screen.");
});
function edit(i) {
  const k = i.dataset.opt;
  S.draft[k] =
    i.type === "checkbox" ? i.checked : i.type === "number" ? (i.value === "" ? "" : +i.value) : i.value;
  syncOptions();
  syncSave();
}
app.addEventListener("change", (e) => {
  if (!configReady) return;
  const i = e.target;
  if (i.id === "acceptRoles" || i.id === "acceptForget") return syncBusy();
  if (i.id === "master") return setLocking(i.checked);
  if (i.id === "showSystem") {
    ui.system = i.checked;
    return loadPackages();
  }
  if (i.dataset.app) {
    if (!selectApp(i.dataset.app, i.checked)) i.checked = S.draft.apps.includes(i.dataset.app);
  } else if (i.dataset.opt) edit(i);
});
app.addEventListener("input", (e) => {
  if (!configReady) return;
  const i = e.target;
  if (i.id === "search") {
    ui.query = i.value;
    syncApps();
  } else if (i.dataset.opt && /text|number/.test(i.type)) edit(i);
});
addEventListener("resize", () =>
  Object.values(strips).forEach((s) => {
    if (!s.on) s.fit();
  }),
);
document.addEventListener("visibilitychange", () => {
  if (document.hidden) stopCapture();
  else refreshDaemon();
});
async function init() {
  S.err = false;
  $("#row-privateSpace").hidden = true;
  syncSettings();
  if (!HAS_BRIDGE) return;
  const [cfg] = await Promise.all([sh("cat " + shq(CFG) + " 2>/dev/null"), detectLayout()]);
  if (cfg.errno) {
    S.err = true;
    syncSettings();
    return;
  }
  disk = parseConfig(cfg.stdout);
  S.saved = settings(disk);
  S.draft = clone(S.saved);
  configReady = true;
  await Promise.all([
    refreshDaemon(),
    loadPackages(),
    loadLog(),
    sh("timeout 15 dumpsys user 2>/dev/null").then((r) => {
      $("#row-privateSpace").hidden = !!r.errno || !hasPrivateSpace(r.stdout);
    }),
  ]);
}
document.addEventListener("DOMContentLoaded", init);
