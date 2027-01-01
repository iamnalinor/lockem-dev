// See docs/TESTING.md for the temporary Playwright install and CHROME_BIN override.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createServer } from "node:http";
import { createRequire } from "node:module";
import { once } from "node:events";

const { chromium } = createRequire(import.meta.url)("playwright-core");
const files = readFileSync(new URL("../webroot.list", import.meta.url), "utf8").trim().split(/\s+/);
const assets = new Map(
  files.map((file) => [
    "/" + file,
    readFileSync(new URL("../webroot/" + file, import.meta.url)),
  ]),
);
const server = createServer(({ url }, res) => {
  if (assets.has(url)) {
    const mime = url.endsWith(".js")
      ? "text/javascript"
      : url.endsWith(".css")
        ? "text/css"
        : url.endsWith(".svg")
          ? "image/svg+xml"
          : "text/html";
    res.writeHead(200, { "Content-Type": mime + "; charset=utf-8" }).end(assets.get(url));
  } else if (url === "/favicon.ico" || url.startsWith("/icons/")) {
    res.writeHead(204).end(); // exercise the letter fallback
  } else res.writeHead(404).end();
});

// Only mock the root bridge. Keep requests pending until the browser has actually
// painted a live press, independent of polling frequency or runner load.
function mockBridge() {
  const files = {
    config: "lock_pattern=click:KEY_POWER\nunlock_pattern=hold:KEY_VOLUMEUP\n",
    paused: "reason=boot_escape\n",
    "packages.list": "",
    reminders: "reminder_due=0\n",
  };
  const apps = Array.from({ length: 10 }, (_, i) => "org.example.app" + i);
  const state = (window.mock = { files, requests: [], release: false, reloads: 0 });
  let job;
  function poll() {
    const { id, action } = job;
    const header = "id=" + id + "\nstatus=";
    if (action === "hint") return header + "ok\n";
    const record = action === "record_lock";
    const unlock = action === "verify_unlock";
    const key = record ? "KEY_VOLUMEDOWN" : unlock ? "KEY_VOLUMEUP" : "KEY_POWER";
    const press = "0:" + key + ":1";
    if (record && !state.release)
      return header + "listening\n__live__\nid=" + id + "\r\n" + press + "\r\n";
    const result = record
      ? "ok\nlock_pattern=hold:KEY_VOLUMEDOWN"
      : "matched\ninterval_days=8\ncomplete=" + Number(unlock);
    return header + result + "\nevents=" + press + "," + (record || unlock ? 730 : 120) + ":" + key + ":0\n";
  }
  window.ksu = {
    exec(cmd, _, cb) {
      let out = "", errno = 0;
      if (cmd.startsWith("pgrep ")) out = "up";
      else if (cmd === "lockem unlock" && state.broken) {
        errno = 1;
        out = "FAILED unlock: org.example.app9\n";
      }
      else if (cmd.startsWith("getprop ")) out = "Google";
      else if (cmd.startsWith("lockem log")) out = "lockemd starting\nopened 1 input device";
      else if (cmd.includes("list packages -3")) out = apps.map((p) => "package:" + p).join("\n");
      else if (cmd.startsWith("[ -f ")) out = "yes";
      else if (cmd.includes("com.lockem.LabelDump"))
        out = apps.map((p, i) => p + "\t" + (i === 9 ? "Calendar" : "App " + i)).join("\n");
      else if (cmd.startsWith("cat ")) {
        const name = cmd.split("'")[1].split("/").pop();
        if (name === "record_result") out = poll();
        else if (Object.hasOwn(files, name)) out = files[name];
        else errno = 1;
      } else if (cmd.startsWith("echo ")) {
        const name = cmd.split("'").at(-2).split("/").pop();
        const value = atob(cmd.split(" ")[1]);
        if (name === "request") {
          job = Object.fromEntries(value.trim().split("\n").map((line) => line.split("=")));
          state.requests.push(job);
        } else files[name] = value;
      } else if (cmd.includes("/ctl/reload")) {
        state.reloads++;
        if (cmd.includes("/paused")) delete files.paused;
      }
      queueMicrotask(() => window[cb](errno, out, ""));
    },
  };
}

async function exercise(page) {
  const el = (selector) => page.locator(selector);
  const button = (name) => page.getByRole("button", { name, exact: true });
  const master = el("#master");
  await el("#noteBoot").waitFor();
  assert.equal(await el("#daemon").innerText(), "Daemon running");
  assert.equal(await master.isChecked(), false);
  await master.check();
  await el("#noteBoot").waitFor({ state: "hidden" });
  await master.uncheck();
  assert.equal(await page.evaluate(() => mock.files.paused), "reason=manual\n");
  assert.equal(await el("#noteBoot").isVisible(), false);
  await master.check();
  assert.equal(await page.evaluate(() => mock.files.paused), undefined);

  await el("#search").fill("calendar");
  assert.equal(await el("[data-app]").count(), 1);
  await el("#search").clear();
  await button("Show 3 more").click();
  assert.equal(await el("[data-app]").count(), 10);
  await page.getByRole("checkbox", { name: "Calendar" }).check();

  const lock = el('[data-combo="lock"]');
  await lock.getByRole("button", { name: "Record combo" }).click();
  await lock.locator('[data-mode="live"] .down.pressed .mark').waitFor();
  await page.evaluate(() => { mock.release = true; });
  await lock.locator('.settle[data-mode="idle"] .down .mark').waitFor();
  assert.match(await lock.locator('[data-role="status"]').innerText(), /Draft/);
  assert.match(await lock.locator(".tokens").textContent(), /Vol−hold/);
  assert.match(await page.evaluate(() => mock.files.config), /lock_pattern=click:KEY_POWER/);

  await button("Practice combos").click();
  assert.equal(await el("#ckCount").innerText(), "1 of 2");
  await button("Forgot? Show combo").click();
  await el("#ckRecipe").waitFor();
  assert.equal(await el("#ckCadence").innerText(), "Finish this check-in and the next reminder comes in 7 to 10 days.");
  assert.match(await el("#ckTokens").textContent(), /Powerclick/); // saved, not the draft
  await button("Start").click();
  await button("Continue to unlock combo").click();
  await button("Finish").waitFor();
  assert.equal(await el("#ckCount").innerText(), "2 of 2");
  await button("Finish").click();
  await el("#ckDone").waitFor();
  assert.equal(await el("#ckTitle").innerText(), "Both combos work");
  assert.match(await el("#nextWhy").innerText(), /looked/);
  const requests = await page.evaluate(() => mock.requests);
  assert.deepEqual(requests.map((r) => r.action), ["record_lock", "hint", "verify_lock", "verify_unlock"]);
  assert.ok(requests[2].session && requests[2].session === requests[3].session);
  await button("Done").click();
  await el("#saveBar").waitFor();
  assert.match(await el("#log").innerText(), /opened 1 input device/);

  for (const [width, height] of [[360, 800], [390, 844], [412, 915]]) {
    await page.setViewportSize({ width, height });
    for (const colorScheme of ["light", "dark"]) {
      await page.emulateMedia({ colorScheme });
      for (const layout of ["power-top", "vol-top", "split"]) {
        const pick = el('.picks [data-layout="' + layout + '"]');
        await pick.click();
        assert.equal(await pick.getAttribute("aria-pressed"), "true");
        assert.equal(await el("#app").getAttribute("data-chassis"), layout);
        const metrics = await page.evaluate(() => {
          const root = document.documentElement;
          window.scrollTo(0, root.scrollHeight);
          const log = document.querySelector("#log").getBoundingClientRect();
          const bar = document.querySelector("#saveBar").getBoundingClientRect();
          return { theme: getComputedStyle(root).colorScheme, overflow: root.scrollWidth - innerWidth,
            clear: log.top >= 0 && log.height > 0 && log.bottom <= bar.top && bar.height > 0 && bar.bottom <= innerHeight };
        });
        const info = JSON.stringify({ width, height, colorScheme, layout, metrics });
        assert.equal(metrics.theme, colorScheme, info);
        assert.ok(metrics.overflow <= 0 && metrics.clear, info);
      }
    }
  }

  const before = await page.evaluate(() => mock.reloads);
  assert(await el("#roleWarning").isVisible());
  assert(await button("Save & apply").isDisabled());
  assert.equal(await page.evaluate(() => mock.files["packages.list"]), "");
  await el("#acceptRoles").check();
  await button("Save & apply").click();
  await el("#saveBar").waitFor({ state: "hidden" });
  const saved = await page.evaluate(() => mock);
  assert.equal(saved.reloads, before + 1);
  assert.match(saved.files.config, /^lock_pattern=hold:KEY_VOLUMEDOWN$/m);
  assert.equal(saved.files["packages.list"], "org.example.app9\n");
  assert.equal(await el("#toast").innerText(), "Saved and reload requested.");

  await page.evaluate(() => { mock.broken = true; });
  await button("Unlock now").click();
  const calendar = el('[data-app="org.example.app9"]');
  assert.match(await calendar.locator("..").innerText(), /Unlock failed/);
  await calendar.uncheck();
  assert(await button("Save & apply").isDisabled());
  assert.match(await el("#forgetMessage").innerText(), /org\.example\.app9/);
  await el("#acceptForget").check();
  await button("Save & apply").click();
  await el("#saveBar").waitFor({ state: "hidden" });
  assert.equal(await page.evaluate(() => mock.files["packages.list"].trim()), "");
  assert.match(await el("#toast").innerText(), /Unlock now/);
}

const errors = [];
let browser;
try {
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  browser = await chromium.launch(process.env.CHROME_BIN ? { executablePath: process.env.CHROME_BIN } : { channel: "chrome" });
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
  page.setDefaultTimeout(5000);
  page.on("console", (msg) => { if (msg.type() === "error") errors.push(msg.text()); });
  page.on("pageerror", (error) => errors.push(error.message));
  await page.addInitScript(mockBridge);
  await page.goto("http://127.0.0.1:" + server.address().port + "/index.html");
  await exercise(page);
  await page.reload();
  await page.locator("#noteBoot").waitFor();
  await page.evaluate(() => {
    delete mock.files.paused;
    mock.files.reminders = "reminder_due=1\ndue_at=" + (Math.floor(Date.now() / 1000) + 86400) + "\n";
    document.dispatchEvent(new Event("visibilitychange"));
  });
  await page.getByRole("button", { name: "Not now" }).click();
  await page.locator("#settings").waitFor();
  assert.equal(await page.evaluate(() => mock.requests.at(-1).action), "defer");
  await page.close();
  assert.deepEqual(errors, []);
  console.log("PASS: Chromium WebUI interactions and 18 layout checks");
} finally {
  if (errors.length) console.error(errors);
  await browser?.close();
  server.close();
}
