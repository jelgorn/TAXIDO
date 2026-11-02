import { test, expect, type Page } from "@playwright/test";
import { readFileSync } from "node:fs";
const fixture = JSON.parse(readFileSync(process.env.TAXIDO_NEXT_AUTH_READY!, "utf8")) as { publicRides: boolean; control: string; controlKey: string; password: string; accounts: Record<string, string> };
if (!fixture.publicRides || fixture.control !== "http://127.0.0.1:18161") throw new Error("Isolated real Spring/PostgreSQL fixture required");
type State = { fixtureTime: string; routeCalls: number; pricing_quote: number; booking: number; dispatch_offer: number; dispatch_capacity_reservation: number; held: number; routingTransactions: number; postgresVersion: string };
async function control(action = "state"): Promise<State> {
  const response = await fetch(`${fixture.control}/pricing-${action}`, { method: "POST", headers: { "X-Fixture-Key": fixture.controlKey } });
  if (!response.ok) throw new Error("Fixture control failed"); return response.json() as Promise<State>;
}
async function login(page: Page, name = "one", password = fixture.password) {
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill(`${name}@next-auth.example.test`);
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill(password); await page.locator(".auth-submit").click();
}
async function choose(page: Page, logged = false) {
  await page.goto("/jazda"); await page.waitForLoadState("networkidle");
  await page.clock.setSystemTime(new Date((await control()).fixtureTime));
  for (const [label, lat, lng] of [["vyzdvihnutia", "48.1", "17.1"], ["cieľa", "48.2", "17.2"]]) {
    await page.getByText(`Zadať súradnice ${label}`, { exact: true }).click(); await page.getByLabel(`Šírka ${label}`, { exact: true }).fill(lat);
    await page.getByLabel(`Dĺžka ${label}`, { exact: true }).fill(lng); await page.getByRole("button", { name: `Overiť súradnice ${label}`, exact: true }).click();
  }
  await page.getByRole("button", { name: "Vybrať jazdu" }).click();
  await page.getByRole("button", { name: "Vypočítať cenu", exact: true }).click();
  await expect(page.locator(".vehicle-amount").first()).toContainText("€"); await page.getByRole("button", { name: "Vybrať Comfort", exact: true }).click();
  await page.getByRole("button", { name: logged ? "Pokračovať k ponuke" : "Pokračovať na prihlásenie", exact: false }).click();
  await expect(page).toHaveURL(logged ? /jazda\/potvrdenie$/ : /prihlasenie$/);
}
async function calculate(page: Page) {
  const reply = page.waitForResponse(r => new URL(r.url()).pathname === "/api/v1/quotes" && r.request().method() === "POST");
  await page.getByRole("button", { name: "Overiť aktuálnu cenu", exact: true }).dblclick(); const response = await reply;
  expect(response.status()).toBe(201); expect(response.headers()["cache-control"]).toContain("no-store");
  const headers = await response.request().allHeaders(); expect(headers.cookie).toContain("__Host-TAXIDO_SESSION"); expect(headers["x-xsrf-token"]).toBeTruthy(); expect(headers.authorization).toBeUndefined();
  expect(response.request().postDataJSON()).toEqual({ pickup: { latitude: 48.1, longitude: 17.1 }, dropoff: { latitude: 48.2, longitude: 17.2 }, stops: [], serviceType: "TAXI", vehicleCategory: "ECONOMY" });
  return response.json();
}
test.beforeEach(async ({ page }) => {
  const state = await control("reset-time"); await page.clock.install({ time: new Date(state.fixtureTime) });
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
});
test("REAL HTTPS/nginx/Next/Spring/PG17: anonymous intent survives explicit login and estimate expiry; quote and acceptance create no Booking", async ({ page }) => {
  const before = await control(); expect(before.postgresVersion).toMatch(/^17\./); const unexpected: string[] = [];
  page.on("request", r => { if (new URL(r.url()).origin !== "https://127.0.0.1:8443" || /bookings/.test(new URL(r.url()).pathname)) unexpected.push(new URL(r.url()).pathname); });
  await choose(page); await page.clock.fastForward(91000); await login(page); await expect(page).toHaveURL(/jazda\/potvrdenie$/);
  await expect(page.getByRole("button", { name: "Odsúhlasiť aktuálnu cenu", exact: true })).toBeDisabled();
  expect((await control()).pricing_quote).toBe(before.pricing_quote);
  const quote = await calculate(page); expect(quote.ownerAccountId).toBe(fixture.accounts.one); expect(quote.breakdown.grossTotal).toBe(18.45);
  await page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ }).click(); await expect(page.getByText("Cenu ste odsúhlasili. Jazda zatiaľ nie je objednaná.")).toBeVisible();
  await expect(page.locator(".payment-panel")).not.toContainText("Platobná karta"); await expect(page.locator(".checkout-vehicle")).not.toContainText(/Príchod približne/);
  const after = await control(); expect(after.pricing_quote - before.pricing_quote).toBe(1); expect(after.routeCalls - before.routeCalls).toBe(2); expect(after.routingTransactions).toBe(0);
  for (const k of ["booking", "dispatch_offer", "dispatch_capacity_reservation"] as const) expect(after[k]).toBe(before[k]); expect(unexpected).toEqual([]);
  expect(await page.evaluate(() => JSON.stringify({ ...localStorage, ...sessionStorage }))).not.toMatch(/48\.1|17\.1|quoteId|grossTotal/);
});
test("REAL tariff change is shown, must be accepted explicitly, quote expiry blocks acceptance and manual recalculation is fresh", async ({ page }) => {
  await choose(page); await control("reprice"); await login(page); await expect(page).toHaveURL(/jazda\/potvrdenie$/);
  const quote = await calculate(page); expect(quote.breakdown.grossTotal).toBe(24.6); await expect(page.getByText("Cena sa zmenila.", { exact: false })).toBeVisible();
  const before = await control(); await page.clock.fastForward(301000); await control("expire-quotes");
  await expect(page.getByText("Platnosť ponuky vypršala.", { exact: false })).toBeVisible(); await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeDisabled();
  expect((await control()).routeCalls).toBe(before.routeCalls);
  const next = page.waitForResponse(r => new URL(r.url()).pathname === "/api/v1/quotes" && r.request().method() === "POST");
  await page.getByRole("button", { name: "Overiť cenu znova", exact: true }).click(); const renewed = await (await next).json(); expect(renewed.quoteId).not.toBe(quote.quoteId);
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeEnabled(); expect((await control()).booking).toBe(before.booking);
});
test("REAL existing CUSTOMER skips login; delayed quote is discarded after Back and cannot revive via Forward or reload", async ({ page }) => {
  await page.goto("/prihlasenie"); await login(page); await expect(page).toHaveURL(/ucet$/); await choose(page, true);
  const before = await control("delay");
  try {
    await page.getByRole("button", { name: "Overiť aktuálnu cenu", exact: true }).click(); await expect.poll(async () => (await control()).held).toBeGreaterThan(before.held);
    await page.goBack(); await expect(page).toHaveURL(/jazda\/vyber$/);
  } finally { await control("release"); }
  await page.goForward(); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); await page.reload(); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible();
  expect((await control()).booking).toBe(before.booking);
});
test("REAL failed login and DRIVER role cannot bind a pending CUSTOMER intent", async ({ page }) => {
  await choose(page); await login(page, "one", "WrongPassword123!"); await expect(page.locator(".auth-notice")).toContainText("nepodarilo"); await expect(page).toHaveURL(/prihlasenie$/);
  await page.goto("/jazda/potvrdenie"); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible();
  await choose(page); await login(page, "driver"); await expect(page).toHaveURL(/prihlasenie$/); await expect(page.locator(".auth-notice")).not.toBeEmpty();
  await page.goto("/jazda/potvrdenie"); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible();
});
test("REAL multi-tab logout erases pending owned quote; CSRF, DRIVER and unauthenticated quote mutations remain protected", async ({ page, context }) => {
  await choose(page); await login(page); await expect(page).toHaveURL(/jazda\/potvrdenie$/); await calculate(page);
  const before = await control();
  expect((await page.request.post("/api/v1/quotes", { data: { serviceType: "TAXI" } })).status()).toBe(403);
  const other = await context.newPage(); await other.goto("/ucet"); await expect(other.locator(".driverblock")).toContainText("one@next-auth.example.test");
  await other.getByRole("button", { name: "Odhlásenie", exact: true }).click(); await other.getByRole("button", { name: "Odhlásiť sa", exact: false }).click();
  await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); expect((await control()).booking).toBe(before.booking);
  const unauthenticated = await context.browser()!.newContext({ ignoreHTTPSErrors: true });
  expect((await unauthenticated.request.post("https://127.0.0.1:8443/api/v1/quotes", { data: {} })).status()).toBe(403); await unauthenticated.close(); await other.close();
});
test("REAL routing failure is explicit and never automatically replayed", async ({ page }) => {
  await choose(page); await login(page); await expect(page).toHaveURL(/jazda\/potvrdenie$/); const before = await control("unavailable");
  await page.getByRole("button", { name: "Overiť aktuálnu cenu", exact: true }).click(); await expect(page.getByText("Výsledok výpočtu je neistý", { exact: false })).toBeVisible();
  expect((await control()).routeCalls - before.routeCalls).toBe(1); expect((await control()).pricing_quote).toBe(before.pricing_quote); expect((await control()).booking).toBe(before.booking);
});
