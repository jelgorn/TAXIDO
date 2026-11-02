import { test, expect, type Page } from "@playwright/test";
import { rideOptionsFixture } from "../fixtures/ride-options.ts";
import { quoteFixture, quoteOwner, quoteRequest } from "../fixtures/quote.ts";
import AxeBuilder from "@axe-core/playwright";
async function fixture(page: Page, logged = false) {
  const state = { logged, account: quoteOwner, quotePosts: 0, status: 201, wrongOwner: false, expired: false, network: false,
    pending: null as Promise<void> | null, price: 24.6, mutations: [] as string[] };
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
  await page.route("**/api/v1/**", async route => {
    const r = route.request(), path = new URL(r.url()).pathname;
    if (r.method() === "POST") state.mutations.push(path);
    if (path.endsWith("/csrf")) return route.fulfill({ headers: { "set-cookie": "TAXIDO_DEV_XSRF_TOKEN=fixture; Path=/; SameSite=Lax" }, json: { headerName: "X-XSRF-TOKEN", cookieName: "TAXIDO_DEV_XSRF_TOKEN" } });
    if (path.endsWith("/me")) return route.fulfill({ status: state.logged ? 200 : 401, json: state.logged ? { accountId: state.account, email: "fixture@example.test", roles: ["CUSTOMER"] } : { code: "UNAUTHENTICATED" } });
    if (path.endsWith("/login")) { state.logged = true; return route.fulfill({ status: 204 }); }
    if (path.endsWith("/refresh")) return route.fulfill({ status: state.logged ? 204 : 401 });
    if (path.endsWith("/register")) return route.fulfill({ status: 202 });
    if (path.endsWith("/verify-email")) return route.fulfill({ status: 204 });
    if (path === "/api/v1/public/ride-options") return route.fulfill({ json: rideOptionsFixture() });
    if (path === "/api/v1/quotes") {
      state.quotePosts++; const headers = await r.allHeaders(); expect(headers["x-xsrf-token"]).toBe("fixture"); expect(headers.authorization).toBeUndefined(); expect(r.postDataJSON()).toEqual(quoteRequest);
      if (state.pending) await state.pending;
      if (state.network) return route.abort("failed");
      const q = quoteFixture(quoteRequest, state.wrongOwner ? "99999999-9999-4999-8999-999999999999" : state.account, Date.now(), state.price);
      if (state.expired) { q.createdAt = new Date(Date.now() - 400000).toISOString(); q.expiresAt = new Date(Date.now() - 100000).toISOString(); }
      return route.fulfill({ status: state.status, json: state.status === 201 ? q : { code: "FIXTURE_REJECTED" } });
    }
    return route.fulfill({ status: 404, json: { code: "UNEXPECTED_ENDPOINT" } });
  });
  await page.route("**/map-config.json", route => route.fulfill({ json: { enabled: false } }));
  return state;
}
async function choose(page: Page, logged = false) {
  await page.goto("/jazda"); await page.waitForLoadState("networkidle");
  for (const [label, lat, lon] of [["vyzdvihnutia", "48.1", "17.1"], ["cieľa", "48.2", "17.2"]]) {
    await page.getByText(`Zadať súradnice ${label}`, { exact: true }).click(); await page.getByLabel(`Šírka ${label}`, { exact: true }).fill(lat); await page.getByLabel(`Dĺžka ${label}`, { exact: true }).fill(lon); await page.getByRole("button", { name: `Overiť súradnice ${label}`, exact: true }).click();
  }
  await page.getByRole("button", { name: "Vybrať jazdu" }).click(); await page.getByRole("button", { name: "Vypočítať cenu", exact: true }).click(); await page.getByRole("button", { name: "Vybrať Comfort", exact: true }).click();
  await page.getByRole("button", { name: logged ? "Pokračovať k ponuke" : "Pokračovať na prihlásenie", exact: false }).click();
  if (!logged) { await page.getByRole("textbox", { name: "Emailová adresa" }).fill("fixture@example.test"); await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("FixturePassword123!"); await page.locator(".auth-submit").click(); }
  await expect(page).toHaveURL(/jazda\/potvrdenie$/);
}
const calculate = (page: Page) => page.getByRole("button", { name: "Overiť aktuálnu cenu", exact: true });
test("QUOTE FIXTURE explicit owned quote, changed price acceptance, cancellation and no Booking/payment", async ({ page }) => {
  const state = await fixture(page); await choose(page); expect(state.quotePosts).toBe(0);
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeDisabled(); await calculate(page).click();
  await expect(page.getByText("Cena sa zmenila.", { exact: false })).toBeVisible();
  await page.getByRole("navigation", { name: "Kroky výberu jazdy", exact: true }).getByRole("button").last().click();
  await expect(page).toHaveURL(/jazda\/potvrdenie$/); await page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ }).click();
  await expect(page.getByText("Cenu ste odsúhlasili. Jazda zatiaľ nie je objednaná.")).toBeVisible(); expect(state.quotePosts).toBe(1);
  expect(state.mutations.some(path => /bookings|payments/.test(path))).toBe(false);
  await page.getByRole("button", { name: "Zrušiť zámer jazdy" }).click(); await expect(page).toHaveURL(/jazda$/); await expect(page.getByRole("textbox", { name: "Miesto vyzdvihnutia", exact: true })).toHaveValue("");
});
for (const status of [401, 403, 409, 422, 429, 503]) test(`QUOTE FIXTURE ${status} never becomes accepted or automatically retried`, async ({ page }) => {
  const state = await fixture(page, true); state.status = status; await choose(page, true); await calculate(page).dblclick();
  await expect.poll(() => state.quotePosts).toBe(1); await expect(page.getByText("Overujeme aktuálnu cenu…", { exact: true })).toHaveCount(0);
  await expect(page.locator(".payment-panel [role=status]")).not.toBeEmpty(); await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeDisabled(); expect(state.quotePosts).toBe(1);
});
for (const kind of ["wrongOwner", "expired", "network"] as const) test(`QUOTE FIXTURE ${kind} blocks price and acceptance`, async ({ page }) => {
  const state = await fixture(page, true); state[kind] = true; await choose(page, true); await calculate(page).click();
  await expect.poll(() => state.quotePosts).toBe(1); await expect(page.getByText("Overujeme aktuálnu cenu…", { exact: true })).toHaveCount(0);
  await expect(page.locator(".payment-panel [role=status]")).not.toBeEmpty(); await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeDisabled(); expect(state.quotePosts).toBe(1);
});
test("QUOTE FIXTURE delayed response after cross-tab account switch is erased", async ({ page }) => {
  const state = await fixture(page, true); await choose(page, true); let release!: () => void; state.pending = new Promise<void>(r => { release = r; });
  await calculate(page).dblclick(); await expect.poll(() => state.quotePosts).toBe(1);
  state.account = "99999999-9999-4999-8999-999999999999";
  await page.evaluate(() => { const channel = new BroadcastChannel("taxido-web-session"); channel.postMessage("changed"); channel.close(); }); release();
  await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); expect(state.quotePosts).toBe(1);
});
test("QUOTE FIXTURE direct confirm/reload has no reusable intent or mutation", async ({ page }) => {
  const state = await fixture(page, true); await page.goto("/jazda/potvrdenie"); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); await page.reload(); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); expect(state.quotePosts).toBe(0);
});
test("QUOTE FIXTURE unchanged price still requires explicit acceptance", async ({ page }) => {
  const state = await fixture(page, true); state.price = 11.37; await choose(page, true); await calculate(page).click();
  await expect(page.getByText("Aj nezmenenú aktuálnu cenu je potrebné explicitne odsúhlasiť.")).toBeVisible();
  await expect(page.getByText("Cenu ste odsúhlasili. Jazda zatiaľ nie je objednaná.")).toHaveCount(0);
  await page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ }).click(); await expect(page.getByText("Cenu ste odsúhlasili. Jazda zatiaľ nie je objednaná.")).toBeVisible();
});
test("QUOTE FIXTURE registration and verification return to login without authenticating or creating a quote", async ({ page }) => {
  const state = await fixture(page); await page.goto("/jazda"); await page.waitForLoadState("networkidle");
  for (const [label, lat, lon] of [["vyzdvihnutia", "48.1", "17.1"], ["cieľa", "48.2", "17.2"]]) {
    await page.getByText(`Zadať súradnice ${label}`, { exact: true }).click(); await page.getByLabel(`Šírka ${label}`, { exact: true }).fill(lat); await page.getByLabel(`Dĺžka ${label}`, { exact: true }).fill(lon); await page.getByRole("button", { name: `Overiť súradnice ${label}`, exact: true }).click();
  }
  await page.getByRole("button", { name: "Vybrať jazdu" }).click(); await page.getByRole("button", { name: "Vypočítať cenu", exact: true }).click(); await page.getByRole("button", { name: "Vybrať Comfort", exact: true }).click(); await page.getByRole("button", { name: "Pokračovať na prihlásenie", exact: false }).click();
  await page.getByRole("tab", { name: "Registrácia", exact: true }).click(); await page.getByRole("textbox", { name: "Meno a priezvisko", exact: true }).fill("Fixture Customer");
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill("fixture@example.test"); await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("FixturePassword123!"); await page.getByRole("textbox", { name: "Potvrdenie hesla", exact: true }).fill("FixturePassword123!"); await page.locator(".auth-consent input").check(); await page.getByRole("button", { name: "Vytvoriť účet", exact: false }).click();
  await expect(page).toHaveURL(/overenie-emailu$/); await page.getByRole("textbox", { name: "Overovací kód" }).fill("123456"); await page.getByRole("button", { name: "Overiť účet", exact: false }).click(); await expect(page).toHaveURL(/prihlasenie$/);
  expect(state.logged).toBe(false); expect(state.quotePosts).toBe(0);
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("FixturePassword123!"); await page.locator(".auth-submit").click(); await expect(page).toHaveURL(/jazda\/potvrdenie$/); expect(state.quotePosts).toBe(0);
});
test("QUOTE FIXTURE mobile quote layout remains accessible within the approved components", async ({ page }) => {
  await fixture(page, true); await page.setViewportSize({ width: 390, height: 844 }); await choose(page, true); await calculate(page).click();
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeEnabled();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  expect((await new AxeBuilder({ page }).include(".checkout-layout").analyze()).violations).toEqual([]);
});
