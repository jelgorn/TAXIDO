import { test, expect, type Page } from "@playwright/test";
import { readFileSync } from "node:fs";
const fixture = JSON.parse(readFileSync(process.env.TAXIDO_NEXT_AUTH_READY!, "utf8")) as {
  backend: string; control: string; controlKey: string; password: string; accounts: Record<string, string>;
};
if (fixture.backend !== "http://127.0.0.1:18160" || fixture.control !== "http://127.0.0.1:18161") throw new Error("Wrong isolated fixture");
async function control(action: string) {
  const response = await fetch(fixture.control + "/" + action, { method: "POST", headers: { "X-Fixture-Key": fixture.controlKey } });
  if (!response.ok) throw new Error("Isolated control failed: " + action);
  return response.json() as Promise<Record<string, number>>;
}
async function login(page: Page, name = "one") {
  await page.goto("/prihlasenie");
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill(name + "@next-auth.example.test");
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill(fixture.password);
  const response = page.waitForResponse((r) => r.url().endsWith("/web/auth/login") && r.request().method() === "POST");
  await page.locator(".auth-submit").click(); expect((await response).status()).toBe(204);
  await expect(page).toHaveURL(/ucet$/);
  await expect(page.locator(".driverblock")).toContainText(name + "@next-auth.example.test");
}
async function logout(page: Page) {
  await page.getByRole("button", { name: "Odhlásenie", exact: true }).click();
  await page.getByRole("button", { name: "Odhlásiť sa" }).click();
}
test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
});
test("AUTH-01/02/03 bootstrap, real cookies, identity and reload", async ({ page, context, browser }) => {
  console.log("Live Chromium " + browser.version());
  await page.goto("/ucet"); await expect(page.locator(".driverblock")).toHaveCount(0);
  const csrf = await page.request.get("/api/v1/web/auth/csrf"); expect(csrf.status()).toBe(200);
  const metadata = await csrf.json(); expect(metadata).toEqual({ headerName: "X-XSRF-TOKEN", cookieName: "TAXIDO_DEV_XSRF_TOKEN" });
  expect(csrf.headers()["cache-control"]).toContain("no-store");
  expect((await page.request.get("/api/v1/web/auth/me")).status()).toBe(401);
  const before = (await context.cookies()).find((c) => c.name === metadata.cookieName)?.value;
  await login(page);
  const jar = await context.cookies();
  for (const name of ["TAXIDO_DEV_SESSION", "TAXIDO_DEV_REFRESH"]) {
    const cookie = jar.find((c) => c.name === name)!;
    expect(cookie.httpOnly).toBe(true); expect(cookie.path).toBe("/"); expect(cookie.sameSite).toBe("Lax"); expect(cookie.secure).toBe(false);
  }
  expect(jar.find((c) => c.name === metadata.cookieName)?.value !== before).toBe(true);
  const me = await page.request.get("/api/v1/web/auth/me"); expect(me.status()).toBe(200);
  expect(await me.json()).toMatchObject({ accountId: fixture.accounts.one, roles: ["CUSTOMER"] });
  await page.reload(); await expect(page.locator(".driverblock")).toContainText("one@next-auth.example.test");
  expect(await page.evaluate(() => /TAXIDO_DEV_(SESSION|REFRESH)=/.test(document.cookie))).toBe(false);
  expect(await page.evaluate(() => [...Object.keys(localStorage), ...Object.keys(sessionStorage)].filter((key) => key !== "taxido.privacy-notice.v1"))).toEqual([]);
  await logout(page); await expect(page).toHaveURL(/prihlasenie$/);
  expect((await page.request.get("/api/v1/web/auth/me")).status()).toBe(401);
  const oldSession = jar.find((c) => c.name === "TAXIDO_DEV_SESSION")!;
  expect((await page.request.get("/api/v1/web/auth/me", { headers: { Cookie: oldSession.name + "=" + oldSession.value } })).status()).toBe(401);
});
test("AUTH-04 access expiry, real refresh collision and revoked family", async ({ page, context }) => {
  await login(page); const other = await context.newPage(); await other.goto("/ucet");
  await expect(other.locator(".driverblock")).toContainText("one@next-auth.example.test");
  const before = (await context.cookies()).find((c) => c.name === "TAXIDO_DEV_XSRF_TOKEN")!.value;
  await control("expire"); const counts = await control("state");
  await Promise.all([page.reload(), other.reload()]);
  await expect(page.locator(".driverblock")).toContainText("one@next-auth.example.test");
  await expect(other.locator(".driverblock")).toContainText("one@next-auth.example.test");
  expect((await context.cookies()).find((c) => c.name === "TAXIDO_DEV_XSRF_TOKEN")!.value !== before).toBe(true);
  const after = await control("state"); expect(after.refreshPosts - counts.refreshPosts).toBeGreaterThanOrEqual(1); expect(after.refreshPosts - counts.refreshPosts).toBeLessThanOrEqual(2);
  await control("revoke"); const rejection = page.waitForResponse((r) => r.url().endsWith("/web/auth/refresh") && r.request().method() === "POST"); await page.reload(); expect((await rejection).status()).toBe(401); await expect(page.locator(".driverblock")).toHaveCount(0);
  expect((await page.request.get("/api/v1/web/auth/me")).status()).toBe(401);
  await other.close();
});
test("AUTH-06 invalid credentials/CSRF/foreign session and proxy scope", async ({ page, context }) => {
  await page.goto("/prihlasenie");
  const counts = await control("state");
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill("one@next-auth.example.test");
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("invalid-test-password");
  await page.locator(".auth-submit").click(); await expect(page.locator(".auth-notice")).toContainText("Prihlásenie sa nepodarilo");
  expect((await control("state")).loginPosts - counts.loginPosts).toBe(1);
  const data = { email: "one@next-auth.example.test", password: fixture.password };
  expect((await page.request.post("/api/v1/web/auth/login", { data })).status()).toBe(403);
  expect((await page.request.post("/api/v1/web/auth/login", { data, headers: { "X-XSRF-TOKEN": "invalid" } })).status()).toBe(403);
  await context.clearCookies(); await context.addCookies([{ name: "TAXIDO_DEV_SESSION", value: "foreign-invalid-session", url: "http://127.0.0.1:3002", httpOnly: true }]);
  expect((await page.request.get("/api/v1/web/auth/me")).status()).toBe(401);
  for (const path of ["/api/v1/admin/drivers", "/api/v1/drivers/me", "/api/v1/auth/login"]) expect((await page.request.get(path)).status()).toBe(404);
});
test("AUTH-05/07 delayed real identity cannot survive logout in another tab", async ({ page, context }) => {
  await login(page); const other = await context.newPage(); await other.goto("/ucet");
  await expect(other.locator(".driverblock")).toContainText("one@next-auth.example.test");
  const before = await control("state"); await control("delay-me");
  const reloading = page.reload();
  await expect.poll(async () => (await control("state")).delayed).toBeGreaterThan(before.delayed);
  await logout(other); await expect(other).toHaveURL(/prihlasenie$/);
  await reloading; await expect(page.locator(".driverblock")).toHaveCount(0);
  await page.waitForTimeout(2200); await expect(page.locator(".driverblock")).toHaveCount(0);
  expect((await page.request.get("/api/v1/web/auth/me")).status()).toBe(401);
  await other.close();
});
test("AUTH-07 account switching propagates; DRIVER does not see customer navigation", async ({ page, context }) => {
  await login(page); const other = await context.newPage(); await other.goto("/ucet");
  await expect(other.locator(".driverblock")).toContainText("one@next-auth.example.test");
  await login(page, "two"); await expect(other.locator(".driverblock")).toContainText("two@next-auth.example.test");
  await login(page, "driver"); await expect(other.locator(".driverblock")).toContainText("driver@next-auth.example.test");
  await expect(page.locator(".driverblock")).toContainText("DRIVER");
  expect((await page.request.get(fixture.backend + "/api/v1/customers/me")).status()).toBe(403);
  await expect(page.getByRole("navigation", { name: "Hlavná navigácia" }).getByRole("link", { name: "Moje jazdy" })).toHaveCount(0);
  await other.close();
});
test("AUTH-07 real backend outage and recovery", async ({ page }) => {
  await login(page, "outage"); await control("offline");
  try {await page.reload(); await expect(page.getByText("Server nie je dostupný. Skúste to znova.")).toBeVisible(); await expect(page.locator(".driverblock")).toHaveCount(0);}
  finally {await control("online");}
  await page.reload(); await expect(page.locator(".driverblock")).toContainText("outage@next-auth.example.test");
});
test("AUTH-07 lost logout response is not replayed or treated as authenticated", async ({ page }) => {
  await login(page, "uncertain"); const before = await control("state"); await control("lose-logout");
  await logout(page); await expect(page.getByText("Server nie je dostupný. Skúste to znova.")).toBeVisible();
  await expect(page.locator(".driverblock")).toHaveCount(0);
  expect((await control("state")).logoutPosts - before.logoutPosts).toBe(1);
  expect((await page.request.get("/api/v1/web/auth/me")).status()).toBe(401);
});
