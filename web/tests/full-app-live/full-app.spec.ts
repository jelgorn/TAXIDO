import { openRouteOptions, rideStatus } from "../fixtures/route-ui";
import { test, expect } from "@playwright/test";
import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
const fixture = JSON.parse(readFileSync(process.env.TAXIDO_NEXT_AUTH_READY!, "utf8")) as {
  backend: string; control: string; controlKey: string; customerEmail: string; password: string; controlledCard: string;
  identity: Record<string, string | number>;
  route?: { latitude: number; longitude: number }[];
  expectedGrossTotal?: number;
};
if (fixture.backend !== "http://127.0.0.1:18160" || fixture.control !== "http://127.0.0.1:18161" || fixture.controlledCard !== "TEST_CLASSPATH_ONLY_NO_HOSTED_CHECKOUT")
  throw new Error("Wrong shared isolated CARD fixture");
type State = { phase: string; status: string; bookingId: string | null; bookings: number; intents: number; identity: typeof fixture.identity; financialResult?: string };
async function control(path = "state"): Promise<State> {
  const response = await fetch(fixture.control + "/fullapp/" + path, { method: "POST", headers: { Authorization: "Bearer " + fixture.controlKey } });
  expect(response.status).toBe(200); return response.json() as Promise<State>;
}
test("Web CARD intent/recovery → SYSTEM offer → real Driver APK lifecycle → Customer history", async ({ page, context }) => {
  const external: string[] = [];
  let intentPosts = 0;
  page.on("request", request => {
    if (request.method() === "POST" && new URL(request.url()).pathname.startsWith("/api/v1/payment-intents")) intentPosts++;
  });
  await context.route("**/*", route => {
    if (new URL(route.request().url()).origin !== "https://127.0.0.1:8443") { external.push(new URL(route.request().url()).origin); return route.abort(); }
    return route.continue();
  });
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
  await expect.poll(async () => (await control()).phase, { timeout: 120000, intervals: [200] }).toBe("DRIVER_READY");
  expect((await control()).identity).toEqual(fixture.identity);
  await page.goto("/prihlasenie");
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill(fixture.customerEmail);
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill(fixture.password);
  await page.locator(".auth-submit").click(); await expect(page.locator(".driverblock")).toContainText(fixture.customerEmail);
  await page.goto("/jazda"); await page.waitForLoadState("networkidle");
  const route = fixture.route ?? [{ latitude: 48.123456, longitude: 17.123456 }, { latitude: 48.1465, longitude: 17.1170 }];
  expect(route).toHaveLength(2);
  for (const [index, label] of ["vyzdvihnutia", "cieľa"].entries()) {
    const lat = String(route[index].latitude), lon = String(route[index].longitude);
    await openRouteOptions(page); await page.getByText(`Zadať súradnice ${label}`, { exact: true }).click();
    await page.getByLabel(`Šírka ${label}`, { exact: true }).fill(lat); await page.getByLabel(`Dĺžka ${label}`, { exact: true }).fill(lon);
    await page.getByRole("button", { name: `Overiť súradnice ${label}`, exact: true }).click();
  }
  const options = page.waitForResponse(r => r.url().endsWith("/public/ride-options") && r.request().method() === "POST");
  await page.getByRole("button", { name: /^Zobraziť jazdy/ }).click(); expect((await options).status()).toBe(200);
  await page.getByRole("button", { name: "Vybrať Comfort", exact: true }).click();
  await page.getByRole("button", { name: "Pokračovať", exact: false }).click();
  const quoteReply = page.waitForResponse(r => r.url().endsWith("/quotes") && r.request().method() === "POST");
  await page.getByRole("button", { name: "Overiť aktuálnu cenu", exact: true }).click();
  const quoteResponse = await quoteReply; expect(quoteResponse.status()).toBe(201);
  const quote = await quoteResponse.json();
  expect(quote.route.provider).toMatch(/^osrm_/);
  if (fixture.expectedGrossTotal !== undefined) expect(quote.breakdown.grossTotal).toBe(fixture.expectedGrossTotal);
  await page.getByRole("button", { name: /^Odsúhlasiť aktuálnu cenu/ }).click();
  await expect(page.getByText("Platba kartou", { exact: true })).toBeVisible();
  await expect(page.getByRole("img", { name: "GoPay", exact: true })).toBeVisible();
  await expect(page.getByRole("main")).not.toContainText("Hotovosť");
  await expect(page.getByRole("button", { name: "Pokračovať k platbe", exact: true })).toBeEnabled();
  const csrf = (await context.cookies()).find(cookie => cookie.name === "__Host-XSRF-TOKEN")!;
  const cash = await page.evaluate(async ({ quoteId, csrf, key }) => {
    const response = await fetch("/api/v1/bookings", { method: "POST", credentials: "same-origin", redirect: "error",
      headers: { "Content-Type": "application/json", "X-XSRF-TOKEN": csrf, "Idempotency-Key": key },
      body: JSON.stringify({ quoteId, paymentMethod: "CASH" }) });
    return { status: response.status, body: await response.json() };
  }, { quoteId: quote.quoteId, csrf: csrf.value, key: crypto.randomUUID() });
  expect(cash.status).toBe(409); expect(cash.body.code).toBe("CASH_NOT_SUPPORTED");
  expect((await control()).bookings).toBe(0); expect((await control()).intents).toBe(0); expect(intentPosts).toBe(0);
  const create = page.waitForRequest(r => new URL(r.url()).pathname === "/api/v1/payment-intents" && r.method() === "POST");
  const created = page.waitForResponse(r => new URL(r.url()).pathname === "/api/v1/payment-intents" && r.request().method() === "POST");
  await page.getByRole("button", { name: "Pokračovať k platbe", exact: true }).click();
  const original = await create; const response = await created;
  expect(response.status()).toBe(200); expect(response.headers()["x-taxido-test-provider"]).toBe("CONTROLLED_AUTHORIZATION_NOT_LIVE_GOPAY");
  expect(intentPosts).toBe(1);
  const originalBody = original.postDataJSON(), originalKey = original.headers()["idempotency-key"];
  await page.reload(); await expect(page.getByRole("heading", { name: "Vaša objednávka", exact: true })).toBeVisible();
  expect(intentPosts).toBe(1);
  const replay = page.waitForRequest(r => new URL(r.url()).pathname === "/api/v1/payment-intents" && r.method() === "POST");
  const replayed = page.waitForResponse(r => new URL(r.url()).pathname === "/api/v1/payment-intents" && r.request().method() === "POST");
  await page.getByRole("button", { name: "Zopakovať pôvodný pokus", exact: true }).click();
  const duplicate = await replay; expect((await replayed).status()).toBe(200);
  expect(intentPosts).toBe(2);
  expect(duplicate.postDataJSON()).toEqual(originalBody); expect(duplicate.headers()["idempotency-key"]).toBe(originalKey);
  expect((await control()).intents).toBe(1); expect((await control()).bookings).toBe(0);
  await control("authorize");
  await page.getByRole("button", { name: "Skontrolovať stav", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Objednávka potvrdená", exact: true })).toBeVisible();
  const bookingId = (await control()).bookingId!;
  await page.getByRole("link", { name: "Zobraziť stav objednávky", exact: true }).click();
  await expect(page).toHaveURL(new RegExp("/moje-jazdy/" + bookingId + "$"));
  const visibleStatus = (status: string) => rideStatus(page,status);
  await expect(visibleStatus("SEARCHING")).toBeVisible(); await control("booking-seen");
  for (const [status, acknowledgement] of [["ASSIGNED", "assigned-seen"], ["ARRIVED", "arrived-seen"], ["IN_PROGRESS", "started-seen"], ["COMPLETED", ""]]) {
    await expect.poll(async () => (await control()).status, { timeout: 120000, intervals: [200] }).toBe(status);
    await page.getByRole("button", { name: "Obnoviť stav", exact: true }).click();
    await expect(visibleStatus(status)).toBeVisible(); if (acknowledgement) await control(acknowledgement);
  }
  const payment = await page.request.get("/api/v1/bookings/" + bookingId + "/payment");
  expect(payment.status()).toBe(200);
  expect(await payment.json()).toMatchObject({ method: "CARD", mode: "GOPAY", environment: "SANDBOX", status: "AUTHORIZED", settledAt: null });
  await expect(page.getByRole("group", { name: "Stav platby", exact: true }).getByRole("status")).toHaveText("SANDBOX · Suma je rezervovaná na karte.");
  await page.getByRole("link", { name: "Späť na moje jazdy", exact: true }).click();
  await page.getByRole("button", { name: "História jázd", exact: true }).click();
  await expect(page.locator(".rideitem")).toHaveCount(1);
  await expect(page.getByRole("link", { name: "Detail objednávky " + bookingId, exact: true })).toBeVisible();
  await page.getByRole("link", { name: "Detail objednávky " + bookingId, exact: true }).click();
  await expect(page.getByRole("heading", { name: "Jazda dokončená", exact: true })).toBeVisible();
  await control("history-seen");
  await expect.poll(async () => (await control()).phase, { timeout: 120000, intervals: [200] }).toBe("FINISHED");
  const proof = await control("verify"); expect(proof.status).toBe("PASS"); expect(proof.identity).toEqual(fixture.identity);
  expect(intentPosts).toBe(2);
  expect(external).toEqual([]);
  writeFileSync(join(process.env.TAXIDO_NEXT_AUTH_PRIVATE!, "full-app-browser-evidence.json"), JSON.stringify({
    status: "PASS", bookingId, identity: fixture.identity, states: ["SEARCHING", "ASSIGNED", "ARRIVED", "IN_PROGRESS", "COMPLETED"],
    financialResult: proof.financialResult, externalRequests: external.length, history: "PASS", originalIntentReplay: "PASS",
    cardOnly: "PASS", cashRejection: "CASH_NOT_SUPPORTED", intentPosts, paymentStatus: "AUTHORIZED_NOT_SETTLED",
  }, null, 2) + "\n");
});
