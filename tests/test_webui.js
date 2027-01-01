"use strict";

// Execute both shipped scripts with a small DOM and an in-memory ksu bridge.
// The fake monotonic clock advances on each sleep, including timeout paths.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const readFile = (file) => fs.readFileSync(path.join(__dirname, "..", file), "utf8");
const html = readFile("webroot/index.html");
const elements = new Map();
function get(selector) {
  if (!elements.has(selector)) {
    const classes = new Set();
    elements.set(selector, {
      events: {},
      style: { setProperty() {} },
      dataset: {},
      children: [],
      clientWidth: 320,
      addEventListener(event, fn) {
        this.events[event] = fn;
      },
      setAttribute(k, v) {
        this[k] = String(v);
      },
      append(child) {
        this.children.push(child);
      },
      scrollIntoView() {},
      remove() {},
      classList: {
        add(...names) {
          names.forEach((n) => classes.add(n));
        },
        remove(...names) {
          names.forEach((n) => classes.delete(n));
        },
        contains: (n) => classes.has(n),
        toggle(n, on) {
          if (on) classes.add(n);
          else classes.delete(n);
        },
      },
      querySelector: (s) => get(selector + " " + s),
      querySelectorAll: () => [],
    });
  }
  return elements.get(selector);
}
const groups = ["apps", "magisk", "system"].map((group) => {
  const e = get("[data-group=" + group + "]");
  e.dataset.group = group;
  return e;
});
const opts = Array.from(html.matchAll(/<input [^>]+data-opt="(\w+)"[^>]*>/g), ([tag, opt]) => {
  const input = get("[data-opt=" + opt + "]");
  input.dataset.opt = opt;
  input.type = tag.match(/type="(\w+)"/)[1];
  return input;
});
const document = {
  ...get("document"),
  documentElement: get("html"),
  scrollingElement: get("body"),
  querySelector: get,
  querySelectorAll: (s) => (s === "[data-group]" ? groups : s === "[data-opt]" ? opts : []),
  createElement: () => get(Symbol()),
};
let fail = null,
  lockMarker = null,
  lockOnConfigWrite = false,
  rolesUnavailable = false,
  homeFallback = "priority=0\napp.home/.Launcher",
  unlockOutput = "",
  paused = "boot_escape",
  due = false,
  dueAt = 0,
  maker = "Google",
  brand = "Oppo",
  clock = 0;
let diskConfig =
  "lock_pattern=click:KEY_POWER\nunlock_pattern=hold:KEY_VOLUMEUP\nautolock_timeout_min=9999\n";
let diskList = "app.hidden\n# skip\n";
let action = "",
  request = "",
  polls = 0,
  response = "matched",
  assisted = false,
  complete = true,
  layout;
const writes = [],
  commands = [];
const context = vm.createContext({
  document,
  window: get("window"),
  addEventListener() {},
  innerHeight: 844,
  TextEncoder,
  btoa,
  localStorage: { getItem: () => layout, setItem: (_, v) => (layout = v) },
  matchMedia: () => ({ matches: true }),
  requestAnimationFrame() {},
  performance: { now: () => clock },
  clearTimeout() {},
  setTimeout(fn, ms) {
    if (ms < 1000) {
      clock += ms;
      fn();
    }
  },
  confirm() {
    throw new Error("unsupported");
  },
  ksu: {
    exec(cmd, _, cb) {
      commands.push(cmd);
      let errno = fail && cmd.includes(fail) ? 1 : 0,
        output = "";
      if (lockMarker && cmd.includes("[ ! -e '/data/adb/lockem/" + lockMarker + "' ]")) errno = 1;
      if (cmd === "lockem unlock") output = unlockOutput;
      if (cmd.startsWith("pgrep")) output = "up";
      if (cmd.endsWith(".manufacturer")) output = maker;
      if (cmd.endsWith(".brand")) output = brand;
      if (cmd.startsWith("cat ")) {
        if (cmd.includes("/paused")) {
          if (paused) output = paused === "legacy" ? "" : "reason=" + paused + "\n";
          else errno = 1;
        }
        if (cmd.includes("/reminders"))
          output = "reminder_due=" + Number(due) + "\ndue_at=" + dueAt + "\n";
        if (cmd.includes("/config")) output = diskConfig;
        if (cmd.includes("packages.list")) output = diskList;
        if (cmd.includes("/record_result")) {
          const id = request.split("\n")[0];
          if (action === "hint" || action === "defer") {
            if (action === "hint") assisted = true;
            output = id + "\nstatus=ok\n";
          } else if (response !== "timeout") {
            assert(cmd.includes("live_events"));
            const k = action.startsWith("record") ? "power" : "check";
            if (!polls++) output = "id=stale\nstatus=matched\ncomplete=1\n";
            else if (polls === 2) output = id + "\nstatus=listening\n__live__\nid=stale\n0:KEY_VOLUMEUP:1\n";
            else if (polls === 3) {
              assert.equal(run("active.strip.marks.length"), 0);
              output = id + "\nstatus=listening\n__live__\n" + id + "\n0:KEY_VOLUMEDOWN:1\n";
            } else {
              assert.equal(run("active.strip.lane('down').classList.contains('pressed')"), true);
              assert.equal(run("active.strip.el.dataset.mode"), "live");
              if (response === "mismatch") assisted = true;
              const ev =
                k === "power" ? "0:KEY_POWER:1,730:KEY_POWER:0" : "0:KEY_VOLUMEDOWN:1,129:KEY_VOLUMEDOWN:0";
              output = [
                id,
                "status=" + response,
                "complete=" + Number(complete),
                "interval_days=" + (assisted ? 8 : 26),
                "events=" + ev,
                "lock_pattern=hold:KEY_POWER",
              ].join("\n");
            }
          }
        }
      }
      if (cmd.includes("/reload") && cmd.includes("/paused") && !errno) paused = false;
      if (cmd.includes("list packages -3"))
        output = [
          "app.one",
          "app.two",
          "app.three",
          "app.four",
          "app.five",
          "app.six",
          "app.home",
          "app.home2",
          "app.ime",
          "app.dialer",
          "app.fallback",
          "com.android.settings",
          "app.vpn",
          "com.topjohnwu.magisk",
        ]
          .map((n) => "package:" + n)
          .join("\n");
      if (cmd.includes("get-role-holders --user 0 android.app.role.HOME")) output = "app.home, app.home2";
      if (cmd.includes("get-role-holders --user 0 android.app.role.DIALER")) output = "app.dialer";
      if (cmd.includes("settings --user 0 get secure default_input_method")) output = "app.ime/.Keyboard";
      if (cmd.includes("cmd telecom get-default-dialer")) output = "app.fallback";
      if (cmd.includes("timeout 15 telecom get-default-dialer")) output = "app.one";
      if (cmd.includes("resolve-activity --brief --user 0")) output = homeFallback;
      if (rolesUnavailable && /get-role-holders|resolve-activity|get-default-dialer/.test(cmd)) errno = 124;
      if (cmd.includes("list packages -s")) output = "package:sys.app\n";
      if (cmd.startsWith("echo ")) {
        const content = Buffer.from(cmd.split(" ")[1], "base64").toString();
        assert.match(cmd, /\.ui\.tmp/);
        if (!errno) {
          if (cmd.includes("/request")) {
            request = content;
            action = request.match(/^action=(.+)$/m)[1];
            polls = 0;
          } else if (cmd.includes("/paused")) paused = content.trim().split("=")[1];
          else {
            if (cmd.includes("/config")) {
              diskConfig = content;
              if (lockOnConfigWrite) lockMarker = "locked";
            } else diskList = content;
            writes.push(content);
          }
        }
      }
      context.window[cb](errno, output, "");
    },
  },
});
const run = (s) => vm.runInContext(s, context);
run(readFile("webroot/strip.js"));
run(readFile("webroot/app.js"));
const change = (target) => get("#app").events.change({ target });
const toggle = (checked) => change({ id: "master", checked });
const click = (action) => run("DO." + action + "()");
const field = (k) => get("[data-opt=" + k + "]");
const edit = (key, value) =>
  change({
    dataset: { opt: key },
    type: typeof value === "boolean" ? "checkbox" : "text",
    value,
    checked: value,
  });
const has = (id) => run("S.draft.apps.includes(" + JSON.stringify(id) + ")");
const select = (id, checked = true) => change({ dataset: { app: id }, checked });
const rows = (group) => get("[data-group=" + group + "] [data-role=list]").innerHTML;
function testLiveCorpus() {
  const strip = run("strips.lock");
  const trace = { lines: [] };
  const broken = [
    "", "1:KEY_POWER", "2:KEY_POWER:1:extra", "3:KEY_POWER:2", "4:KEY_POWER:1\0",
    "5:KEY_UNKNOWN:1", "6:\tKEY_POWER:1", "-1:KEY_VOLUMEUP:1", "1e9:KEY_POWER:0",
    "9".repeat(400) + ":KEY_POWER:1", "x:KEY_POWER:0",
  ];
  run("plot")(strip, trace, ["0:KEY_VOLUMEUP:1", ...broken]);
  assert.equal(strip.marks.length, 1);
  assert(Number.isFinite(strip.marks[0].t0));
  run("plot")(strip, trace, ["0:KEY_VOLUMEUP:1", ...broken, "120:KEY_VOLUMEUP:0"], "idle");
  assert.equal(strip.marks.length, 1);
  assert(Math.abs(strip.marks[0].t1 - strip.marks[0].t0 - 0.12) < 1e-6);
  strip.start();
  run("plot")(strip, trace, broken, "idle");
  assert(!strip.on && !strip.marks.length);
}
async function main() {
  testLiveCorpus();
  assert(html.indexOf('src="strip.js"') < html.indexOf('src="app.js"'));
  assert.equal((html.match(/maxlength="511"/g) || []).length, 2);
  fail = "/config";
  await run("init()");
  assert(!get("#noteLoad").hidden && get("#master").disabled);
  await run("save()");
  assert.equal(writes.length, 0);
  fail = null;
  await click("retry");
  assert(!get("#noteBoot").hidden && !get("#master").checked);
  assert(field("remind").checked);
  assert.equal(field("idleMin").value, 1440);
  assert.equal(field("holdMs").value, 500);
  assert.equal(field("escapeSec").value, 6);
  assert(get("#row-privateSpace").hidden);
  assert.equal(get("[data-do=lockNow]")["aria-disabled"], "true");
  assert.equal(get("#daemon").textContent, "Daemon running");
  await toggle(true);
  assert(!paused && get("#noteBoot").hidden);
  await toggle(false);
  await run("refreshDaemon()");
  assert.equal(paused, "manual");
  assert(!get("#master").checked && get("#noteBoot").hidden);
  fail = "/reload";
  await toggle(true);
  assert(!get("#master").checked);
  fail = null;
  paused = "legacy";
  await run("refreshDaemon()");
  assert(!get("#noteBoot").hidden);
  run("S.dead=true");
  await toggle(true);
  assert.match(commands.at(-1), /--notifications 'boot'$/);
  await run("refreshDaemon()");
  for (const [name, expected] of [
    ["GOOGLE", "power-top"],
    ["OnePlus", "split"],
    ["realme", "split"],
    ["Samsung", "vol-top"],
    ["Xiaomi", "vol-top"],
    ["", "split"],
  ]) {
    maker = name;
    await run("detectLayout()");
    assert.equal(run("chassis()"), expected);
  }
  for (const l of ["vol-top", "power-top", "split", "auto"]) {
    run("setLayout(" + JSON.stringify(l) + ")");
    assert.equal(layout, l);
    assert.equal(get("#app").dataset.chassis, l === "auto" ? "split" : l);
    assert(!run("dirty()"));
  }
  assert.match(rows("apps"), /Show 3 more/);
  assert.match(rows("apps"), /data-app="app.hidden" checked/);
  get("#app").events.input({ target: { id: "search", value: "vpn" } });
  assert.match(rows("apps"), /app.vpn/);
  assert.doesNotMatch(rows("apps"), /Show .* more/);
  run("ui.query='';ui.open.apps=true;syncApps()");
  for (const name of ["app.home", "app.home2", "app.dialer", "com.android.settings"]) {
    assert.doesNotMatch(rows("apps"), new RegExp('data-app="' + name + '"'));
    select(name);
    assert(!has(name));
  }
  assert.doesNotMatch(rows("apps"), /protected/);
  select("com.topjohnwu.magisk");
  assert(!has("com.topjohnwu.magisk"));
  assert(!commands.some((cmd) => cmd.includes("default_input_method")));
  assert.match(rows("apps"), /data-app="app.ime"/);
  select("app.ime");
  assert(has("app.ime"));
  select("app.ime", false);
  fail = "get-role-holders";
  diskList = "app.two\n";
  await click("refreshApps");
  assert(has("app.two") && !has("app.hidden"));
  assert.doesNotMatch(rows("apps"), /data-app="app.fallback"/);
  assert.doesNotMatch(rows("apps"), /data-app="app.home"/);
  fail = "cmd ";
  await click("refreshApps");
  assert.doesNotMatch(rows("apps"), /data-app="app.one"/);
  fail = null;
  assert(get("#roleWarning").hidden, "successful fallbacks need no warning");
  fail = "get-role-holders";
  for (homeFallback of ["priority=0\nandroid/com.android.internal.app.ResolverActivity", "none", "Error"]) {
    await click("refreshApps");
    select("app.home");
    assert(!get("#roleWarning").hidden && get("#saveBtn").disabled, homeFallback);
    assert.match(get("#roleMessage").textContent, /launcher/);
    await click("discard");
  }
  fail = null;
  rolesUnavailable = true;
  await click("refreshApps");
  assert(get("#roleWarning").hidden, "no confirmation for unchanged selections");
  assert.doesNotMatch(rows("apps"), /data-app="com.android.settings"/);
  select("app.home");
  assert(!get("#roleWarning").hidden && get("#saveBtn").disabled);
  await click("save");
  assert.equal(writes.length, 0);
  assert.match(get("#toast").textContent, /default/);
  get("#acceptRoles").checked = true;
  change({ id: "acceptRoles" });
  assert(!get("#saveBtn").disabled);
  select("app.two", false);
  assert(!get("#acceptRoles").checked, "changed selections need fresh consent");
  await click("discard");
  rolesUnavailable = false;
  const excluded = [
    "app.home", "app.dialer", "android", "com.android.systemui", "com.android.settings",
    "com.android.launcher3", "com.google.android.apps.nexuslauncher", "com.google.android.gms",
    "com.android.phone", "com.android.shell",
  ];
  diskList = ["app.hidden", "app.ime", ...excluded].join("\n") + "\n";
  await click("refreshApps");
  assert(get("#roleWarning").hidden);
  assert.match(rows("apps"), /data-app="app.ime" checked/);
  for (const id of excluded) {
    assert(!rows("apps").includes('data-app="' + id + '"'));
    select(id);
    assert(!has(id));
  }
  assert(!get("#saveBar").hidden, "offer to clean the saved list even with no other edits");
  const recoveryList = diskList;
  lockMarker = "locked";
  await click("save");
  assert.equal(diskList, recoveryList);
  assert.match(get("#toast").textContent, /Unlock/);
  await click("discard");
  assert(get("#saveBar").hidden);
  assert(!has("app.home") && !has("com.android.systemui"));
  assert.equal(writes.length, 0);
  select("app.one");
  assert.match(get("#saveDetail").textContent, /remove protected apps/);
  lockMarker = "unlocking";
  await click("save");
  assert.match(get("#toast").textContent, /Unlock/);
  assert.equal(diskList, recoveryList);
  assert.equal(writes.length, 0);
  lockMarker = null;
  await click("refreshApps");
  assert(has("app.one") && has("app.ime"));
  select("app.hidden", false);
  await change({ id: "showSystem", checked: true });
  assert(has("app.one") && !has("app.hidden"));
  select("sys.app");
  assert(!has("sys.app"));
  context.confirm = () => true;
  select("sys.app");
  await change({ id: "showSystem", checked: false });
  assert(has("sys.app"));
  for (const error of ["packages.list", "list packages -3", "list packages -s"]) {
    fail = error;
    await change({ id: "showSystem", checked: true });
    assert.match(get("#noApps").textContent, /Refresh/);
    assert(get("#saveBtn").disabled);
    await run("save()");
    assert.equal(writes.length, 0);
  }
  fail = null;
  await run("loadPackages()");
  assert(has("app.one") && has("sys.app"));
  const reject = async (expr, msg) => {
    run("globalThis.before=clone(S.draft);" + expr);
    await run("save()");
    assert.match(get("#toast").textContent, msg);
    run("S.draft=before");
    assert.equal(writes.length, 0);
  };
  await reject("S.draft.unlock=S.draft.lock", /different/);
  for (const key of ["cmdLock", "cmdUnlock"]) await reject("S.draft." + key + '="Я".repeat(256)', /511/);
  await reject('S.draft.apps=Array(257).fill("a")', /256/);
  for (const [key, n] of [
    ["holdMs", 99],
    ["idleMin", 1441],
    ["escapeSec", 1],
    ["holdMs", 100.1],
  ])
    await reject("S.draft." + key + "=" + n, /number/);
  response = "timeout";
  await run('record("lock")');
  assert.equal(action, "cancel");
  assert(!run("active"));
  response = "ok";
  await run('record("lock")');
  assert.equal(run("recipeToString(S.draft.lock)"), "hold:KEY_POWER");
  assert.equal(run("strips.lock.marks[0].k"), "power");
  assert.equal(run("ui.settled"), "lock");
  assert.equal(writes.length, 0);
  paused = "boot_escape";
  await run("refreshDaemon()");
  edit("cmdLock", "Я".repeat(255) + "!");
  edit("asLock", "root");
  assert(!get("[data-rootnote=Lock]").hidden);
  fail = "/reload";
  await click("save");
  assert.match(get("#toast").textContent, /failed to signal/);
  assert.equal(get("#saveDetail").textContent, "Retry Save & apply.");
  assert(!get("#saveBar").hidden);
  assert.equal(paused, "boot_escape");
  fail = null;
  await click("save");
  assert.match(diskConfig, /lock_cmd_user=root/);
  assert.match(diskConfig, /lock_pattern=hold:KEY_POWER/);
  assert.match(diskConfig, /^lock_saved_at=\d+$/m);
  assert.doesNotMatch(diskConfig, /^unlock_saved_at=/m);
  assert.equal(diskConfig.match(/^lock_saved_at=(.+)$/m)[1], writes[0].match(/^lock_saved_at=(.+)$/m)[1]);
  assert.equal(diskList, "app.ime\napp.one\nsys.app\n");
  assert.equal(paused, "boot_escape");
  assert(!get("#noteBoot").hidden && get("#saveBar").hidden);
  lockMarker = "locked";
  select("app.ime", false);
  await click("save");
  assert.match(get("#toast").textContent, /Unlock/);
  assert.equal(diskList, "app.ime\napp.one\nsys.app\n");
  // Lock starts after the preflight but before the new package list is renamed.
  lockMarker = null;
  lockOnConfigWrite = true;
  await click("save");
  assert.match(get("#toast").textContent, /incomplete/);
  assert.equal(diskList, "app.ime\napp.one\nsys.app\n");
  lockOnConfigWrite = false;
  assert.equal(lockMarker, "locked");
  select("app.ime");
  await click("save");
  assert(get("#saveBar").hidden, "saving settings without removing apps is allowed while locked");
  lockMarker = null;
  await toggle(true);
  await toggle(false);
  edit("vibrate", true);
  const beforeSave = commands.length;
  await click("save");
  assert.match(diskConfig, /^opt_vibrate=1$/m);
  assert.match(commands.at(-1), /ctl\/reload/);
  assert(!commands.slice(beforeSave).some((s) => s.includes("/paused")));
  assert.equal(paused, "manual");
  assert(!get("#master").checked);
  await toggle(true);
  due = true;
  run("const realNow=Date.now;Date.now=()=>1000");
  await run("refreshDaemon()");
  assert(!run("ck"));
  run("Date.now=realNow");
  due = false;
  dueAt = Math.floor(Date.now() / 1000) - 60;
  await run("refreshDaemon()");
  assert(!run("ck"));
  due = true;
  dueAt = Math.floor(Date.now() / 1000) + 86400;
  await run("refreshDaemon()");
  assert(get("#settings").hidden && !get("#checkin").hidden && get("#ckRecipe").hidden);
  response = "matched";
  await click("go");
  assert.equal(action, "verify_lock");
  const session = request.match(/^session=(.+)$/m)[1];
  assert.equal(get("#ckStrip").dataset.mode, "ok");
  await click("next");
  assert.equal(action, "verify_unlock");
  assert(request.includes("session=" + session));
  assert.equal(get("#ckCount").textContent, "2 of 2");
  await click("next");
  assert.equal(get("#ckCount").textContent, "Done");
  assert.equal(get("#nextDate").textContent, run("dates(21,30)"));
  await click("close");
  assert(!get("#settings").hidden);
  await click("practice");
  for (response of ["empty", "cancelled", "mismatch"]) {
    await click("go");
    assert.equal(run("ck.step"), 0);
    assert(get("#ckRecipe").hidden);
    if (response !== "mismatch") assert.equal(get("#ckMain").dataset.do, "go");
  }
  assert.equal(get("#ckStrip").dataset.mode, "bad");
  assert.equal(run("strips.check.marks[0].k"), "down");
  assert.equal(get("#ckTokens").innerHTML, "");
  response = "matched";
  assisted = false;
  run('S.draft.lock=["down click"];syncSave()');
  await click("reveal");
  assert.equal(action, "hint");
  assert(assisted);
  assert.equal(get("#ckStrip").dataset.mode, "hint");
  assert.match(get("#ckTokens").innerHTML, /Power<\/b>hold/);
  await click("go");
  assert(get("#ckRecipe").hidden);
  await click("next");
  await click("next");
  assert.equal(get("#nextDate").textContent, run("dates(7,10)"));
  await click("close");
  await run("practice(true)");
  await click("later");
  assert.equal(action, "defer");
  assert(get("#checkin").hidden);
  await click("practice");
  complete = false;
  await click("go");
  await click("next");
  assert.equal(run("ck.step"), 0);
  assert.match(get("#toast").textContent, /session changed/);
  complete = true;
  await click("later");
  await toggle(false);
  await click("practice");
  const savedConfig = diskConfig,
    previous = writes.length;
  edit("cmdLock", "draft");
  await click("mute");
  assert.equal(writes.length, previous + 1);
  assert.equal(diskConfig, savedConfig.replace("opt_combo_reminders=1\n", "") + "opt_combo_reminders=0\n");
  assert(!field("remind").checked && get("#checkin").hidden);
  assert.equal(field("cmdLock").value, "draft");
  assert.equal(run("recipeToString(S.draft.lock)"), "click:KEY_VOLUMEDOWN");
  assert(!get("#saveBar").hidden);
  assert.equal(paused, "manual");
  assert.match(commands.at(-1), /ctl\/reload/);
  await toggle(true);
  for (const kind of ["lock", "unlock"]) {
    diskConfig = savedConfig.replace(new RegExp("^" + kind + "_pattern=.*$", "m"), kind + "_pattern=");
    run("dismissed=false");
    dueAt = 0;
    await run("init()");
    assert(get("#practice").disabled);
    await click("practice");
    assert(!run("ck"));
  }
  diskConfig = savedConfig;
  await run("init()");
  assert(run("ck"));
  fail = "mkdir -p ";
  const beforeRequest = request;
  await click("go");
  assert.equal(request, beforeRequest);
  assert(!run("active"));
  fail = null;
  await click("later");
  fail = "lockem ";
  await run("debugUnlock()");
  assert.match(get("#toast").textContent, /incomplete/);
  await run("debugLock()");
  assert.match(get("#toast").textContent, /Couldn/);

  // A failed unlock only permits explicitly forgetting the named failures.
  fail = null;
  due = false;
  diskList = "app.ime\napp.one\napp.two\n";
  await click("refreshApps");
  lockMarker = "unlocking";
  select("app.one", false);
  fail = "lockem unlock";
  await click("unlockNow");
  await click("save");
  assert.match(diskList, /app.one/);
  assert(get("#forgetWarning").hidden, "no override for an unknown bridge error");
  unlockOutput = "FAILED unlock: app.one\nunlocked: app.ime\nFAILED unlock: app.two\n";
  await click("unlockNow");
  assert(!get("#forgetWarning").hidden && get("#saveBtn").disabled);
  assert.match(get("#forgetMessage").textContent, /app\.one/);
  assert.doesNotMatch(get("#forgetMessage").textContent, /app\.two/);
  await click("save");
  assert.equal(diskList, "app.ime\napp.one\napp.two\n");
  get("#acceptForget").checked = true;
  select("app.ime", false);
  assert(!get("#acceptForget").checked);
  get("#acceptForget").checked = true;
  await click("save");
  assert.equal(diskList, "app.ime\napp.one\napp.two\n", "cannot drop unrelated apps while locked");
  select("app.ime");
  get("#acceptForget").checked = true;
  change({ id: "acceptForget" });
  assert(!get("#saveBtn").disabled);
  await click("save");
  assert.deepEqual(diskList.trim().split("\n").sort(), ["app.ime", "app.two"]);
  assert(get("#forgetWarning").hidden);
  assert.match(get("#toast").textContent, /Unlock now/);

  // Other saved packages may be automatically excluded after a change of defaults.
  diskList = "app.home\napp.ime\napp.two\n";
  await click("refreshApps");
  unlockOutput = "unlocked: app.home\nunlocked: app.ime\nFAILED unlock: app.two\n";
  await click("unlockNow");
  select("app.two", false);
  get("#acceptForget").checked = true;
  await click("save");
  assert.equal(diskList, "app.ime\n", "a restored launcher must not prevent removing the failed app");

  unlockOutput = "FAILED unlock: app.ime\n";
  await click("unlockNow");
  select("app.ime", false);
  get("#acceptForget").checked = true;
  lockMarker = "locked"; // A new lock with no partial CLI recovery.
  await click("save");
  assert.equal(diskList, "app.ime\n");
  fail = null;
  lockMarker = null;
  unlockOutput = "unlocked: app.ime\nlockem: unlock complete\n";
  await click("unlockNow");
  assert(get("#forgetWarning").hidden && !get("#acceptForget").checked);
  await click("save");
  assert.equal(diskList.trim(), "");

  const profile = (dump) => run("hasPrivateSpace(" + JSON.stringify(dump) + ")");
  const privateType = "android.os.usertype.profile.PRIVATE";
  const users =
    "Users:\n  UserInfo{0:Owner:c13} serialNo=0 isPrimary=true\n    Type: android.os.usertype.full.SYSTEM\n";
  const tail = "\nDevice properties:\n  Max users: 5\nUser types:\n    Type: " + privateType;
  assert(
    profile(
      users + "  UserInfo{11:Личное пространство:1} parentId=0\n    Type: " + privateType + "   " + tail,
    ),
  );
  assert(
    !profile(
      users +
        "  UserInfo{11:Private Work:1} parentId=0\n    Type: android.os.usertype.profile.MANAGED" +
        tail,
    ),
  );
  assert(!profile(users + "  UserInfo{10:A:1} parentId=0\n  UserInfo{11:B:1}\n    Type: " + privateType));
  assert(!profile("  UserInfo{10:A:1} parentId=0\n    Type: " + privateType));
  assert(!profile(users + "  UserInfo{10:A:1} parentId=0\nUser types:\n    Type: " + privateType));
  for (const parent of ["Parent: 0", "Profile group: 0", "profileGroupId: 0", "parent=0"]) {
    assert(profile(users + "  UserInfo{12:X:1} type=" + privateType + " running\r\n    " + parent + tail));
  }
  assert(!commands.some((s) => s.includes("pm list packages") && s.includes("|")));
  console.log(
    "PASS: WebUI live strips, layouts, reminders, drafts, protected apps, validation, profiles and master switch",
  );
}
main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
