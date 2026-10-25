import { test, expect, request } from '@playwright/test';
import { randomUUID } from 'node:crypto';

test.skip(process.env.TAXIDO_REAL_REGISTRATION_E2E !== 'yes', 'Opt-in disposable Spring/PostgreSQL/Mailpit registration test.');

test('real HTTP/SMTP: browser registration with existing cookies, Mailpit code, activation and password login', async ({ page, context }) => {
  const email = `i03-${randomUUID()}@example.test`, password = `I03-test-${randomUUID()}`;
  const publicCookies: boolean[] = [];
  page.on('request', req => { if (new URL(req.url()).pathname.startsWith('/api/v1/auth/')) publicCookies.push(Boolean(req.headers().cookie || req.headers().authorization)); });
  const boot = page.waitForResponse(response => new URL(response.url()).pathname === '/api/v1/web/auth/refresh');
  await page.goto('/registracia'); await boot;
  await page.getByLabel('E-mailová adresa', { exact: true }).fill(email);
  await page.getByLabel('Heslo', { exact: true }).fill(password);
  await page.getByLabel('Potvrdenie hesla').fill(password);
  await context.addCookies(['__Host-TAXIDO_SESSION', '__Host-TAXIDO_REFRESH'].map(name => ({ name, value: 'A'.repeat(43), url: 'https://127.0.0.1:5174', secure: true, httpOnly: true })));
  expect((await context.cookies()).filter(cookie => cookie.name.startsWith('__Host-TAXIDO_')).length).toBe(2);
  await page.getByRole('button', { name: 'Vytvoriť účet', exact: true }).click();
  await page.getByRole('link', { name: 'Pokračovať na overenie' }).click();
  const mailpit = await request.newContext({ baseURL: 'http://127.0.0.1:18049' });
  try {
    let id = '';
    await expect.poll(async () => {
      const response = await mailpit.get('/api/v1/messages');
      if (response.status() !== 200) return false;
      const box = await response.json() as { messages: { ID: string; To: { Address: string }[] }[] };
      id = box.messages.find(message => message.To.some(recipient => recipient.Address === email))?.ID ?? '';
      return Boolean(id);
    }, { timeout: 15000 }).toBe(true);
    const message = await (await mailpit.get(`/api/v1/message/${id}`)).json() as { Text: string; HTML: string; Subject: string };
    expect(message.Subject === 'TAXIDO – Overenie e-mailovej adresy').toBe(true);
    expect(message.HTML.includes('#F97848') && message.Text.includes('10 minút')).toBe(true);
    const proof = message.Text.match(/^([0-9]{6})\r?$/m)?.[1] ?? '';
    expect(/^[0-9]{6}$/.test(proof)).toBe(true);
    await page.getByLabel('Overovací kód', { exact: true }).fill(proof);
    const verifiedResponse = page.waitForResponse(response => new URL(response.url()).pathname === '/api/v1/auth/verify-email');
    await page.getByRole('button', { name: 'Overiť e-mail', exact: true }).click();
    const verified = await verifiedResponse; expect(verified.status()).toBe(204); expect(verified.headers()['set-cookie']).toBeUndefined();
    await expect(page.getByRole('status').filter({ hasText: 'úspešne overený' })).toBeVisible();
    expect(publicCookies).toEqual([false, false]);
    expect((await page.request.get('/api/v1/web/auth/me')).status()).toBe(401);
    const repeat = await mailpit.post(`${process.env.TAXIDO_REAL_E2E_ORIGIN}/api/v1/auth/verify-email`, { data: { email, code: proof }, ignoreHTTPSErrors: true });
    expect(repeat.status()).toBe(400);
    expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
    await page.getByRole('link', { name: 'Prejsť na prihlásenie' }).click();
    await page.getByLabel('Email', { exact: true }).fill(email); await page.getByLabel('Heslo', { exact: true }).fill(password);
    await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click();
    await expect(page.locator('.auth-identity')).toHaveText(email);
    const identity = await (await page.request.get('/api/v1/web/auth/me')).json() as { roles: string[] };
    expect(identity.roles).toEqual(['CUSTOMER']);
    await page.getByRole('button', { name: 'Odhlásiť sa', exact: true }).click();
    await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeEnabled();
  } finally { await mailpit.dispose(); }
});
