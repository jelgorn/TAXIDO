import { test, expect, type Page } from "@playwright/test";
import { readFileSync } from "node:fs";
const fixture = JSON.parse(readFileSync(process.env.TAXIDO_NEXT_AUTH_READY!, "utf8")) as { backend: string; password: string; accounts: Record<string, string> };
if (fixture.backend !== "http://127.0.0.1:18160") throw new Error("Wrong isolated fixture");
const path = "/api/v1/customers/me";
async function login(page: Page, name: string) {
  await page.goto("/prihlasenie"); await page.getByLabel("Emailová adresa").fill(name + "@next-auth.example.test");
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill(fixture.password);
  await page.locator(".auth-submit").click(); await expect(page).toHaveURL(/ucet$/);
  await expect(page.locator(".driverblock")).toContainText(name + "@next-auth.example.test");
}
test("PROFILE-LIVE real create/get/reload/PATCH, CSRF, logout and account isolation", async ({ page, context }) => {
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
  await login(page, "profile-one");
  const missing = await page.request.get(path); expect(missing.status()).toBe(404); expect((await missing.json()).code).toBe("CUSTOMER_NOT_FOUND");
  await expect(page.locator(".status")).toContainText("Profil ešte nemáte");
  await page.getByLabel("Meno", { exact: true }).fill("  Ľubomír  "); await page.getByLabel("Priezvisko").fill("Novák");
  await page.getByRole("button", { name: "Kontaktné údaje", exact: true }).click(); await page.getByLabel("Telefónne číslo").fill("+421900123456");
  const created = page.waitForResponse((r) => r.url().endsWith(path) && r.request().method() === "POST");
  await page.getByRole("button", { name: "Uložiť zmeny" }).click(); expect((await created).status()).toBe(201);
  await expect(page.locator(".status")).toContainText("potvrdený serverom");
  const get = await page.request.get(path); expect(get.status()).toBe(200); expect(get.headers()["cache-control"]).toContain("no-store");
  const original = await get.json(); expect(original).toMatchObject({ accountId: fixture.accounts["profile-one"], firstName: "Ľubomír", phoneNumber: "+421900123456", preferredLanguage: "sk" });
  await page.reload(); await expect(page.getByLabel("Meno", { exact: true })).toHaveValue("Ľubomír");
  await page.getByLabel("Meno", { exact: true }).fill("Eva"); await page.getByRole("button", { name: "Kontaktné údaje", exact: true }).click();
  await page.getByLabel("Telefónne číslo").fill("+421900999999");
  const patch = page.waitForResponse((r) => r.url().endsWith(path) && r.request().method() === "PATCH");
  await page.getByRole("button", { name: "Uložiť zmeny" }).click(); const updated = await patch; expect(updated.status()).toBe(200);
  expect(updated.request().postDataJSON()).toEqual({ firstName: "Eva", phoneNumber: "+421900999999" });
  await expect(page.locator(".status")).toContainText("potvrdený serverom");
  const persisted = await (await page.request.get(path)).json(); expect(persisted).toMatchObject({ firstName: "Eva", phoneNumber: "+421900999999", customerId: original.customerId, accountId: original.accountId, createdAt: original.createdAt });
  // Existing POST semantics return the stored profile without overwriting it.
  const csrf = (await context.cookies()).find((c) => c.name === "TAXIDO_DEV_XSRF_TOKEN")!.value;
  const again = await page.request.post(path, { headers: { "X-XSRF-TOKEN": csrf }, data: { firstName: "Different", lastName: "Name", phoneNumber: "+421900111111", preferredLanguage: "en" } });
  expect(again.status()).toBe(200); expect(await again.json()).toEqual(persisted);
  for (const headers of [{}, { "X-XSRF-TOKEN": "invalid" }] as Record<string, string>[]) {
    expect((await page.request.patch(path, { headers, data: { firstName: "Forbidden" } })).status()).toBe(403);
    expect((await page.request.post(path, { headers, data: { firstName: "Forbidden", lastName: "Name", phoneNumber: "+421900111111" } })).status()).toBe(403);
  }
  const other = await context.newPage(); await other.goto("/ucet"); await expect(other.getByLabel("Meno", { exact: true })).toHaveValue("Eva");
  await page.getByRole("button", { name: "Odhlásenie", exact: true }).click(); await page.getByRole("button", { name: "Odhlásiť sa" }).click();
  await expect(page).toHaveURL(/prihlasenie$/); await expect(other.locator(".driverblock")).toHaveCount(0);
  expect((await page.request.get(path)).status()).toBe(401);
  await login(page, "profile-two"); await expect(page.locator(".status")).toContainText("Profil ešte nemáte");
  await expect(page.getByLabel("Meno", { exact: true })).toHaveValue(""); expect((await page.request.get(path)).status()).toBe(404);
  await expect(other.getByLabel("Meno", { exact: true })).toHaveValue("");
  await login(page, "driver"); await expect(page.locator(".status")).toContainText("zamietnuté");
  expect((await page.request.get(path)).status()).toBe(403); await other.close();
});
