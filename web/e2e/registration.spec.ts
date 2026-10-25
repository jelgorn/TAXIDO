import { test, expect, type Page } from '@playwright/test';
import AxeBuilder from '@axe-core/playwright';
import { mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { authFixture } from './helpers/auth';

const evidence = fileURLToPath(new URL('../../docs/product/web-registration-evidence/', import.meta.url));
test.beforeAll(async () => { await mkdir(evidence, { recursive: true }); });
async function fixture(page: Page, status = 202) {
  await authFixture(page);
  const calls: { path: string; body: Record<string, string>; cookie?: string }[] = [];
  await page.route('**/api/v1/auth/**', async route => {
    const request = route.request(); const path = new URL(request.url()).pathname;
    calls.push({ path, body: request.postDataJSON() as Record<string, string>, cookie: request.headers().cookie });
    if (status === 0) return route.abort('failed');
    if (status >= 400) return route.fulfill({ status, json: { status, code: status === 400 ? path.endsWith('/verify-email') ? 'INVALID_VERIFICATION' : 'INVALID_REQUEST' : 'HTTP_ERROR', message: 'private server message' } });
    if (path.endsWith('/verify-email')) return route.fulfill({ status: 204 });
    return route.fulfill({ status: 202, json: { message: 'Neutral response' } });
  });
  return calls;
}
async function registration(page: Page) {
  await page.getByLabel('E-mailová adresa', { exact: true }).fill('new@example.test');
  await page.getByLabel('Heslo', { exact: true }).fill('synthetic-registration-password');
  await page.getByLabel('Potvrdenie hesla').fill('synthetic-registration-password');
}

test('mock: registration validates, toggles passwords and omits cookies/confirmation from public requests', async ({ page, context }) => {
  const calls = await fixture(page); await page.goto('/registracia');
  await page.getByRole('button', { name: 'Vytvoriť účet', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('platnú');
  await registration(page); await page.getByLabel('Heslo', { exact: true }).fill('short');
  await page.getByRole('button', { name: 'Vytvoriť účet', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('12 až 128');
  await registration(page); await page.getByLabel('Potvrdenie hesla').fill('mismatch');
  await page.getByRole('button', { name: 'Vytvoriť účet', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('nezhodujú'); expect(calls).toHaveLength(0);
  await page.getByRole('button', { name: 'Zobraziť heslá' }).click();
  await expect(page.getByLabel('Heslo', { exact: true })).toHaveAttribute('type', 'text');
  await page.getByLabel('Potvrdenie hesla').fill('synthetic-registration-password');
  await context.addCookies([{ name: 'TAXIDO_DEV_SESSION', value: 'synthetic-existing-session', url: 'http://127.0.0.1:4173' }]);
  await page.getByRole('button', { name: 'Vytvoriť účet', exact: true }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Ak je registrácia dostupná' })).toBeVisible();
  expect(calls[0].cookie).toBeUndefined(); expect(Object.keys(calls[0].body).sort()).toEqual(['email', 'password']);
  expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
  await page.getByRole('link', { name: 'Pokračovať na overenie' }).click();
  await expect(page.getByLabel('E-mailová adresa', { exact: true })).toHaveValue('new@example.test');
  await expect(page.getByRole('button', { name: /Požiadať o nový kód o/ })).toBeDisabled();
});

test('mock: native paste preserves leading zeros, keyboard submits and verification never signs in', async ({ page, context }) => {
  const calls = await fixture(page); await context.grantPermissions(['clipboard-read', 'clipboard-write']);
  await page.goto('/overenie-emailu'); await page.getByLabel('E-mailová adresa', { exact: true }).fill('new@example.test');
  const code = page.getByLabel('Overovací kód', { exact: true });
  await expect(code).toHaveAttribute('autocomplete', 'one-time-code');
  await code.focus(); await page.evaluate(() => navigator.clipboard.writeText('004281')); await code.press('Control+V');
  expect((await code.inputValue()) === '004281').toBe(true); await code.press('Tab');
  await expect(page.getByRole('button', { name: 'Overiť e-mail', exact: true })).toBeFocused();
  await page.keyboard.press('Enter'); await expect(page.getByRole('status').filter({ hasText: 'úspešne overený' })).toBeVisible();
  expect(calls).toHaveLength(1); expect(Object.keys(calls[0].body).sort()).toEqual(['code', 'email']); expect(calls[0].cookie).toBeUndefined();
  expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
  await page.getByRole('link', { name: 'Prejsť na prihlásenie' }).click(); await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeEnabled();
});

test('mock: resend countdown, editable email and reload without context', async ({ page }) => {
  const calls = await fixture(page); await page.clock.install(); await page.goto('/overenie-emailu');
  await expect(page.getByLabel('E-mailová adresa', { exact: true })).toHaveValue('');
  await page.getByLabel('E-mailová adresa', { exact: true }).fill('new@example.test'); await page.getByRole('button', { name: 'Odoslať nový kód', exact: true }).click();
  await expect(page.getByRole('button', { name: /Požiadať o nový kód o/ })).toBeDisabled();
  await page.clock.fastForward(61_000); await expect(page.getByRole('button', { name: 'Odoslať nový kód', exact: true })).toBeEnabled();
  expect(calls).toHaveLength(1); await page.reload(); await expect(page.getByLabel('E-mailová adresa', { exact: true })).toHaveValue('');
});

for (const status of [400, 429, 503, 0]) {
  test(`mock: verification failure ${status} clears the proof and never creates an identity`, async ({ page }) => {
    const calls = await fixture(page, status); await page.goto('/overenie-emailu');
    await page.getByLabel('E-mailová adresa', { exact: true }).fill('new@example.test');
    await page.getByLabel('Overovací kód', { exact: true }).fill('004281');
    await page.getByRole('button', { name: 'Overiť e-mail', exact: true }).click();
    await expect(page.getByRole('alert')).toBeVisible(); await expect(page.getByRole('alert')).not.toContainText('private');
    await expect(page.getByLabel('Overovací kód', { exact: true })).toHaveValue('');
    expect(calls).toHaveLength(1); expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
  });
}

test('mock: resend is governed by the server even when the local countdown permits a request', async ({ page }) => {
  const calls = await fixture(page, 429); await page.goto('/overenie-emailu');
  await page.getByLabel('E-mailová adresa', { exact: true }).fill('new@example.test');
  await page.getByRole('button', { name: 'Odoslať nový kód', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('Príliš veľa pokusov'); expect(calls).toHaveLength(1);
});

for (const status of [400, 429, 503, 0]) {
  test(`mock: registration failure ${status} is truthful and does not store or automatically retry secrets`, async ({ page }) => {
    const calls = await fixture(page, status); await page.goto('/registracia'); await registration(page);
    await page.getByRole('button', { name: 'Vytvoriť účet', exact: true }).click(); await expect(page.getByRole('alert')).toBeVisible();
    await expect(page.getByLabel('Heslo', { exact: true })).toHaveValue(''); expect(calls).toHaveLength(1);
    expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
  });
}

for (const colorScheme of ['light', 'dark'] as const) for (const width of [375, 1440]) {
  test(`mock: registration and verification ${width}px ${colorScheme} accessibility`, async ({ page }) => {
    await fixture(page); await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme });
    for (const [path, name] of [['/registracia', 'registration'], ['/overenie-emailu', 'verification']]) {
      await page.goto(path); await page.evaluate(() => document.fonts.ready);
      expect((await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze()).violations).toEqual([]);
      await page.screenshot({ path: `${evidence}/${name}-${width}-${colorScheme}.png`, fullPage: true });
      await page.addStyleTag({ content: 'html { font-size: 200%; }' });
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
    }
  });
}
