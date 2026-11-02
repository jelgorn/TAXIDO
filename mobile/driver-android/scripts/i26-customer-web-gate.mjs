import { createRequire } from "node:module";
import { readFileSync } from "node:fs";
import { spawnSync } from "node:child_process";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import assert from "node:assert/strict";

// Test peer only: real Next UI reads the very same booking uploaded by Android instrumentation.
const require = createRequire(resolve(fileURLToPath(new URL("../../../web/package.json", import.meta.url))));
const { chromium } = require("@playwright/test");
const [fixturePath, serial = "emulator-5554", origin = "http://127.0.0.1:3001"] = process.argv.slice(2);
const url = new URL(origin);
assert.equal(url.hostname, "127.0.0.1");
const fixture = JSON.parse(readFileSync(fixturePath, "utf8"));
assert.ok(fixture.customerEmail.endsWith("@example.test"));
const pause = ms => new Promise(r => setTimeout(r, ms));
function adb(...args) {
  const result = spawnSync("adb", ["-s", serial, "shell", "run-as", "eu.taxido.mobile.debug", ...args], { encoding: "utf8", windowsHide: true });
  return result.status === 0 ? result.stdout.trim() : "";
}
async function checkpoint(stage) {
  const deadline = Date.now() + 120000;
  while (Date.now() < deadline) {
    try {
      const value = JSON.parse(adb("cat", "no_backup/i26-web-stage.json"));
      if (value.stage === stage) return value.bookingId;
    } catch { /* Instrumentation has not published its checkpoint yet. */ }
    await pause(250);
  }
  throw new Error("Android checkpoint deadline");
}
function resume(stage) { adb("touch", "no_backup/i26-web-continue-" + stage); }
const browser = await chromium.launch({ channel: "chrome", headless: true });
let stage = "before";
try {
  const context = await browser.newContext({ baseURL: origin });
  const page = await context.newPage();
  const booking = await checkpoint(stage);
  await page.goto(origin + "/prihlasenie");
  await page.getByLabel("Emailová adresa", { exact: true }).fill(fixture.customerEmail);
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill(fixture.password);
  await page.locator(".auth-submit").click();
  await page.waitForURL(/ucet$/);
  await page.goto(origin + "/moje-jazdy/" + booking);
  await page.getByRole("button", { name: "Sledovať vodiča", exact: true }).click();
  await page.getByText("Aktuálna poloha vodiča nie je dostupná.", { exact: true }).waitFor();
  const locationPath = "/api/v1/bookings/" + booking + "/driver-location";
  assert.equal((await page.request.get(locationPath)).status(), 204);
  resume(stage);
  stage = "first"; assert.equal(await checkpoint(stage), booking);
  await page.getByRole("heading", { name: "Posledná overená poloha vodiča", exact: true }).waitFor({ timeout: 40000 });
  const first = await page.locator('[aria-label="Sledovanie vodiča"] time').getAttribute("datetime");
  assert.ok(first);
  await page.getByText("Presnosť: 5 m", { exact: true }).waitFor();
  assert.equal((await page.request.get(locationPath)).status(), 200);
  resume(stage);
  stage = "second"; assert.equal(await checkpoint(stage), booking);
  const deadline = Date.now() + 40000;
  let second;
  while (Date.now() < deadline) {
    second = await page.locator('[aria-label="Sledovanie vodiča"] time').getAttribute("datetime").catch(() => null);
    if (second && second !== first) break;
    await pause(250);
  }
  assert.ok(second && second !== first);
  assert.equal((await page.request.get(locationPath)).status(), 200);
  resume(stage);
  stage = "stopped"; assert.equal(await checkpoint(stage), booking);
  await pause(46000); // Real server freshness, not a virtual browser clock or synthetic expiry.
  assert.equal((await page.request.get(locationPath)).status(), 204);
  await page.getByRole("heading", { name: "Posledná overená poloha vodiča", exact: true }).waitFor({ state: "hidden", timeout: 20000 });
  resume(stage);
  stage = "completed"; assert.equal(await checkpoint(stage), booking);
  assert.equal((await page.request.get(locationPath)).status(), 409);
  await page.getByRole("heading", { name: "Posledná overená poloha vodiča", exact: true }).waitFor({ state: "hidden", timeout: 20000 });
  await page.getByText("Automatické obnovovanie je ukončené.", { exact: true }).waitFor({ timeout: 20000 });
  assert.equal(await page.getByRole("button", { name: "Sledovať vodiča", exact: true }).count(), 0);
  resume(stage);
  console.log(JSON.stringify({ result: "PASS", sameBooking: true, before: 204, first: 200, newerSample: 200, stoppedExpired: 204, expiryGpsErased: true, completed: 409, terminalGpsErased: true, screenshots: false }));
} catch {
  console.error("I26 customer web peer failed at " + stage + " (payloads redacted)");
  process.exitCode = 1;
} finally { await browser.close(); }
