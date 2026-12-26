import { selectFixtureLocation } from "../fixtures/route-ui";
import { test, expect, type Page } from "@playwright/test";
import { rideOptionsFixture } from "../fixtures/ride-options.ts";
import AxeBuilder from "@axe-core/playwright";

async function fixture(page: Page, logged = true) {
  const origin = new URL(test.info().project.use.baseURL!).origin;
  const state = { calls: 0, status: 200, code: "PUBLIC_ESTIMATES_DISABLED", network: false, empty: false, malformed: false,
    pending: null as Promise<void> | null, auth: [] as string[], logged, account: "11111111-1111-4111-8111-111111111111", external: [] as string[], timeOffset: 0,
    pickup: { latitude: 48.1, longitude: 17.1 }, distance: 4870 };
  await page.context().addCookies([
    { name: "TAXIDO_DEV_SESSION", value: "fixture-private", url: origin, httpOnly: true },
    { name: "X", value: "fixture-csrf", url: origin },
  ]);
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
  await page.route("**/*", async route => {
    const req = route.request(), url = new URL(req.url());
    if (url.origin !== origin) { state.external.push(url.origin + url.pathname); return route.abort("blockedbyclient"); }
    if (url.pathname === "/map-config.json") return route.fulfill({ json: { enabled: false } });
    if (url.pathname === "/api/v1/public/ride-options") {
      state.calls++; const headers = await req.allHeaders();
      expect(req.method()).toBe("POST"); expect(url.search).toBe("");
      for (const name of ["cookie", "authorization", "x-xsrf-token"]) expect(headers[name]).toBeUndefined();
      expect(req.postDataJSON()).toEqual({ pickup: state.pickup, dropoff: { latitude: 48.2, longitude: 17.2 } });
      const distance = state.distance;
      if (state.pending) await state.pending;
      if (state.network) return route.abort("failed");
      if (state.status !== 200) return route.fulfill({ status: state.status, json: { status: state.status, code: state.code, message: "Fixture" } });
      const result = rideOptionsFixture(Date.now() + state.timeOffset);
      result.route.distanceMeters = distance;
      if (state.empty) result.categories = result.categories.map(option => ({ ...option, grossTotal: null, currency: null, availability: "UNPRICED" }));
      // Aborted browser requests may already have been disposed after navigation.
      return route.fulfill({ json: { ...result, acceptanceGuaranteed: state.malformed }, headers: { "Cache-Control": "no-store" } }).catch(() => {});
    }
    if (url.pathname.startsWith("/api/v1/")) {
      state.auth.push(url.pathname);
      if (url.pathname.endsWith("/csrf")) return route.fulfill({ headers: { "set-cookie": "TAXIDO_DEV_XSRF_TOKEN=fixture; Path=/; SameSite=Lax" }, json: { headerName: "X-XSRF-TOKEN", cookieName: "TAXIDO_DEV_XSRF_TOKEN" } });
      if (url.pathname.endsWith("/me")) return route.fulfill({ status: state.logged ? 200 : 401,
        json: state.logged ? { accountId: state.account, email: "ride@example.test", roles: ["CUSTOMER"] } : { code: "UNAUTHENTICATED" } });
      if (url.pathname.endsWith("/refresh")) return route.fulfill({ status: state.logged ? 204 : 401 });
      return route.fulfill({ status: 404, json: { code: "UNEXPECTED_ENDPOINT" } });
    }
    return route.continue();
  });
  return state;
}
async function routeEntry(page: Page) {
  await page.goto("/jazda");
  await expect(page.getByText("Mapa je vypnutá", { exact: false }).first()).toBeVisible();
  await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
  await expect(page.locator(".vehicle-option")).toHaveCount(0);
  await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1");
}
const retry = (page: Page) => page.locator(".ride-panel .feedback").getByRole("button", { name: "Skúsiť znova", exact: true }).click();
const handoff = (page: Page) => page.getByRole("button", { name: "Pokračovať", exact: false });
test("PUBLIC automatic estimate, four server prices, metrics without driver ETA, explicit vehicle selection", async ({ page }) => {
  const state = await fixture(page); await routeEntry(page);
  await expect(page).toHaveURL("/jazda");
  await expect(page.locator(".vehicle-amount")).toHaveText(["11,37 €", "18,62 €", "24,81 €", "16,43 €"]);
  await expect(page.locator(".vehicle-option[aria-pressed=true]")).toHaveCount(0);
  await expect(page.getByRole("button", { name: "Vybrať Economy", exact: true })).toHaveAccessibleDescription(/Dostupnosť vodiča zatiaľ nepoznáme/);
  await expect(page.getByRole("button", { name: "Vybrať Economy", exact: true })).toHaveAccessibleDescription(/11,37.*Dostupnosť vodiča zatiaľ nepoznáme/);
  await expect(page.locator(".route-recap-meta")).toContainText("4,87 km");
  await expect(page.locator(".route-recap-meta")).toContainText("približne 14 min jazdy");
  await expect(page.locator(".ride-layout")).not.toContainText(/Príchod \d/);
  await expect(handoff(page)).toBeDisabled(); await page.getByRole("button", { name: "Vybrať First Class", exact: true }).click();
  await expect(handoff(page)).toBeEnabled(); await handoff(page).click(); await expect(page).toHaveURL(/jazda\/potvrdenie$/);
  expect(state.calls).toBe(1); expect(state.auth.some(path => /quotes|bookings/.test(path))).toBe(false); expect(state.external).toEqual([]);
});
test("PUBLIC unpriced categories and an empty offering cannot drive handoff", async ({ page }) => {
  const state = await fixture(page); state.empty = true; await routeEntry(page);
  await expect(page.getByText("Pre túto trasu nie je dostupná cena.", { exact: false })).toBeVisible();
  await expect(page.locator(".vehicle-option:disabled")).toHaveCount(4); await expect(handoff(page)).toBeDisabled();
  await expect(page.locator(".vehicle-amount")).toHaveText(Array(4).fill("Cena nie je dostupná")); expect(state.calls).toBe(1);
});
for (const status of [400, 403, 405, 413, 415, 422, 429, 503]) test(`PUBLIC ${status} is explicit and never retried automatically`, async ({ page }) => {
  const state = await fixture(page); state.status = status; state.code = status === 503 ? "PUBLIC_ESTIMATES_DISABLED" : status === 429 ? "PUBLIC_BUDGET_EXHAUSTED" : "INVALID_REQUEST";
  await routeEntry(page);
  await expect(page.locator("p[role=alert]")).toBeVisible(); await expect(handoff(page)).toHaveCount(0);
  if (status === 503) await expect(page.locator("p[role=alert]")).toContainText("vypnutý");
  if (status === 429) await expect(page.locator("p[role=alert]")).toContainText("Limit");
  expect(state.calls).toBe(1); await retry(page); await expect.poll(() => state.calls).toBe(2);
});
test("PUBLIC network and invalid responses never fall back; retry is explicit", async ({ page }) => {
  const state = await fixture(page); state.network = true; await routeEntry(page);
  await expect(page.locator("p[role=alert]")).toContainText("Spojenie"); expect(state.calls).toBe(1);
  state.network = false; state.malformed = true; await retry(page);
  await expect(page.locator("p[role=alert]")).toContainText("platný odhad"); await expect(handoff(page)).toHaveCount(0); expect(state.calls).toBe(2);
});
test("PUBLIC an unchanged route keeps its prices for thirty minutes without a timer, a refresh button or a new calculation", async ({ page }) => {
  const state = await fixture(page); await page.clock.install(); await routeEntry(page);
  await page.getByRole("button", { name: "Vybrať Economy", exact: true }).click(); await expect(handoff(page)).toBeEnabled();
  await page.clock.fastForward(30 * 60_000);
  await page.evaluate(() => { window.dispatchEvent(new Event("focus")); document.dispatchEvent(new Event("visibilitychange")); });
  await expect(page.getByRole("timer")).toHaveCount(0);
  await expect(page.getByRole("button", { name: /Obnoviť cenu|Overiť cenu/ })).toHaveCount(0);
  await expect(page.locator(".vehicle-amount")).toHaveText(["11,37 €", "18,62 €", "24,81 €", "16,43 €"]);
  for (const name of ["Business", "First Class", "XXL"]) {
    await page.getByRole("button", { name: `Vybrať ${name}`, exact: true }).click(); await expect(handoff(page)).toBeEnabled();
  }
  expect(state.calls).toBe(1);
});
for (const change of ["edit", "clear", "navigation", "logout", "account"]) test(`PUBLIC pending response after ${change}`, async ({ page }) => {
  const state = await fixture(page); let release!: () => void; state.pending = new Promise<void>(resolve => { release = resolve; });
  try {
    await routeEntry(page); await expect.poll(() => state.calls).toBe(1);
    await expect(page.getByText("Počítame trasu a ceny…")).toBeVisible();
    if (change === "edit") {
      await page.getByRole("textbox", { name: "Miesto vyzdvihnutia", exact: true }).fill("edited");
    } else if (change === "clear") {
      await page.getByRole("button", { name: "Odstrániť cieľ", exact: true }).click();
    } else if (change === "navigation") {
      await page.getByRole("banner").getByRole("link", { name: "Pomoc a podpora", exact: true }).click(); await expect(page).toHaveURL(/pomoc$/); await page.goBack();
    } else {
      state.logged = change === "account"; state.account = "22222222-2222-4222-8222-222222222222";
      await page.evaluate(kind => { const channel = new BroadcastChannel("taxido-web-session"); channel.postMessage(kind); channel.close(); }, change === "logout" ? "logout" : "changed");
      await expect(page.getByRole("textbox", { name: "Miesto vyzdvihnutia", exact: true })).toHaveValue("");
    }
    release(); await expect(page.locator(".vehicle-option[aria-pressed=true]")).toHaveCount(0);
    if (change === "navigation") await expect(page.locator(".vehicle-amount")).toHaveText(["11,37 €", "18,62 €", "24,81 €", "16,43 €"]);
    else await expect(page.locator(".vehicle-amount")).toHaveCount(0);
    expect(state.calls).toBe(1);
  } finally { release(); }
});
test("PUBLIC 401 while signed in neither forwards cookies nor invokes refresh/CSRF", async ({ page }) => {
  const state = await fixture(page, true); state.status = 401; await routeEntry(page);
  await expect(page.locator("p[role=alert]")).toBeVisible();
  expect(state.auth.filter(path => /csrf|login/.test(path))).toEqual([]); expect(state.calls).toBe(1);
});
test("PUBLIC confirming a new pickup while pricing keeps only the newer estimate", async ({ page }) => {
  const state = await fixture(page);
  let release!: () => void;
  state.pending = new Promise<void>(resolve => { release = resolve; });
  try {
    await routeEntry(page);
    await expect.poll(() => state.calls).toBe(1);
    state.pending = null;
    state.pickup = { latitude: 48.3, longitude: 17.3 };
    state.distance = 7500;
    await selectFixtureLocation(page, "vyzdvihnutia", "48.3", "17.3");
    await expect(page.locator(".route-recap-meta")).toContainText("7,5 km");
    release();
    await expect(page.locator(".route-recap-meta")).toContainText("7,5 km");
    expect(state.calls).toBe(2);
  } finally { release(); }
});
test("PUBLIC four-category mobile layout and accessibility retain the existing design", async ({ page }) => {
  await fixture(page); await page.setViewportSize({ width: 390, height: 844 }); await routeEntry(page);
  await expect(page.locator(".vehicle-amount").last()).toHaveText("16,43 €");
  for (const card of await page.locator(".vehicle-option").all()) {
    const box = await card.boundingBox(); expect(box!.x).toBeGreaterThanOrEqual(0); expect(box!.x + box!.width).toBeLessThanOrEqual(390);
  }
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  expect((await new AxeBuilder({ page }).include(".ride-layout").analyze()).violations).toEqual([]);
});
