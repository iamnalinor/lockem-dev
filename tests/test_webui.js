"use strict";

// Run the actual WebUI with an in-memory ksu bridge, no npm dependencies.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const path = require("node:path");
const source = fs.readFileSync(path.join(__dirname, "../webroot/app.js"), "utf8");

function element() {
  return {
    children: [], events: {}, dataset: {}, style: {}, value: "", textContent: "",
    focus() {}, scrollTo() {},
    setAttribute(key, value) { this[key] = value; },
    addEventListener(key, callback) { this.events[key] = callback; },
    appendChild(child) { this.children.push(child); },
    querySelectorAll() { return []; },
  };
}

const elements = new Map();
function get(id) {
  if (!elements.has(id)) elements.set(id, element());
  return elements.get(id);
}

let fail = null;
let paused = "boot_escape";
let due = false;
let retryAt = 0;
let matchedWithHelp = false;
let practiceResult = "matched";
let diskConfig = "lock_pattern=click:KEY_POWER\nunlock_pattern=hold:KEY_VOLUMEUP\nautolock_timeout_min=9999\n";
let lastAction = "";
let checkPolls = 0;
let polls = 0;
let respond = false;
let request = "";
let diskList = "app.hidden\n# skip\n";
const writes = [];
const commands = [];
const context = vm.createContext({
  document: { ...element(), querySelector: get, createElement: element },
  window: element(), TextEncoder, btoa, clearTimeout() {}, setTimeout(fn) { fn(); },
  confirm() { throw new Error("unsupported"); },
  ksu: {
    exec(cmd, options, cb) {
      commands.push(cmd);
      let errno = fail && cmd.includes(fail) ? 1 : 0;
      let output = "";
      if (cmd.startsWith("pgrep")) output = "up";
      if (cmd.startsWith("cat ") && cmd.includes("/paused")) {
        if (paused) output = paused === "legacy" ? "" : "reason=" + paused + "\n";
        else errno = 1;
      }
      if (cmd.startsWith("cat ") && cmd.includes("/reminders")) {
        output = "reminder_due=" + (due ? 1 : 0) + "\nretry_at=" + retryAt + "\n";
      }
      if (cmd.includes("/reload") && cmd.includes("/paused") && !errno) paused = false;
      if (cmd.startsWith("cat ")) {
        if (cmd.includes("packages.list")) output = diskList;
        if (cmd.includes("/config")) output = diskConfig;
        if (cmd.includes("record_result")) {
          polls++;
          const response = request.split("\n")[0] + "\nstatus=";
          if (lastAction.startsWith("verify_")) {
            if (practiceResult === "mismatch") matchedWithHelp = true;
            if (!checkPolls++) output = response + "listening\n";
            else output = response + practiceResult + "\ncomplete=1\ninterval_days=" + (matchedWithHelp ? 8 : 26) + "\n";
          } else if (lastAction === "hint" || lastAction === "defer") {
            if (lastAction === "hint") matchedWithHelp = true;
            output = response + "ok\n";
          } else if (respond) output = response + "ok\nlock_pattern=hold:KEY_POWER\n";
        }
      }
      if (cmd.includes("list packages -3")) output = ["app.one", "app.two", "app.home", "app.home2",
        "app.ime", "app.dialer", "app.fallback", "com.android.settings", "app.vpn"].map(n => "package:" + n).join("\n");
      if (cmd.includes("get-role-holders --user 0 android.app.role.HOME")) output = "app.home, app.home2";
      if (cmd.includes("get-role-holders --user 0 android.app.role.DIALER")) output = "app.dialer";
      if (cmd.includes("settings --user 0 get secure default_input_method")) output = "app.ime/.Keyboard";
      if (cmd.includes("cmd telecom get-default-dialer")) output = "app.fallback";
      if (cmd.includes("resolve-activity --brief --user 0")) output = "priority=0\napp.home/.Launcher";
      if (cmd.includes("list packages -s")) output = "package:sys.app\n";
      if (cmd.startsWith("echo ")) {
        const content = Buffer.from(cmd.split(" ")[1], "base64").toString();
        assert.match(cmd, /\.ui\.tmp/);
        if (cmd.includes("request")) {
          request = content;
          lastAction = content.match(/^action=(.+)$/m)[1];
          checkPolls = 0;
        } else if (cmd.includes("/paused")) {
          if (!errno) paused = content.trim().split("=")[1];
        } else {
          if (!errno && cmd.includes("/config")) diskConfig = content;
          writes.push(content);
        }
      }
      context.window[cb](errno, output, "");
    },
  },
});
const run = (s) => vm.runInContext(s, context);
run(source);

async function main() {
  await run("init()");
  assert.equal(get("#boot-notice").hidden, false);
  assert.equal(get("#locking").checked, false);
  assert.equal(get("#opt_combo_reminders").checked, true); // upgraded configs
  assert.equal(Number(get("#autolock_timeout_min").value), 1440);
  assert.equal(get("#dbg-lock").disabled, true);
  assert.equal(get("#daemon").textContent, "daemon: running");
  const toggle = async (on) => {
    get("#locking").checked = on;
    await get("#locking").events.change();
  };
  await toggle(true);
  assert.equal(paused, false);
  assert.equal(get("#boot-notice").hidden, true);
  assert.equal(get("#dbg-lock").disabled, false);
  await toggle(false);
  assert.equal(paused, "manual");
  await run("refreshDaemon()");
  assert.equal(get("#boot-notice").hidden, true);
  assert.equal(get("#locking").checked, false);
  assert.equal(get("#dbg-lock").disabled, true);
  assert.equal(get("#daemon").textContent, "daemon: running");
  assert.notEqual(get("#dbg-unlock").disabled, true);
  fail = "/reload";
  await toggle(true);
  assert.equal(get("#locking").checked, false);
  fail = null;
  paused = "legacy";
  await run("refreshDaemon()");
  assert.equal(get("#boot-notice").hidden, false);
  run("daemonUp = false");
  await toggle(true);
  assert.match(commands.at(-1), /^timeout 10 .*\/lockemd' --notifications 'boot'$/);
  await run("refreshDaemon()");

  const row = (name) => run('pkgRow(state.pkgs.find(p => p.name === "' + name + '"))').children[0];
  const check = (cb, checked = true) => { cb.checked = checked; cb.events.change(); };
  for (const name of ["app.home", "app.home2", "app.ime", "app.dialer", "com.android.settings"]) {
    assert.equal(row(name).disabled, true, name);
    check(row(name));
    assert(!run("draftSelected.has(" + JSON.stringify(name) + ")"));
  }
  assert(!row("app.vpn").disabled);
  const pkgSource = fs.readFileSync(path.join(__dirname, "../src/pkgname.c"), "utf8");
  const blocklist = pkgSource.match(/BLOCKLIST\[\]\s*=\s*\{([^}]+)\}/)[1].match(/"[^"]+"/g).map(s => JSON.parse(s));
  assert.deepEqual(Array.from(run("BLOCKLIST")).sort(), blocklist.sort());
  fail = "get-role-holders";
  diskList = "app.two\n";
  await get("#refresh-pkgs").events.click();
  assert(row("app.home").disabled && row("app.fallback").disabled);
  assert(row("app.two").checked && !run("draftSelected.has('app.hidden')"));
  fail = null;
  diskList = "app.hidden\napp.ime\n";
  await get("#refresh-pkgs").events.click();
  const prior = run("pkgRow(state.pkgs.find(p => p.name === 'app.ime'))");
  assert(prior.children[0].disabled && prior.children[0].checked);
  prior.children.at(-1).events.click();
  assert(!run("draftSelected.has('app.ime')"));
  check(row("app.one"));
  await get("#refresh-pkgs").events.click();
  assert(row("app.one").checked);
  assert(!row("app.ime").checked);
  check(row("app.hidden"), false);
  assert.equal(get("#unsaved").hidden, false);
  await run("showSystem = true; loadPackages()");
  assert.equal(row("app.one").checked, true);
  assert.equal(run("draftSelected.has('app.hidden')"), false);
  const sys = row("sys.app");
  check(sys);
  assert.equal(sys.checked, false);
  context.confirm = () => true;
  check(sys);
  await run("showSystem = false; loadPackages()");
  assert.equal(row("sys.app").checked, true);
  assert.equal(run("state.pkgs.find(p => p.name==='sys.app').system"), true);

  for (const error of ["packages.list", "list packages -3", "list packages -s"]) {
    fail = error;
    await run("showSystem = true; loadPackages()");
    assert.match(get("#pkglist").textContent, /Refresh/);
    assert.equal(get("#save").disabled, true);
    await run("save()");
    assert.equal(writes.length, 0);
  }
  fail = null;
  await run("loadPackages()");
  assert.equal(row("app.one").checked, true);
  assert.equal(row("sys.app").checked, true);

  await run("state.unlock = state.lock; save()");
  assert.match(get("#toast").textContent, /different/);
  await run("loadConfig()");
  for (const id of ["#lock_cmd", "#unlock_cmd"]) {
    get(id).value = "Я".repeat(256);
    await run("save()");
    assert.match(get("#toast").textContent, /511/);
    get(id).value = "";
  }
  await run("const old = draftSelected; draftSelected = new Set(Array.from({length:257},(_,i)=>String(i))); save()");
  assert.match(get("#toast").textContent, /256/);
  run("draftSelected=old");
  assert.equal(writes.length, 0);

  await run("record('lock')");
  assert.equal(polls, 22);
  assert.match(request, /action=cancel/);
  assert.equal(run("recording"), false);
  respond = true;
  await run("record('lock')");
  assert.equal(run("recipeToString(state.lock)"), "hold:KEY_POWER");
  assert.equal(writes.length, 0);

  paused = "boot_escape";
  await run("refreshDaemon()");
  get("#lock_cmd").value = "Я".repeat(255) + "!";
  fail = "/reload";
  await run("save()");
  assert.match(get("#toast").textContent, /failed to signal/);
  assert.equal(get("#unsaved").hidden, false);
  assert.equal(paused, "boot_escape");
  fail = null;
  await run("save()");
  assert.match(writes[2], /lock_pattern=hold:KEY_POWER/);
  assert.match(writes[2], /^lock_saved_at=\d+$/m);
  assert.doesNotMatch(writes[2], /^unlock_saved_at=/m);
  assert.equal(writes[2].match(/^lock_saved_at=(.+)$/m)[1], writes[0].match(/^lock_saved_at=(.+)$/m)[1]);
  assert.equal(writes[3], "app.one\nsys.app\n");
  assert.equal(get("#unsaved").hidden, true);
  assert.equal(paused, "boot_escape");
  assert.equal(get("#locking").checked, false);
  assert.equal(get("#boot-notice").hidden, false);
  assert.match(get("#save-note").textContent, /stays off/i);
  await toggle(true);
  await toggle(false);
  check(get("#opt_vibrate"));
  const beforeSave = commands.length;
  await run("save()");
  assert.match(diskConfig, /^opt_vibrate=1$/m);
  assert.match(commands.at(-1), /ctl\/reload/);
  assert(!commands.slice(beforeSave).some(s => s.includes("/paused")));
  assert.equal(paused, "manual");
  assert.equal(get("#locking").checked, false);
  assert.equal(get("#boot-notice").hidden, true);
  await toggle(true);

  // Snoozed check-ins do not take over Settings until the retry is due.
  due = true;
  run("const realNow = Date.now; Date.now = () => 1000");
  await run("refreshDaemon()");
  assert.equal(run("checkin"), null);
  run("Date.now = realNow");
  retryAt = Math.floor(Date.now() / 1000) + 86400;
  await run("refreshDaemon()");
  assert.equal(run("checkin"), null);
  assert.equal(get("#settings").hidden, false);
  retryAt -= 86400;
  await run("refreshDaemon()");
  const click = (id) => get("#" + id).events.click();
  assert.equal(get("#checkin").hidden, false);
  assert.equal(get("#settings").hidden, true);
  assert.equal(get("#check-recipe").hidden, true);
  assert.equal(get("#check-step").textContent, "Step 1 of 2");
  await click("check-start");
  assert.equal(lastAction, "verify_lock");
  const writeIndex = commands.findLastIndex(s => s.includes("/ctl/request.ui.tmp"));
  assert.match(commands[writeIndex - 1], /^mkdir -p .*\/ctl'/);
  const session = request.match(/^session=(.+)$/m)[1];
  assert.equal(get("#check-step").textContent, "Step 2 of 2");
  assert.equal(get("#checkin").dataset.state, "matched");
  await click("check-start");
  assert.equal(lastAction, "verify_unlock");
  assert.equal(request.match(/^session=(.+)$/m)[1], session);
  assert.equal(get("#checkin").dataset.step, "done");
  assert.match(get("#check-feedback").textContent, /21–30/);
  await click("check-start");
  assert.equal(get("#settings").hidden, false);
  assert.equal(get("#checkin").hidden, true);

  await click("practice");
  for (const status of ["empty", "cancelled", "mismatch"]) {
    practiceResult = status;
    await click("check-start");
    assert.equal(get("#checkin").dataset.step, "lock");
    assert.equal(get("#check-recipe").hidden, true);
  }
  assert.match(get("#check-feedback").textContent, /didn’t match/);
  practiceResult = "matched";
  matchedWithHelp = false;
  await run('state.lock = parseRecipe("click:KEY_VOLUMEDOWN"); markDirty()');
  await click("check-hint");
  assert.equal(lastAction, "hint");
  assert(matchedWithHelp);
  assert.equal(get("#check-recipe").hidden, false);
  assert.equal(get("#check-recipe").children[0].textContent, "Power hold"); // saved, not the draft
  await click("check-start");
  assert.equal(get("#check-recipe").hidden, true);
  await click("check-start");
  assert.match(get("#check-feedback").textContent, /7–10/);
  await click("check-start");
  await run("practice(true)");
  await click("check-later");
  assert.equal(lastAction, "defer");
  assert.equal(get("#opt_combo_reminders").checked, true);
  assert.equal(get("#checkin").hidden, true);

  await toggle(false);
  await click("practice");
  const savedConfig = diskConfig;
  const previous = writes.length;
  get("#lock_cmd").value = "draft";
  await click("check-disable");
  assert.equal(writes.length, previous + 1);
  assert.equal(diskConfig, savedConfig.replace("opt_combo_reminders=1\n", "") + "opt_combo_reminders=0\n");
  assert.equal(get("#opt_combo_reminders").checked, false);
  assert.equal(get("#checkin").hidden, true);
  assert.equal(get("#lock_cmd").value, "draft");
  assert.equal(run("recipeToString(state.lock)"), "click:KEY_VOLUMEDOWN");
  assert.equal(get("#unsaved").hidden, false);
  assert.equal(paused, "manual");
  assert.match(commands.at(-1), /ctl\/reload/);
  await toggle(true);

  for (const kind of ["lock", "unlock"]) {
    diskConfig = savedConfig.replace(new RegExp("^" + kind + "_pattern=.*$", "m"), kind + "_pattern=");
    await run("loadConfig()");
    run("dismissed = false; updateSaveBar()");
    assert.equal(get("#practice").disabled, true);
    retryAt = 0;
    await run("refreshDaemon()");
    assert.equal(run("checkin"), null);
    await click("practice");
    assert.equal(run("checkin"), null);
  }
  diskConfig = savedConfig;
  await run("loadConfig()");
  run("updateSaveBar()");
  assert.equal(get("#practice").disabled, false);
  await run("refreshDaemon()");
  assert.equal(get("#checkin").hidden, false);
  fail = "mkdir -p ";
  const beforeRequest = request;
  await click("check-start");
  assert.equal(request, beforeRequest);
  assert.equal(run("recording"), false);
  assert.equal(get("#checkin").dataset.state, "retry");
  fail = null;
  await click("check-later");

  fail = "lockem ";
  await run("debugUnlock()");
  assert.match(get("#toast").textContent, /incomplete/);
  await run("debugLock()");
  assert.match(get("#toast").textContent, /Couldn/);

  const profile = (dump) => run("hasPrivateSpace(" + JSON.stringify(dump) + ")");
  const privateType = "android.os.usertype.profile.PRIVATE";
  const users = "Users:\n  UserInfo{0:Owner:c13} serialNo=0 isPrimary=true\n    Type: android.os.usertype.full.SYSTEM\n";
  const tail = "\nDevice properties:\n  Max users: 5\nUser types:\n    Type: " + privateType;
  assert(profile(users + "  UserInfo{11:Личное пространство:1} parentId=0\n    Type: " + privateType + "   " + tail));
  assert(!profile(users + "  UserInfo{11:Private Work:1} parentId=0\n    Type: android.os.usertype.profile.MANAGED" + tail));
  assert(!profile(users + "  UserInfo{10:A:1} parentId=0\n  UserInfo{11:B:1}\n    Type: " + privateType));
  assert(!profile("  UserInfo{10:A:1} parentId=0\n    Type: " + privateType));
  assert(!profile(users + "  UserInfo{10:A:1} parentId=0\nUser types:\n    Type: " + privateType));
  for (const parent of ["Parent: 0", "Profile group: 0", "profileGroupId: 0", "parent=0"]) {
    assert(profile(users + "  UserInfo{12:X:1} type=" + privateType + " running\r\n    " + parent + tail));
  }
  assert(!commands.some((s) => s.includes("pm list packages") && s.includes("|")));
  run("HAS_BRIDGE = false");
  fail = "/config";
  await run("loadConfig()");
  assert(get("#config-error").hidden);
  console.log("PASS: WebUI drafts, recording, validation, profiles, master toggle, practice and reminders");
}
main().catch((e) => { console.error(e); process.exitCode = 1; });
