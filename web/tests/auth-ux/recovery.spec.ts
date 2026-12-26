import { test, expect } from "@playwright/test";
import { readFileSync } from "node:fs";
import { randomUUID } from "node:crypto";

test("real SMTP reset fragment, web fallback, session revocation and replay recovery", async ({ page, request }) => {
  test.skip(!process.env.TAXIDO_AUTH_UX_READY || !process.env.TAXIDO_AUTH_UX_WEB_ORIGIN, "Explicit isolated fixture and local Next origin required");
  const fixture = JSON.parse(readFileSync(process.env.TAXIDO_AUTH_UX_READY!, "utf8"));
  const web = new URL(process.env.TAXIDO_AUTH_UX_WEB_ORIGIN!);
  if (!["127.0.0.1", "localhost"].includes(web.hostname) || web.pathname !== "/"
      || !["http:", "https:"].includes(web.protocol) || web.username || web.password || web.search || web.hash
      || fixture.apiOrigin !== "http://127.0.0.1:18140" || fixture.controlOrigin !== "http://127.0.0.1:18174")
    throw new Error("Isolated loopback origins required");
  const email = `auth-ux-web-${randomUUID()}@example.test`, password = `${randomUUID()}-AuthUx`;
  let stage = "registration";
  try {
    const started = await request.post(`${fixture.apiOrigin}/api/v1/auth/registration`, { data: { email } });
    expect(started.status()).toBe(202);
    const { registrationToken } = await started.json();
    async function proof(purpose: string): Promise<string> {
      const response = await request.post(`${fixture.controlOrigin}/mail`, {
        headers: { "X-Fixture-Key": fixture.controlKey }, data: { email, purpose },
      });
      expect(response.status()).toBe(200);
      return (await response.json()).proof;
    }
    const verified = await request.post(`${fixture.apiOrigin}/api/v1/auth/registration/verify`, { data: { registrationToken, email, code: await proof("verification") } });
    expect(verified.status()).toBe(200);
    const { completionToken } = await verified.json();
    expect((await request.post(`${fixture.apiOrigin}/api/v1/auth/registration/complete`, { data: { registrationToken, completionToken, email, password } })).status()).toBe(200);
    const session = await request.post(`${fixture.apiOrigin}/api/v1/auth/login`, { data: { email, password } });
    expect(session.status()).toBe(200);
    const old = await session.json();
    stage = "forgot-password";
    await page.goto(`${web.origin}/obnova-hesla`);
    await page.getByLabel("Emailová adresa", { exact: true }).fill(email);
    await page.getByRole("button", { name: "Obnoviť heslo", exact: true }).click();
    const delivered = new URL(await proof("reset"));
    expect(delivered.origin).toBe("https://sandbox.taxido.eu");
    expect(delivered.pathname).toBe("/nove-heslo");
    stage = "reset-fragment";
    await page.goto(`${web.origin}${delivered.pathname}${delivered.hash}`);
    await expect.poll(() => new URL(page.url()).hash).toBe("");
    expect(new URL(page.url()).search).toBe("");
    const replacement = `${password}-Changed`;
    await page.getByLabel("Nové heslo", { exact: true }).fill(replacement);
    await page.getByLabel("Potvrdenie hesla", { exact: true }).fill(replacement);
    await page.getByRole("button", { name: "Uložiť nové heslo", exact: true }).click();
    await expect(page.getByText("Heslo bolo zmenené. Prihláste sa novým heslom.", { exact: true })).toBeVisible();
    stage = "revocation";
    expect((await request.get(`${fixture.apiOrigin}/api/v1/auth/me`, { headers: { Authorization: `Bearer ${old.accessToken}` } })).status()).toBe(401);
    expect((await request.post(`${fixture.apiOrigin}/api/v1/auth/refresh`, { data: { refreshToken: old.refreshToken } })).status()).toBe(401);
    expect((await request.post(`${fixture.apiOrigin}/api/v1/auth/login`, { data: { email, password } })).status()).toBe(401);
    expect((await request.post(`${fixture.apiOrigin}/api/v1/auth/login`, { data: { email, password: replacement } })).status()).toBe(200);
    stage = "replay";
    await page.goto(`${web.origin}${delivered.pathname}${delivered.hash}`);
    await page.getByLabel("Nové heslo", { exact: true }).fill(`${replacement}-Again`);
    await page.getByLabel("Potvrdenie hesla", { exact: true }).fill(`${replacement}-Again`);
    await page.getByRole("button", { name: "Uložiť nové heslo", exact: true }).click();
    await page.getByRole("button", { name: "Vyžiadať nový odkaz", exact: true }).click();
    await expect(page.getByRole("button", { name: "Obnoviť heslo", exact: true })).toBeVisible();
  } catch {
    // URLs, locators and HTTP bodies may contain credentials. Keep the public failure bounded.
    throw new Error(`AUTH_UX browser failure at ${stage}; private diagnostics omitted`);
  }
});
