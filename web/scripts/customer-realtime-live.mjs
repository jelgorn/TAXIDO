import { readFile } from "node:fs/promises";
import assert from "node:assert/strict";
import { chromium } from "@playwright/test";

const [, , config, origin] = process.argv;
const [backend, email, password, booking, intent, driverAccess] = (await readFile(config, "utf8")).split(/\r?\n/);
const browser = await chromium.launch({channel:"chrome"});
const streamStatuses = [];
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
  page.on("response", r => {
    if (new URL(r.url()).pathname.endsWith("/customer/stream")) streamStatuses.push(r.status());
  });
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
    const readmitted = page.waitForResponse(r => r.url() === origin + "/api/v1/realtime/customer/stream?trackingBooking=" + booking
      && r.status() === 200, {timeout:45_000});
    const retrySeconds = [];
    const recoverySnapshots = [];
    page.on("response", r => {
      if (r.url().endsWith("/active-v2/snapshot") && r.status() === 200) recoverySnapshots.push(r.json());
      if (![429,503].includes(r.status()) || !new URL(r.url()).pathname.endsWith("/customer/stream")) return;
      retrySeconds.push(Number(r.headers()["retry-after"]));
    });
    await driver("/tracking-grant/revoke", {ticket}, "POST", 204);
    const {ticket:replacement} = await driver("/tracking-grant", {attemptId:crypto.randomUUID()});
    assert.notEqual(replacement, ticket);
    await driver("/tracking-grant/confirm", {ticket:replacement});
    await point.waitFor({state:"hidden"});
    const accountOnly = await recovered;
    const restored = await (await recoverySnapshot).json();
    assert.equal(accountOnly.status(), 200);
    assert.equal(await accountOnly.request().headerValue("last-event-id"), restored.watermark);
    assert.ok(restored.value.paymentIntents.some(i => i.intentId === intent));
    process.stdout.write("STAGE snapshot-recovered\n");
    const resumed = await readmitted;
    assert.equal(resumed.status(), 200);
    assert.equal(resumed.headers()["x-tracking-authorization"], "lease-v1");
    const checkpoint = await recoverySnapshots.at(-1);
    assert.ok(checkpoint.value.paymentIntents.some(i => i.intentId === intent));
    assert.equal(await resumed.request().headerValue("last-event-id"), checkpoint.watermark);
    assert.equal(await point.count(), 0);
    const stamp = new Date().toISOString();
    await driver("/location", {latitude:48.22, longitude:17.12, accuracyMeters:5, observedAt:stamp, trackingGrant:replacement}, "PUT");
    await point.waitFor();
    const observed = await page.locator("section[aria-label='Sledovanie vodiča'] time").getAttribute("datetime");
    assert.equal(Date.parse(observed), Date.parse(stamp));
    process.stdout.write("STAGE renewed-point-rendered\n");
    const recovery = Object.fromEntries(Object.keys(reads).map(key => [key, reads[key] - healthy[key]]));
    assert.ok(retrySeconds.length <= 1 && retrySeconds.every(seconds => seconds > 0));
    assert.ok(recovery.stream >= 2 && recovery.stream <= 4);
    assert.ok(recovery.snapshot >= 1 && recovery.snapshot <= 2);
    assert.equal(recovery.gps, 0);
    // Account recovery and readmission each reconcile once, with up to two 10 s reads during one throttled retry.
    const rideReadBudget = retrySeconds.length ? 4 : 1;
    assert.ok(recovery.detail <= rideReadBudget && recovery.assignment <= rideReadBudget);
    const settled = {...reads};
    await new Promise(resolve => setTimeout(resolve, 11000));
    assert.deepEqual(reads, settled);
    process.stdout.write("METRICS " + JSON.stringify({healthyRequests:0, recovery, retrySeconds}) + "\n");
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
  const statuses = [...[error.actual, error.expected].filter(Number.isInteger), ...streamStatuses];
  process.stdout.write("FAIL " + (frame?.[1] ?? "0") + (statuses.length ? " " + statuses.join(" ") : "") + "\n");
  process.exitCode = 1;
} finally { await browser.close(); }
