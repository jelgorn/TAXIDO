import { openRouteOptions } from "../fixtures/route-ui";
import { test, expect, type Page } from "@playwright/test";
import { readFileSync } from "node:fs";
import AxeBuilder from "@axe-core/playwright";
import type { RideOptions } from "../../src/lib/api/ride-options";
import type { PriceQuote } from "../../src/lib/api/quotes";

const fixture = JSON.parse(readFileSync(process.env.TAXIDO_NEXT_AUTH_READY!, "utf8")) as {
  backend: string; control: string; controlKey: string; email: string; password: string; completedBooking: string; historySource: string;
};
if (fixture.backend !== "http://127.0.0.1:18160" || fixture.control !== "http://127.0.0.1:18161" || fixture.historySource !== "IMPORTED_PRE_V36_NOT_NEW_RIDE") throw new Error("Isolated read/pricing fixture required");
async function control(action = "state") {
  const response = await fetch(fixture.control + "/" + action, { method: "POST", headers: { "X-Fixture-Key": fixture.controlKey } });
  expect(response.status).toBe(200);
  return response.json() as Promise<{ migration: number; bookings: number; financialOperations: number; historyUnchanged: boolean }>;
}
async function login(page: Page) {
  await page.goto("/prihlasenie");
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill(fixture.email);
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill(fixture.password);
  const reply = page.waitForResponse(r => r.url().endsWith("/web/auth/login") && r.request().method() === "POST");
  await page.locator(".auth-submit").click(); expect((await reply).status()).toBe(204);
  await expect(page.locator(".driverblock")).toContainText(fixture.email);
}
async function route(page: Page) {
  await page.goto("/jazda"); await page.waitForLoadState("networkidle");
  for (const [label, lat, lon] of [["vyzdvihnutia", "48.1486", "17.1112"], ["cieľa", "48.1465", "17.1170"]]) {
    await openRouteOptions(page); await page.getByText(`Zadať súradnice ${label}`, { exact: true }).click();
    await page.getByLabel(`Šírka ${label}`, { exact: true }).fill(lat); await page.getByLabel(`Dĺžka ${label}`, { exact: true }).fill(lon);
    await page.getByRole("button", { name: `Overiť súradnice ${label}`, exact: true }).click();
  }

}
test.beforeEach(async ({ page }) => {
  await control("recover");
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
});
test.afterEach(async () => {
  await control("recover");
  expect(await control()).toEqual({ migration: 40, bookings: 6, financialOperations: 0, historyUnchanged: true });
});
test("real HTTPS login, secure cookies/CSRF, historical detail/history and missing booking", async ({ page, context }) => {
  await page.goto("/"); await expect(page.locator("h1")).toBeVisible();
  await login(page);
  const cookies = await context.cookies();
  for (const name of ["__Host-TAXIDO_SESSION", "__Host-TAXIDO_REFRESH", "__Host-XSRF-TOKEN"]) {
    const cookie = cookies.find(c => c.name === name)!;
    expect(cookie).toBeDefined(); expect(cookie.secure).toBe(true); expect(cookie.sameSite).toBe("Lax"); expect(cookie.path).toBe("/");
    expect(cookie.httpOnly).toBe(name !== "__Host-XSRF-TOKEN");
  }
  expect(await page.evaluate(() => /__Host-TAXIDO_(SESSION|REFRESH)=/.test(document.cookie))).toBe(false);
  const forbidden = await page.evaluate(async quoteId => {
    const response = await fetch("/api/v1/bookings", { method: "POST", credentials: "same-origin", redirect: "error",
      headers: { "Content-Type": "application/json", "X-XSRF-TOKEN": "invalid" }, body: JSON.stringify({ quoteId, paymentMethod: "CASH" }) });
    return response.status;
  }, fixture.completedBooking);
  expect(forbidden).toBe(403);
  await page.goto("/moje-jazdy"); await expect(page.getByText("Momentálne nemáte aktívnu jazdu.", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "História jázd", exact: true }).click();
  await expect(page.locator(".rideitem")).toHaveCount(6);
  await page.getByRole("link", { name: "Detail objednávky " + fixture.completedBooking }).click();
  await expect(page).toHaveURL(new RegExp("/moje-jazdy/" + fixture.completedBooking + "$"));
  await expect(page.locator(".payment-panel").getByRole("heading", { name: "Jazda dokončená", exact: true })).toBeVisible();
  await page.getByText("Údaje objednávky",{exact:true}).click(); await expect(page.locator("dd").filter({ hasText: /^Jazda dokončená$/ })).toBeVisible();
  await expect(page.getByRole("group",{name:"Stav platby"}).getByText("Hotovosť",{exact:true})).toBeVisible();
  await expect(page.getByRole("button", { name: "Zrušiť objednávku", exact: true })).toHaveCount(0);
  const missingId = crypto.randomUUID();
  const missing = page.waitForResponse(r => new URL(r.url()).pathname === "/api/v1/bookings/" + missingId);
  await page.goto("/moje-jazdy/" + missingId); expect((await missing).status()).toBe(404);
  await expect(page.getByRole("heading", { name: "Jazda dokončená", exact: true })).toHaveCount(0);
});
for (const width of [390, 768, 1440]) test("real OSRM pricing/category/quote and inert CASH at " + width, async ({ page }) => {
  const external: string[] = [];
  page.on("request", request => { if (new URL(request.url()).origin !== "https://127.0.0.1:8443") external.push(new URL(request.url()).origin); });
  await page.setViewportSize({ width, height: 900 }); await login(page); await route(page);
  const optionsReply = page.waitForResponse(r => r.url().endsWith("/public/ride-options") && r.request().method() === "POST");
  await page.getByRole("button", { name: new URL(page.url()).pathname === "/jazda" ? "Zobraziť jazdy" : "Vypočítať cenu", exact: false }).click();
  const response = await optionsReply; expect(response.status()).toBe(200); expect(response.headers()["cache-control"]).toContain("no-store");
  const options = await response.json() as RideOptions;
  expect(options.route.distanceMeters).toBe(1376.2); expect(options.categories).toHaveLength(4);
  const money = (n: number) => new Intl.NumberFormat("sk-SK", { style: "currency", currency: "EUR" }).format(n);
  await expect(page.locator(".vehicle-amount")).toHaveText(options.categories.map(c => {
    if (c.grossTotal === null) throw new Error("Expected a server-priced fixture category");
    return money(c.grossTotal);
  }));
  await page.getByRole("button", { name: "Vybrať Business", exact: true }).click();
  await page.getByRole("button", { name: "Pokračovať", exact: false }).click();
  const quoteReply = page.waitForResponse(r => r.url().endsWith("/quotes") && r.request().method() === "POST");
  await page.getByRole("button", { name: "Overiť aktuálnu cenu", exact: true }).click();
  const quoteResponse = await quoteReply; expect(quoteResponse.status()).toBe(201);
  const quote = await quoteResponse.json() as PriceQuote;
  expect(quote.tariff.vehicleCategory).toBe("BUSINESS"); expect(quote.route.provider).toMatch(/^osrm_/);
  const csrf = (await page.context().cookies()).find(c => c.name === "__Host-XSRF-TOKEN")!;
  const cash = await page.evaluate(async ({ quoteId, csrf, key }) => {
    const response = await fetch("/api/v1/bookings", { method: "POST", credentials: "same-origin", redirect: "error",
      headers: { "Content-Type": "application/json", "X-XSRF-TOKEN": csrf, "Idempotency-Key": key },
      body: JSON.stringify({ quoteId, paymentMethod: "CASH" }) });
    return { status: response.status, body: await response.json() };
  }, { quoteId: quote.quoteId, csrf: csrf.value, key: crypto.randomUUID() });
  expect(cash.status).toBe(409); expect(cash.body.code).toBe("CASH_NOT_SUPPORTED");
  await expect(page.locator(".payment-grand strong")).toHaveText(money(quote.breakdown.grossTotal));
  await page.getByRole("button", { name: /^Odsúhlasiť aktuálnu cenu/ }).click();
  await expect(page.locator("main")).not.toContainText("Hotovosť");
  await expect(page.getByText("Platba kartou momentálne nie je dostupná.", { exact: false })).toBeVisible();
  await expect(page.getByRole("button", { name: "Pokračovať k platbe", exact: true })).toHaveCount(0);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  expect((await new AxeBuilder({ page }).include("main").analyze()).violations).toEqual([]);
  expect(external).toEqual([]);
});
test("real API 503 pricing/detail recovery never invents booking success", async ({ page }) => {
  await page.clock.install();
  await login(page); await route(page); await control("pricing-offline");
  const failed = page.waitForResponse(r => r.url().endsWith("/public/ride-options") && r.status() === 503);
  await page.getByRole("button", { name: new URL(page.url()).pathname === "/jazda" ? "Zobraziť jazdy" : "Vypočítať cenu", exact: false }).click(); await failed;
  await expect(page.locator(".vehicle-amount")).toHaveText(Array(4).fill("Cena nie je dostupná"));
  await expect(page.locator(".vehicle-option:enabled")).toHaveCount(0);
  await control("recover");
  const recovered = page.waitForResponse(r => r.url().endsWith("/public/ride-options") && r.status() === 200);
  await page.getByRole("button", { name: new URL(page.url()).pathname === "/jazda" ? "Zobraziť jazdy" : "Vypočítať cenu", exact: false }).click();
  await recovered; await expect(page.locator(".vehicle-option:enabled")).toHaveCount(4);
  await page.goto("/moje-jazdy/" + fixture.completedBooking);
  await expect(page.getByRole("heading", { name: "Jazda dokončená", exact: true })).toBeVisible();
  await control("bookings-offline");
  const failedRead = page.waitForResponse(r => new URL(r.url()).pathname === "/api/v1/bookings/" + fixture.completedBooking && r.status() === 503);
  await page.getByRole("button", { name: "Obnoviť stav", exact: true }).click(); await failedRead;
  await expect(page.getByText("Zobrazený stav nemusí byť aktuálny.", { exact: true })).toBeVisible();
  await control("recover"); await page.clock.fastForward(10_001);
  const freshRead=page.waitForResponse(r => new URL(r.url()).pathname === "/api/v1/bookings/" + fixture.completedBooking && r.status() === 200);
  await page.getByRole("button", { name: "Obnoviť stav", exact: true }).click();await freshRead;
  await expect(page.getByText("Zobrazený stav nemusí byť aktuálny.", { exact: true })).toHaveCount(0);
  await expect(page.getByRole("heading", { name: "Jazda dokončená", exact: true })).toBeVisible();
});
