import { openRouteOptions } from "../fixtures/route-ui";
import { test, expect } from "@playwright/test";
import { createServer } from "node:http";
import { rideOptionsFixture } from "../fixtures/ride-options.ts";

// An isolated HTTP fixture, explicitly NOT a Spring E2E test.
test("HTTP fixture: Next proxy preserves multiple cookies, reload, refresh and cross-tab logout", async ({ page, context }) => {
  await page.route("**/map-config.json", route => route.fulfill({ json: { enabled: false } }));
  let authenticated = false;
  let rotation = 0;
  let publicCalls = 0;
  const server = createServer((req, res) => {
    res.setHeader("Content-Type", "application/json");
    res.setHeader("Cache-Control", "no-store");
    if (req.url === "/api/v1/public/ride-options") {
      publicCalls++; expect(req.method).toBe("POST");
      for (const header of ["cookie", "authorization", "x-xsrf-token"]) expect(req.headers[header]).toBeUndefined();
      let body = ""; req.on("data", chunk => { body += chunk; });
      req.on("end", () => {
        expect(JSON.parse(body)).toEqual({ pickup: { latitude: 48.1, longitude: 17.1 }, dropoff: { latitude: 48.2, longitude: 17.2 }, stops: [] });
        res.end(JSON.stringify(rideOptionsFixture()));
      }); return;
    }
    const cookie = (name: string, value: string, privateCookie = false) => `${name}=${value}; Path=/; SameSite=Lax${privateCookie ? "; HttpOnly" : ""}`;
    if (req.url?.endsWith("/csrf")) {
      res.setHeader("Set-Cookie", cookie("TAXIDO_DEV_XSRF_TOKEN", `csrf-${rotation}`));
      return res.end(JSON.stringify({ headerName: "X-XSRF-TOKEN", cookieName: "TAXIDO_DEV_XSRF_TOKEN" }));
    }
    if (req.url?.endsWith("/me")) {
      res.statusCode = authenticated ? 200 : 401;
      return res.end(JSON.stringify(authenticated ? { accountId: "11111111-1111-4111-8111-111111111111", email: "proxy@example.test", roles: ["CUSTOMER"] } : { code: "UNAUTHENTICATED" }));
    }
    if (req.headers["x-xsrf-token"] !== `csrf-${rotation}`) {
      res.statusCode = 403; return res.end(JSON.stringify({ code: "CSRF_INVALID" }));
    }
    if (req.url?.endsWith("/refresh") && !authenticated) {
      res.statusCode = 401; return res.end(JSON.stringify({ code: "INVALID_REFRESH" }));
    }
    authenticated = !req.url?.endsWith("/logout");
    rotation++;
    res.setHeader("Set-Cookie", [cookie("TAXIDO_DEV_SESSION", authenticated ? `session-${rotation}` : "", true), cookie("TAXIDO_DEV_REFRESH", authenticated ? `refresh-${rotation}` : "", true), cookie("TAXIDO_DEV_XSRF_TOKEN", "", false) + "; Max-Age=0"]);
    res.statusCode = 204; res.end();
  });
  await new Promise<void>((resolve, reject) => { server.once("error", reject); server.listen(8081, "127.0.0.1", resolve); });
  try {
    await page.goto("/prihlasenie");
    await page.getByRole("textbox", { name: "Emailová adresa" }).fill("proxy@example.test");
    await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("FixturePassword123!");
    await page.locator(".auth-submit").click();
    await expect(page).toHaveURL(/ucet$/);
    await expect(page.locator(".driverblock")).toContainText("proxy@example.test");
    const cookies = await context.cookies();
    for (const name of ["TAXIDO_DEV_SESSION", "TAXIDO_DEV_REFRESH"]) {
      const c = cookies.find((cookie) => cookie.name === name)!;
      expect(c.httpOnly).toBe(true); expect(c.path).toBe("/"); expect(c.sameSite).toBe("Lax");
    }
    expect(await page.evaluate(() => document.cookie.includes("TAXIDO_DEV_SESSION="))).toBe(false);
    await page.reload(); await expect(page.locator(".driverblock")).toContainText("proxy@example.test");
    // Real HTTP through the Next rewrite, explicit CSRF and rotation.
    const refreshed = await page.evaluate(async () => {
      await fetch("/api/v1/web/auth/csrf");
      const token = document.cookie.split("; ").find((c) => c.startsWith("TAXIDO_DEV_XSRF_TOKEN="))!.split("=")[1];
      return (await fetch("/api/v1/web/auth/refresh", { method: "POST", headers: { "X-XSRF-TOKEN": token } })).status;
    });
    expect(refreshed).toBe(204);
    await page.goto("/jazda");
    for (const [label, lat, lng] of [["vyzdvihnutia", "48.1", "17.1"], ["cieľa", "48.2", "17.2"]]) {
      await openRouteOptions(page); await page.getByText(`Zadať súradnice ${label}`, { exact: true }).click();
      await page.getByLabel(`Šírka ${label}`, { exact: true }).fill(lat); await page.getByLabel(`Dĺžka ${label}`, { exact: true }).fill(lng);
      await page.getByRole("button", { name: `Overiť súradnice ${label}`, exact: true }).click();
    }
    await page.getByRole("button", { name: "Zobraziť jazdy" }).click();
    await expect(page.locator(".vehicle-amount").first()).toHaveText("11,37 €"); expect(publicCalls).toBe(1);
    await page.goto("/ucet");
    const other = await context.newPage(); await other.goto("/ucet");
    await expect(other.locator(".driverblock")).toContainText("proxy@example.test");
    await page.getByRole("button", { name: "Odhlásenie", exact: true }).click();
    await page.getByRole("button", { name: "Odhlásiť sa" }).click();
    await expect(page).toHaveURL(/prihlasenie$/);
    await expect(other.locator(".driverblock")).toHaveCount(0);
    expect((await page.request.get("/api/v1/web/auth/me")).status()).toBe(401);
    expect((await page.request.get("/api/v1/admin/drivers")).status()).toBe(404);
    await other.close();
  } finally { await new Promise<void>((resolve) => server.close(() => resolve())); }
});
