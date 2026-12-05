import { readFile } from "node:fs/promises";
import assert from "node:assert/strict";
import { chromium } from "@playwright/test";

const [, , config, origin] = process.argv;
const [backend, email, password, booking, intent, driverAccess] = (await readFile(config, "utf8")).split(/\r?\n/);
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
  const reads = {stream:0, snapshot:0, proof:0, detail:0, assignment:0, gps:0};
  page.on("request", r => {
    if (r.method() !== "GET") return;
    const path = new URL(r.url()).pathname;
    if (path.endsWith("/customer/stream")) reads.stream++;
    else if (path.endsWith("/active-v2/snapshot")) reads.snapshot++;
    else if (path.includes("/active-v2/events/")) reads.proof++;
    else if (path.endsWith("/driver-location")) reads.gps++;
    else if (path.endsWith("/assignment")) reads.assignment++;
    else if (path.endsWith("/bookings/" + booking)) reads.detail++;
  });
  page.on("request", r => { if (r.method() === "POST" && /\/api\/v1\/(bookings|payment-intents)/.test(r.url())) writes.push(r.method()); });
  await page.goto("/moje-jazdy/" + booking, {waitUntil:"domcontentloaded"});
  const [bootstrap, connection] = await Promise.all([snapshot, stream]);
  assert.equal(connection.status(), 200);
  assert.equal(connection.headers()["content-type"].split(";")[0], "text/event-stream");
  const body = await bootstrap.json();
  assert.ok(body.value.paymentIntents.some(i => i.intentId === intent));
  assert.equal(await connection.request().headerValue("last-event-id"), body.watermark);
  if (driverAccess) {
    const driver = async (path, body, method = "POST", status = 200) => {
      const response = await fetch(backend + "/api/v1/drivers/me/bookings/" + booking + path, {
        method, body: JSON.stringify(body), headers: {Authorization:"Bearer " + driverAccess, "Content-Type":"application/json"}
      });
      assert.equal(response.status, status);
      return status === 204 ? undefined : response.json();
    };
    const track = page.getByRole("button", {name:"Sledovať vodiča", exact:true});
    await track.waitFor();
    process.stdout.write("READY\n");
    const {ticket} = await driver("/tracking-grant", {attemptId:crypto.randomUUID()});
    await driver("/tracking-grant/confirm", {ticket});
    process.stdout.write("STAGE driver-granted\n");
    const protectedStream = page.waitForResponse(r => r.url() === origin + "/api/v1/realtime/customer/stream?trackingBooking=" + booking);
    await track.click();
    const admitted = await protectedStream;
    assert.equal(admitted.status(), 200);
    assert.equal(admitted.headers()["x-tracking-authorization"], "lease-v1");
    assert.equal(await admitted.request().headerValue("last-event-id"), body.watermark);
    process.stdout.write("STAGE protected-stream-open\n");
    await driver("/location", {latitude:48.21, longitude:17.12, accuracyMeters:5, observedAt:new Date(), trackingGrant:ticket}, "PUT");
    const point = page.getByRole("heading", {name:"Poloha vodiča", exact:true});
    await point.waitFor();
    process.stdout.write("STAGE point-rendered\n");
    const healthy = {...reads};
    await new Promise(resolve => setTimeout(resolve, 11000));
    assert.deepEqual(reads, healthy);
    assert.equal(reads.gps, 0);
    process.stdout.write("STAGE healthy-checked\n");
    const recovered = page.waitForResponse(r => r.url() === origin + "/api/v1/realtime/customer/stream");
    const recoverySnapshot = page.waitForResponse(r => r.url().endsWith("/active-v2/snapshot"));
    await driver("/tracking-grant/revoke", {ticket}, "POST", 204);
    await point.waitFor({state:"hidden"});
    assert.equal((await recovered).status(), 200);
    assert.ok((await (await recoverySnapshot).json()).value.paymentIntents.some(i => i.intentId === intent));
    process.stdout.write("STAGE snapshot-recovered\n");
    await new Promise(resolve => setTimeout(resolve, 1500));
    const recovery = Object.fromEntries(Object.keys(reads).map(key => [key, reads[key] - healthy[key]]));
    assert.equal(recovery.stream, 1);
    assert.equal(recovery.snapshot, 1);
    assert.equal(recovery.gps, 0);
    assert.ok(recovery.detail <= 1 && recovery.assignment <= 1);
    process.stdout.write("METRICS " + JSON.stringify({healthyRequests:0, recovery}) + "\n");
  } else {
    await page.getByText("Objednávka prijatá; vodič zatiaľ nepriradený", {exact:true}).first().waitFor();
    const proof = page.waitForResponse(r => r.url().includes("/active-v2/events/") && r.status() === 200);
    process.stdout.write("READY\n");
    assert.ok(await (await proof).request().headerValue("x-realtime-cursor"));
    await page.getByText("Objednávka zrušená", {exact:true}).first().waitFor();
  }
  assert.equal(writes.length, 0);
  await context.close();
} catch (error) {
  const frame = String(error.stack).match(/customer-realtime-live\.mjs:(\d+):\d+/);
  const statuses = [error.actual, error.expected].filter(Number.isInteger);
  process.stdout.write("FAIL " + (frame?.[1] ?? "0") + (statuses.length ? " " + statuses.join(" ") : "") + "\n");
  process.exitCode = 1;
} finally { await browser.close(); }
