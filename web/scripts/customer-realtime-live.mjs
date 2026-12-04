import { readFile } from "node:fs/promises";
import assert from "node:assert/strict";
import { chromium } from "@playwright/test";

const [, , config, origin] = process.argv;
const [, email, password, booking, intent] = (await readFile(config, "utf8")).split(/\r?\n/);
const browser = await chromium.launch({channel:"chrome"});
try {
  const context = await browser.newContext({baseURL:origin, ignoreHTTPSErrors:true});
  const csrf = await context.request.get("/api/v1/web/auth/csrf");
  assert.equal(csrf.status(), 200);
  const policy = await csrf.json();
  const token = (await context.cookies()).find(c => c.name === policy.cookieName);
  assert.ok(token);
  const login = await context.request.post("/api/v1/web/auth/login", {data:{email,password},
    headers:{[policy.headerName]:decodeURIComponent(token.value)}});
  assert.equal(login.status(), 204);
  const page = await context.newPage();
  const stream = page.waitForResponse(r => r.url() === origin + "/api/v1/realtime/customer/stream");
  const snapshot = page.waitForResponse(r => r.url().endsWith("/active-v2/snapshot"));
  const writes = [];
  page.on("request", r => { if (r.method() === "POST" && /\/api\/v1\/(bookings|payment-intents)/.test(r.url())) writes.push(r.method()); });
  await page.goto("/moje-jazdy/" + booking, {waitUntil:"domcontentloaded"});
  const [bootstrap, connection] = await Promise.all([snapshot, stream]);
  assert.equal(connection.status(), 200);
  assert.equal(connection.headers()["content-type"].split(";")[0], "text/event-stream");
  const body = await bootstrap.json();
  assert.ok(body.value.paymentIntents.some(i => i.intentId === intent));
  assert.equal(await connection.request().headerValue("last-event-id"), body.watermark);
  await page.getByText("Objednávka prijatá; vodič zatiaľ nepriradený", {exact:true}).first().waitFor();
  const proof = page.waitForResponse(r => r.url().includes("/active-v2/events/") && r.status() === 200);
  process.stdout.write("READY\n");
  assert.ok(await (await proof).request().headerValue("x-realtime-cursor"));
  await page.getByText("Objednávka zrušená", {exact:true}).first().waitFor();
  assert.equal(writes.length, 0);
  await context.close();
} finally { await browser.close(); }
