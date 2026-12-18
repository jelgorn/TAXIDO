import { test, expect, type Page } from "@playwright/test";
import { readFileSync } from "node:fs";
import { join } from "node:path";
const fixture = JSON.parse(readFileSync(process.env.TAXIDO_NEXT_AUTH_READY!, "utf8")) as {
  backend: string; control: string; controlKey: string; password: string; accounts: Record<string, string>;
};
if (fixture.backend !== "http://127.0.0.1:18160" || fixture.control !== "http://127.0.0.1:18161") throw new Error("Wrong isolated fixture");
async function control(action: string) {
  const response = await fetch(fixture.control + "/" + action, { method: "POST", headers: { "X-Fixture-Key": fixture.controlKey } });
  if (!response.ok) throw new Error("Fixture control failed");
  return response.json() as Promise<Record<string, number>>;
}
async function login(page: Page, name: string) {
  await page.goto("/prihlasenie");
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill(name + "@next-auth.example.test");
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill(fixture.password);
  const reply = page.waitForResponse((r) => r.url().endsWith("/web/auth/login") && r.request().method() === "POST");
  await page.locator(".auth-submit").click();
  const response = await reply; expect(response.status()).toBe(204);
  await expect(page.locator(".driverblock")).toContainText(name + "@next-auth.example.test");
  return response;
}
test.beforeEach(async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
});
test("HTTPS landing, assets, navigation/reload and disabled Google", async ({ page }) => {
  const insecure: string[] = [], errors: string[] = [];
  page.on("request", (request) => { if (request.url().startsWith("http:")) insecure.push(new URL(request.url()).pathname); });
  page.on("pageerror", (error) => errors.push(error.name));
  page.on("response", (response) => { if (response.url().includes("/_next/") && response.status() >= 400) errors.push("asset-response"); });
  await page.goto("/"); await expect(page.locator("h1")).toBeVisible();
  await expect.poll(() => page.locator("img").first().evaluate((image) => image instanceof HTMLImageElement && image.complete && image.naturalWidth > 0)).toBe(true);
  await page.getByRole("link", { name: "Prihlásiť sa", exact: true }).first().click();
  await expect(page).toHaveURL(/prihlasenie$/); await page.reload();
  await expect(page.locator(".auth-submit")).toBeVisible();
  const rsc = await page.request.get("/ucet?_rsc=https-gate", { headers: { RSC: "1" } });
  expect(rsc.status()).toBe(200); expect(rsc.headers()["content-type"]).toContain("text/x-component");
  expect((await rsc.body()).byteLength).toBeGreaterThan(0);
  const google = await page.request.get("/api/v1/web/auth/google"); expect(google.status()).toBe(200);
  expect((await google.json()).enabled).toBe(false);
  await page.getByRole("button", { name: "Google", exact: true }).click();
  await expect(page.locator(".auth-notice")).toContainText("nie je na serveri nakonfigurované");
  expect(insecure).toEqual([]); expect(errors).toEqual([]);
});
test("production cookies survive TLS termination, real refresh rotates credentials", async ({ page, context }) => {
  await page.goto("/prihlasenie");
  const csrf = await page.request.get("/api/v1/web/auth/csrf");
  expect(await csrf.json()).toEqual({ headerName: "X-XSRF-TOKEN", cookieName: "__Host-XSRF-TOKEN" });
  expect(csrf.headers()["cache-control"]).toContain("no-store");
  const response = await login(page, "one");
  const headers = await response.headersArray();
  for (const name of ["__Host-TAXIDO_SESSION", "__Host-TAXIDO_REFRESH"]) {
    const header = headers.find((h) => h.name.toLowerCase() === "set-cookie" && h.value.startsWith(name + "="));
    expect(!!header).toBe(true);
    expect(!!header && /;\s*Secure/i.test(header.value) && /;\s*HttpOnly/i.test(header.value) && /;\s*Path=\//i.test(header.value) && /;\s*SameSite=Lax/i.test(header.value) && !/;\s*Domain=/i.test(header.value)).toBe(true);
  }
  const before = await context.cookies();
  for (const name of ["__Host-TAXIDO_SESSION", "__Host-TAXIDO_REFRESH", "__Host-XSRF-TOKEN"]) {
    const cookie = before.find((c) => c.name === name)!;
    expect(!!cookie && cookie.secure && cookie.path === "/" && cookie.sameSite === "Lax" && cookie.domain === "127.0.0.1").toBe(true);
    expect(cookie.httpOnly).toBe(name !== "__Host-XSRF-TOKEN");
  }
  expect(await page.evaluate(() => document.cookie.includes("__Host-XSRF-TOKEN="))).toBe(true);
  expect(await page.evaluate(() => /__Host-TAXIDO_(SESSION|REFRESH)=/.test(document.cookie))).toBe(false);
  const me = await page.request.get("/api/v1/web/auth/me");
  expect((await me.json()).accountId).toBe(fixture.accounts.one); expect(me.headers()["cache-control"]).toContain("no-store");
  await control("expire"); const rotated = page.waitForResponse((r) => r.url().endsWith("/web/auth/refresh") && r.request().method() === "POST");
  await page.reload(); expect((await rotated).status()).toBe(204);
  await expect(page.locator(".driverblock")).toContainText("one@next-auth.example.test");
  const after = await context.cookies();
  for (const name of ["__Host-TAXIDO_SESSION", "__Host-TAXIDO_REFRESH", "__Host-XSRF-TOKEN"]) expect(after.find((c) => c.name === name)?.value !== before.find((c) => c.name === name)?.value).toBe(true);
  const storage = await page.evaluate(() => ({ local: Object.entries(localStorage), session: Object.keys(sessionStorage) }));
  expect(storage.session).toEqual([]);
  expect(storage.local.map(([key]) => key).sort()).toEqual(["taxido.privacy-notice.v1", "taxido.web-refresh-revision.v1"]);
  expect(storage.local.find(([key]) => key === "taxido.web-refresh-revision.v1")?.[1]).toMatch(/^[a-f0-9-]{36}$/);
  expect([...before, ...after].every(cookie => !JSON.stringify(storage).includes(cookie.value))).toBe(true);
});
test("edge overwrites spoofed forwarding, denies foreign origins/oversize and keeps allowlist", async ({ page }) => {
  const spoofed = await page.request.get("/api/v1/web/auth/csrf", { headers: { Forwarded: "for=203.0.113.10;proto=http;host=evil.example", "X-Forwarded-Proto": "http", "X-Forwarded-Host": "evil.example", "X-Forwarded-Port": "81", "X-Forwarded-For": "203.0.113.10", "X-Real-IP": "203.0.113.10" } });
  expect(spoofed.status()).toBe(200);
  expect(spoofed.headers()["x-fixture-scheme"]).toBe("https");
  expect(spoofed.headers()["x-fixture-host"]).toBe("127.0.0.1");
  expect(spoofed.headers()["x-fixture-port"]).toBe("8443");
  expect(spoofed.headers()["x-fixture-remote"]).toBe("127.0.0.1");
  expect(spoofed.headers()["access-control-allow-origin"]).toBeUndefined();
  await page.request.get("/prihlasenie?code=fixture-log-marker&state=fixture-state-marker");
  const log = readFileSync(join(process.env.TAXIDO_NEXT_AUTH_PRIVATE!, "access.log"), "utf8");
  expect(log.includes("fixture-log-marker") || log.includes("fixture-state-marker") || log.includes(fixture.password)).toBe(false);
  const redirect = await page.request.get("http://127.0.0.1:8088/prihlasenie", { maxRedirects: 0 });
  expect(redirect.status()).toBe(308); expect(redirect.headers().location).toBe("https://127.0.0.1:8443/prihlasenie");
  expect((await page.request.get("/api/v1/web/auth/me", { headers: { Origin: "https://evil.example" } })).status()).toBe(403);
  expect((await page.request.post("/api/v1/web/auth/login", { data: "x".repeat(66000) })).status()).toBe(413);
  expect(await page.request.get("/", { headers: { Host: "evil.example" } }).then((response) => response.status() >= 400, () => true)).toBe(true);
  expect((await page.request.post("/api/v1/web/auth/login", { data: { email: "driver@next-auth.example.test", password: fixture.password } })).status()).toBe(403);
  for (const path of ["/api/v1/admin/drivers", "/api/v1/drivers/me", "/api/v1/bookings/example/driver-location", "/actuator/health", "/api/v1/auth/login"]) expect((await page.request.get(path)).status()).toBe(404);
  const before = await control("state");
  await page.goto("/prihlasenie");
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill("driver@next-auth.example.test");
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("invalid-password");
  await page.locator(".auth-submit").click(); await expect(page.locator(".auth-notice")).toContainText("Prihlásenie sa nepodarilo");
  expect((await control("state")).loginPosts - before.loginPosts).toBe(1);
});
test("logout revokes original secure credentials and cannot restore the account", async ({ page, context }) => {
  await login(page, "two"); const before = await context.cookies();
  await page.getByRole("button", { name: "Odhlásenie", exact: true }).click();
  const reply = page.waitForResponse((r) => r.url().endsWith("/web/auth/logout") && r.request().method() === "POST");
  await page.getByRole("button", { name: "Odhlásiť sa" }).click(); expect((await reply).status()).toBe(204);
  await expect(page).toHaveURL(/prihlasenie$/);
  const cookie = before.find((c) => c.name === "__Host-TAXIDO_SESSION")!;
  expect((await page.request.get("/api/v1/web/auth/me", { headers: { Cookie: cookie.name + "=" + cookie.value } })).status()).toBe(401);
  await context.addCookies(before); await control("expire");
  const rejected = page.waitForResponse((r) => r.url().endsWith("/web/auth/refresh") && r.request().method() === "POST");
  await page.goto("/ucet"); await page.reload(); expect((await rejected).status()).toBe(401);
  await expect(page.locator(".driverblock")).toHaveCount(0);
});

test("two HTTPS tabs revalidate the same account with one real rotation and preserve a dirty profile", async ({ page, context }) => {
  await login(page, "one");
  const peer = await context.newPage();
  await peer.goto("/ucet");
  await expect(peer.locator(".driverblock")).toContainText("one@next-auth.example.test");
  const draft = page.getByRole("textbox", { name: "Meno", exact: true });
  await draft.fill("Rozpracovaný profil");
  const before = await control("expire");
  const verified = [page, peer].map(tab => tab.waitForResponse(r => r.url().endsWith("/web/auth/me") && r.status() === 200));
  await Promise.all([page, peer].map(tab => tab.evaluate(() => window.dispatchEvent(new Event("focus")))));
  await Promise.all(verified);
  await expect(draft).toHaveValue("Rozpracovaný profil");
  expect((await control("state")).refreshPosts - before.refreshPosts).toBe(1);
  const identity = await peer.request.get("/api/v1/web/auth/me");
  expect((await identity.json()).accountId).toBe(fixture.accounts.one);
});

test("two HTTPS tabs recover real data GET 401s with one Spring rotation", async ({ page, context }) => {
  await login(page, "two");
  await page.getByLabel("Meno", { exact: true }).fill("Test");
  await page.getByLabel("Priezvisko").fill("Profil");
  await page.getByRole("button", { name: "Kontaktné údaje", exact: true }).click();
  await page.getByLabel("Telefónne číslo").fill("+421900123456");
  const created = page.waitForResponse(r => r.url().endsWith("/api/v1/customers/me") && r.request().method() === "POST");
  await page.getByRole("button", { name: "Uložiť zmeny" }).click();
  expect((await created).status()).toBe(201);

  const peer = await context.newPage();
  const before = await control("state");
  let intercepted = 0, rejected = 0;
  let release!: () => void;
  const expired = new Promise<void>(resolve => { release = resolve; });
  await context.route("**/api/v1/customers/me", async route => {
    if (++intercepted <= 2) {
      if (intercepted === 2) {
        try { await control("expire"); } finally { release(); }
      }
      await expired;
    }
    await route.continue();
  });
  context.on("response", response => {
    if (response.url().endsWith("/api/v1/customers/me") && response.status() === 401) rejected++;
  });
  await Promise.all([page.goto("/ucet"), peer.goto("/ucet")]);
  for (const tab of [page, peer]) await expect(tab.getByRole("textbox", { name: "Meno", exact: true })).toHaveValue("Test");
  expect(rejected).toBe(2); expect(intercepted).toBe(4);
  expect((await control("state")).refreshPosts - before.refreshPosts).toBe(1);
});
