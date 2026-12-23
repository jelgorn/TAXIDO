import { selectFixtureLocation } from "../fixtures/route-ui";
import { test, expect, type Page, type Response } from "@playwright/test";
import { readFileSync } from "node:fs";
import type { RideOptions } from "../../src/lib/api/ride-options.ts";

const fixture = JSON.parse(readFileSync(process.env.TAXIDO_NEXT_AUTH_READY!, "utf8")) as { password: string; publicRides: boolean; control: string; controlKey: string; backend: string };
if (!fixture.publicRides || fixture.backend !== "http://127.0.0.1:18160" || fixture.control !== "http://127.0.0.1:18161") throw new Error("Explicit isolated public fixture required");
type State = { fixtureTime: string; nearExpiry: string; routeCalls: number; publicRequests: number; credentialRequests: number; held: number; routingTransactions: number; postgresVersion: string } & Record<string, unknown>;
async function control(action = "state"): Promise<State> {
  const response = await fetch(`${fixture.control}/pricing-${action}`, { method: "POST", headers: { "X-Fixture-Key": fixture.controlKey } });
  if (!response.ok) throw new Error("Private pricing fixture control failed");
  return response.json() as Promise<State>;
}
const path = "/api/v1/public/ride-options";
const body = { pickup: { latitude: 48.1, longitude: 17.1 }, dropoff: { latitude: 48.2, longitude: 17.2 }, stops: [] };
const counts = (state: State) => Object.fromEntries(["pricing_quote", "booking", "dispatch_offer", "dispatch_capacity_reservation", "customer_profile", "identity_account"].map(key => [key, state[key]]));
async function entry(page: Page, pickup = "48.1", beforePoints?: () => Promise<void>) {
  const state = await control();
  await page.goto("/prihlasenie");
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill("one@next-auth.example.test");
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill(fixture.password);
  await page.locator(".auth-submit").click();
  await expect(page).toHaveURL(/ucet$/);
  await page.goto("/jazda"); await expect(page.getByText("Mapa je vypnutá", { exact: false }).first()).toBeVisible();
  await page.waitForLoadState("networkidle"); await page.clock.install({ time: new Date(state.fixtureTime) });
  await beforePoints?.();
  for (const [label, lat, lng] of [["cieľa", "48.2", "17.2"], ["vyzdvihnutia", pickup, "17.1"]]) {
    await selectFixtureLocation(page, label, lat, lng);
  }

}
const estimateResponse = (page: Page) => page.waitForResponse(reply => reply.url().endsWith(path) && reply.request().method() === "POST");
async function readEstimate(response: Promise<Response>): Promise<RideOptions> {
  const reply = await response;
  expect(reply.status()).toBe(200); expect(reply.headers()["cache-control"]).toContain("no-store");
  expect((await reply.headersArray()).filter(header => header.name.toLowerCase() === "set-cookie")).toEqual([]);
  return reply.json() as Promise<RideOptions>;
}
test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
});
test("LIVE HTTPS/nginx → Next exact rewrite → Spring/PostgreSQL: credential-free request for four prices and 90-second TTL", async ({ page, context }) => {
  const before = await control(); expect(before.postgresVersion).toMatch(/^17\./); const external: string[] = [];
  page.on("request", request => { if (new URL(request.url()).origin !== "https://127.0.0.1:8443") external.push(new URL(request.url()).origin); });
  const response = estimateResponse(page);
  await entry(page, "48.1", () => context.addCookies([{ name: "__Host-TAXIDO_SESSION", value: "A".repeat(43), url: "https://127.0.0.1:8443", secure: true, httpOnly: true },
    { name: "__Host-XSRF-TOKEN", value: "fixture-only", url: "https://127.0.0.1:8443", secure: true }]));
  const result = await readEstimate(response);
  expect(Date.parse(result.expiresAt) - Date.parse(result.calculatedAt)).toBe(90_000);
  expect(result.categories.map(option => [option.category, option.grossTotal, option.currency, option.availability])).toEqual([
    ["ECONOMY", 18.45, "EUR", "SERVICE_NOT_READY"], ["BUSINESS", 24.6, "EUR", "SERVICE_NOT_READY"],
    ["FIRST_CLASS", 36.9, "EUR", "SERVICE_NOT_READY"], ["XX7", 49.2, "EUR", "SERVICE_NOT_READY"],
  ]);
  await expect(page.locator(".vehicle-amount")).toHaveText(["18,45 €", "24,60 €", "36,90 €", "49,20 €"]);
  await expect(page.getByRole("timer")).toContainText("Odhad platí ešte");
  await expect(page.getByRole("button", { name: "Vybrať Economy", exact: true })).toHaveAccessibleDescription(/Objednávky momentálne nie sú dostupné/);
  expect(result.acceptanceGuaranteed).toBe(false); expect(JSON.stringify(result)).not.toMatch(/tariff|quoteId|driverId|vehicleId|latitude|longitude/);
  const after = await control(); expect(after.routeCalls - before.routeCalls).toBe(1); expect(after.credentialRequests).toBe(before.credentialRequests);
  expect(after.routingTransactions).toBe(0); expect(counts(after)).toEqual(counts(before)); expect(external).toEqual([]);
});
test("LIVE HTTP Next rewrite also carries the actual Spring result", async () => {
  const before = await control(); const reply = await fetch("http://127.0.0.1:3002" + path, { method: "POST", credentials: "omit", redirect: "error",
    headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
  expect(reply.status).toBe(200); const result = await reply.json() as RideOptions;
  expect(result.categories.map(option => option.grossTotal)).toEqual([18.45, 24.6, 36.9, 49.2]);
  expect(Date.parse(result.expiresAt) - Date.parse(result.calculatedAt)).toBe(90_000);
  const after = await control(); expect(after.routeCalls - before.routeCalls).toBe(1); expect(counts(after)).toEqual(counts(before));
});
test("LIVE Spring rejects invalid payloads, credentials, coverage and protected Quotes/Bookings", async () => {
  const before = await control();
  const post = (suffix: string, raw: string, headers: Record<string, string> = {}) => fetch("http://127.0.0.1:3002" + path + suffix, {
    method: "POST", headers: { "Content-Type": "application/json", ...headers }, body: raw, redirect: "error" });
  for (const raw of ["{", JSON.stringify({ ...body, tariffId: "forbidden" })]) expect((await post("", raw)).status).toBe(400);
  expect((await post("", JSON.stringify({ ...body, pickup: { latitude: 49.5, longitude: 17.1 } }))).status).toBe(422);
  expect((await post("?tariffId=forbidden", JSON.stringify(body))).status).toBe(400);
  for (const headers of [{ Cookie: "arbitrary=credential" }, { Authorization: "Bearer invalid" }, { "X-XSRF-TOKEN": "invalid" }] as Record<string, string>[])
    expect((await post("", JSON.stringify(body), headers)).status).toBe(400);
  expect((await post("", "x".repeat(4097))).status).toBe(413);
  expect((await post("", JSON.stringify(body), { "Content-Type": "text/plain" })).status).toBe(415);
  expect((await fetch("http://127.0.0.1:3002" + path)).status).toBe(405);
  // Direct to Spring as well: no Next 404 can masquerade as backend authorization evidence.
  for (const protectedPath of ["/api/v1/quotes", "/api/v1/bookings"]) {
    expect((await fetch(fixture.backend + protectedPath, { method: "POST", headers: { "Content-Type": "application/json" }, body: "{}" })).status).toBe(403);
    expect((await fetch("http://127.0.0.1:3002" + protectedPath, { method: "POST", headers: { "Content-Type": "application/json" }, body: "{}" })).status).toBe(403);
  }
  const after = await control(); expect(after.routeCalls - before.routeCalls).toBe(1); expect(counts(after)).toEqual(counts(before));
});
test("LIVE price survives 30 seconds, expires at 90 seconds and never refreshes automatically", async ({ page }) => {
  const response = estimateResponse(page);
  await entry(page); await readEstimate(response); const before = await control();
  await page.clock.fastForward(31_000); await expect(page.locator(".vehicle-amount").first()).toHaveText("18,45 €");
  await page.getByRole("button", { name: "Vybrať Economy", exact: true }).click();
  await page.clock.fastForward(60_000); await expect(page.getByText("Platnosť odhadu vypršala.", { exact: false })).toBeVisible();
  await expect(page.getByRole("button", { name: "Pokračovať", exact: false })).toHaveCount(0);
  await expect(page.getByRole("button", { name: "Obnoviť cenu", exact: true })).toBeEnabled();
  expect((await control()).routeCalls).toBe(before.routeCalls); expect(counts(await control())).toEqual(counts(before));
});
test("LIVE nearest tariff expiry shortens price to two seconds; explicit refresh uses the new tariff snapshot", async ({ page }) => {
  const near = await control("near"), response = estimateResponse(page);
  await entry(page, "48.3"); const result = await readEstimate(response);
  expect(Date.parse(result.expiresAt)).toBe(Date.parse(near.nearExpiry)); expect(Date.parse(result.expiresAt) - Date.parse(result.calculatedAt)).toBe(2000);
  await page.clock.fastForward(3000); await expect(page.getByText("Platnosť odhadu vypršala.", { exact: false })).toBeVisible();
  const before = await control(); await control("advance");
  const next = estimateResponse(page);
  await page.getByRole("button", { name: "Obnoviť cenu", exact: true }).click();
  const refreshed = await readEstimate(next);
  expect(refreshed.categories[0].grossTotal).toBe(12.3); expect(Date.parse(refreshed.expiresAt) - Date.parse(refreshed.calculatedAt)).toBe(90_000);
  expect((await control()).routeCalls - before.routeCalls).toBe(1); expect(counts(await control())).toEqual(counts(before));
});
test("LIVE delayed real Spring response cannot restore an edited route", async ({ page }) => {
  const before = await control("delay");
  try {
    await entry(page);
    await expect.poll(async () => (await control()).held).toBeGreaterThan(before.held);
    await page.getByRole("textbox", { name: "Miesto vyzdvihnutia", exact: true }).fill("edited while pending");
  } finally { await control("release"); }
  await expect(page.locator(".vehicle-amount")).toHaveCount(0); await expect(page.locator(".vehicle-option[aria-pressed=true]")).toHaveCount(0);
  const after = await control(); expect(after.routeCalls - before.routeCalls).toBe(1); expect(counts(after)).toEqual(counts(before));
});
