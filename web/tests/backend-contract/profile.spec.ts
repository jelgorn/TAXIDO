import { test, expect, type Page, type Route } from "@playwright/test";
const accountId = "11111111-1111-4111-8111-111111111111";
const profile = { accountId, customerId: "22222222-2222-4222-8222-222222222222", firstName: "Ján", lastName: "Novák", phoneNumber: "+421900123456", preferredLanguage: "sk", createdAt: "2026-11-01T12:00:00Z", updatedAt: "2026-11-01T12:00:00Z" };
async function fixture(page: Page, initial: typeof profile | null = profile) {
  const state = { profile: initial, accountId, roles: ["CUSTOMER"], reads: 0, writes: [] as { method: string; body: Record<string, string> }[], fail: 0, uncertain: false,
    pending: null as Route | null, hold: "", refreshes: 0, expire: false, authFail: 0 };
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
  await page.route("**/api/v1/**", async (route) => {
    const req = route.request(), path = new URL(req.url()).pathname;
    if (path.endsWith("/csrf")) return route.fulfill({ json: { headerName: "X-XSRF-TOKEN", cookieName: "X" }, headers: { "Set-Cookie": "X=csrf; Path=/; SameSite=Lax" } });
    if (path === "/api/v1/web/auth/me") return state.authFail
      ? route.fulfill({ status: state.authFail, json: { code: "UNAVAILABLE" } })
      : route.fulfill({ json: { accountId: state.accountId, email: "profile@example.test", roles: state.roles } });
    if (path.endsWith("/refresh")) { state.refreshes++; return route.fulfill({ status: 204 }); }
    if (path !== "/api/v1/customers/me") return route.fulfill({ status: 204 });
    if (req.method() === "GET") {
      state.reads++;
      if (state.hold === "GET") { state.pending = route; return; }
      if (state.expire) { state.expire = false; return route.fulfill({ status: 401, json: { code: "EXPIRED" } }); }
      if (state.fail) return route.fulfill({ status: state.fail, json: { code: "UNAVAILABLE" } });
      return state.profile ? route.fulfill({ json: state.profile }) : route.fulfill({ status: 404, json: { code: "CUSTOMER_NOT_FOUND" } });
    }
    expect(req.headers()["x-xsrf-token"]).toBe("csrf"); expect(req.headers().authorization).toBeUndefined();
    const body = req.postDataJSON(); state.writes.push({ method: req.method(), body });
    if (state.hold === "PATCH") { state.pending = route; return; }
    if (state.fail) return route.fulfill({ status: state.fail, json: { code: "CSRF_INVALID" } });
    state.profile = { ...profile, ...state.profile, ...body };
    if (state.uncertain) return route.abort("failed");
    return route.fulfill({ status: req.method() === "POST" ? 201 : 200, json: state.profile });
  });
  return state;
}
const firstName = (page: Page) => page.getByRole("textbox", { name: "Meno", exact: true });
const save = (page: Page) => page.getByRole("button", { name: "Uložiť zmeny" });
async function tab(page: Page, name: string) { await page.getByRole("button", { name, exact: true }).click(); }
async function invalidate(page: Page, kind = "logout") { await page.evaluate((kind) => { const c = new BroadcastChannel("taxido-web-session"); c.postMessage(kind); c.close(); }, kind); }

test("PROFILE real fields, read-only identity, draft across tabs, changed-only PATCH and non-persistent toggles", async ({ page }) => {
  const state = await fixture(page); await page.goto("/ucet"); await expect(firstName(page)).toHaveValue("Ján");
  await save(page).click(); await expect(page.locator(".status")).toContainText("Žiadne zmeny"); expect(state.writes).toHaveLength(0);
  await firstName(page).fill("  Peter  "); await tab(page, "Kontaktné údaje");
  await expect(page.getByRole("textbox", { name: "Email", exact: true })).toHaveAttribute("readonly", "");
  await page.getByRole("textbox", { name: "Telefónne číslo" }).fill("+421900999999");
  await tab(page, "Osobné údaje"); await expect(firstName(page)).toHaveValue("  Peter  "); await save(page).click();
  await expect(page.locator(".status")).toContainText("potvrdený serverom");
  expect(state.writes).toEqual([{ method: "PATCH", body: { firstName: "Peter", phoneNumber: "+421900999999" } }]);
  await tab(page, "Nastavenia"); await expect(page.getByText("Rozhranie zostáva v slovenčine.", { exact: false })).toBeVisible();
  await expect(page.getByLabel("Novinky a ponuky")).toHaveCount(0); await page.getByLabel("Preferovaný jazyk").selectOption("en");
  await page.getByRole("button", { name: "Uložiť nastavenia" }).click();
  await expect(page.locator(".status")).toContainText("potvrdený serverom"); expect(state.writes[1].body).toEqual({ preferredLanguage: "en" });
  await page.reload(); await tab(page, "Kontaktné údaje"); await expect(page.getByLabel("Telefónne číslo")).toHaveValue("+421900999999");
  expect(await page.evaluate(() => [...Object.keys(localStorage), ...Object.keys(sessionStorage)])).toEqual(["taxido.privacy-notice.v1"]);
});
test("PROFILE missing 404 explicit create, required data from both tabs and validation", async ({ page }) => {
  const state = await fixture(page, null); await page.goto("/ucet"); await expect(page.locator(".status")).toContainText("Profil ešte nemáte");
  await firstName(page).fill("Eva"); await page.getByLabel("Priezvisko").fill("Malá"); await save(page).click();
  await expect(page.locator(".status")).toContainText("E.164"); expect(state.writes).toHaveLength(0);
  await tab(page, "Kontaktné údaje"); await page.getByLabel("Telefónne číslo").fill("0900123456"); await save(page).click();
  await expect(page.locator(".status")).toContainText("E.164");
  await page.getByLabel("Telefónne číslo").fill("+421900123456"); await save(page).click(); await expect(page.locator(".status")).toContainText("potvrdený serverom");
  expect(state.writes).toEqual([{ method: "POST", body: { firstName: "Eva", lastName: "Malá", phoneNumber: "+421900123456", preferredLanguage: "sk" } }]);
});
test("PROFILE recovery from 401 and browser navigation return retain authority", async ({ page }) => {
  const state = await fixture(page); state.expire = true; await page.goto("/ucet");
  await expect(firstName(page)).toHaveValue("Ján"); expect(state.refreshes).toBe(1);
  await page.getByRole("link", { name: "TAXIDO – úvod", exact: true }).first().click(); await expect(page).toHaveURL("/");
  await page.goBack(); await expect(page).toHaveURL(/ucet$/); await expect(firstName(page)).toHaveValue("Ján");
});
test("PROFILE rejects stale GET/account mismatch, DRIVER and backend outage without demo fallback", async ({ page }) => {
  const state = await fixture(page); state.hold = "GET"; await page.goto("/ucet");
  await expect.poll(() => !!state.pending).toBe(true); await invalidate(page);
  await expect(firstName(page)).toHaveCount(0); await state.pending!.fulfill({ json: profile }).catch(() => {});
  await expect(firstName(page)).toHaveCount(0);
  state.hold = ""; state.accountId = profile.customerId; await page.reload(); await expect(page.locator(".status")).toContainText("neplatný profil"); await expect(firstName(page)).toHaveValue("");
  state.roles = ["DRIVER"]; await page.reload(); await expect(page.locator(".status")).toContainText("zamietnuté"); await expect(save(page)).toBeDisabled();
  state.roles = ["CUSTOMER"]; state.fail = 503; await page.reload(); await expect(page.locator(".status")).toContainText("Server nie je dostupný"); await expect(firstName(page)).toHaveValue("");
});
test("PROFILE multiple submits, stale PATCH after logout, CSRF rejection and uncertain write reconciliation", async ({ page }) => {
  const state = await fixture(page); await page.goto("/ucet"); await expect(firstName(page)).toHaveValue("Ján");
  state.hold = "PATCH"; await firstName(page).fill("Private A"); await save(page).click();
  await expect(save(page)).toBeDisabled(); await page.locator("form").evaluate((form) => { form.dispatchEvent(new Event("submit", { bubbles: true, cancelable: true })); });
  await expect.poll(() => state.writes.length).toBe(1); await invalidate(page);
  await expect(firstName(page)).toHaveCount(0); await state.pending!.fulfill({ json: { ...profile, firstName: "Private A" } }).catch(() => {});
  state.hold = ""; await page.reload(); await expect(firstName(page)).toHaveValue("Ján");
  state.fail = 403; await firstName(page).fill("Peter"); await save(page).click(); await expect(page.locator(".status")).toContainText("CSRF");
  state.fail = 0; await page.reload(); await expect(firstName(page)).toHaveValue("Ján");
  state.uncertain = true; await firstName(page).fill("Eva"); const before = state.writes.length; await save(page).click();
  await expect(page.locator(".status")).toContainText("overené novým načítaním"); expect(state.writes.length - before).toBe(1); await expect(firstName(page)).toHaveValue("Eva");
});
test("PROFILE switching to account B discards A's delayed PATCH and private draft", async ({ page }) => {
  const state = await fixture(page); await page.goto("/ucet"); await expect(firstName(page)).toHaveValue("Ján");
  state.hold = "PATCH"; await firstName(page).fill("Private A"); await save(page).click(); await expect.poll(() => !!state.pending).toBe(true);
  const old = state.pending!; state.hold = ""; state.accountId = profile.customerId; state.profile = { ...profile, accountId: state.accountId, firstName: "Account B" };
  await invalidate(page, "changed"); await expect(firstName(page)).toHaveValue("Account B");
  await old.fulfill({ json: { ...profile, firstName: "Private A" } }).catch(() => {}); await expect(firstName(page)).toHaveValue("Account B");
});

test("PROFILE same-account focus preserves a dirty draft and never duplicates a pending save", async ({ page }) => {
  const state = await fixture(page); await page.goto("/ucet");
  await expect(firstName(page)).toHaveValue("Ján");
  await firstName(page).fill("Rozpracované meno");
  const verification = page.waitForResponse(r => r.url().endsWith("/web/auth/me"));
  await page.evaluate(() => window.dispatchEvent(new Event("focus")));
  expect((await verification).status()).toBe(200);
  await expect(firstName(page)).toHaveValue("Rozpracované meno");
  expect(state.reads).toBe(1); expect(state.refreshes).toBe(0);
  state.hold = "PATCH"; await save(page).click(); await expect.poll(() => !!state.pending).toBe(true);
  await page.evaluate(() => window.dispatchEvent(new Event("focus")));
  await expect(save(page)).toBeDisabled();
  await state.pending!.fulfill({ json: { ...profile, firstName: "Rozpracované meno" } });
  await expect(page.getByText("Profil bol potvrdený serverom.")).toBeVisible();
  expect(state.writes).toEqual([{ method: "PATCH", body: { firstName: "Rozpracované meno" } }]);
  expect(state.refreshes).toBe(0);
});

test("PROFILE suspends private UI on failed verification and restores only the same account's dirty draft", async ({ page }) => {
  const state = await fixture(page); await page.goto("/ucet");
  await expect(firstName(page)).toHaveValue("Ján");
  await firstName(page).fill("Súkromný draft");
  state.authFail = 503;
  await page.evaluate(() => window.dispatchEvent(new Event("focus")));
  await expect(page.getByText("Server nie je dostupný. Skúste to znova.", { exact: true })).toBeVisible();
  await expect(firstName(page)).toHaveCount(0); await expect(save(page)).toHaveCount(0);
  state.authFail = 0;
  await page.getByRole("button", { name: "Obnoviť pripojenie" }).click();
  await expect(firstName(page)).toHaveValue("Súkromný draft");
  expect(state.writes).toHaveLength(0); expect(state.refreshes).toBe(0);
});
