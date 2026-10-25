import { test, expect } from '@playwright/test';
import AxeBuilder from '@axe-core/playwright';
import { mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { authFixture, customer, driver } from './helpers/auth';

const evidence = fileURLToPath(new URL('../../docs/product/web-registration-evidence/', import.meta.url));
test.beforeAll(async () => { await mkdir(evidence, { recursive: true }); });

test('mock: missing Google configuration leaves password login working without a dead button', async ({ page }) => {
  await authFixture(page);
  await page.goto('/prihlasenie');
  await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeEnabled();
  await expect(page.getByRole('button', { name: 'Pokračovať cez Google' })).toHaveCount(0);
  await page.getByLabel('Email', { exact: true }).fill(customer.email);
  await page.getByLabel('Heslo', { exact: true }).fill('synthetic-test-password');
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click();
  await expect(page.locator('.auth-identity')).toHaveText(customer.email);
});

test('mock: Google starts with CSRF and backend navigation; return bootstraps server identity', async ({ page }) => {
  const server = await authFixture(page); server.googleEnabled = true;
  await page.goto('/prihlasenie');
  await page.getByRole('button', { name: 'Pokračovať cez Google' }).click();
  await expect(page.locator('.auth-identity')).toHaveText(customer.email);
  expect(server.googleStarts).toBe(1);
  expect(server.csrfHeaders.every(Boolean)).toBe(true);
  await expect(page).toHaveURL('/prihlasenie?google=success');
  expect(new URL(page.url()).searchParams.has('code')).toBe(false);
  expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
});

for (const marker of ['cancelled', 'failed', 'link-required', 'conflict']) {
  test(`mock: provider ${marker} has a safe return message and no invented identity`, async ({ page }) => {
    const server = await authFixture(page); server.googleEnabled = true; server.googleResult = marker;
    await page.goto('/prihlasenie'); await page.getByRole('button', { name: 'Pokračovať cez Google' }).click();
    await expect(page.getByRole('heading', { name: 'Prihláste sa.' })).toBeVisible();
    await expect(page.getByRole('status').filter({ hasText: /Google/ })).toBeVisible();
    await expect(page.locator('.auth-identity')).toHaveCount(0);
  });
}

test('mock: linking requires explicit password confirmation; unlink rotates and reloads method state', async ({ page }) => {
  const server = await authFixture(page, customer); server.googleEnabled = true;
  await page.goto('/ucet');
  await expect(page.locator('.login-methods')).toContainText('Nastavené');
  await page.getByRole('button', { name: 'Prepojiť Google', exact: true }).click();
  await page.getByLabel('Aktuálne heslo').fill('wrong');
  await page.getByRole('button', { name: 'Potvrdiť prepojenie' }).click();
  await expect(page.getByRole('alert')).toContainText('heslo');
  expect(server.googleStarts).toBe(0);
  await page.getByLabel('Aktuálne heslo').fill('synthetic-test-password');
  await page.getByRole('button', { name: 'Potvrdiť prepojenie' }).click();
  await expect(page.getByRole('button', { name: 'Odpojiť Google', exact: true })).toBeEnabled();
  await page.getByRole('button', { name: 'Odpojiť Google', exact: true }).click();
  await page.getByLabel('Aktuálne heslo').fill('synthetic-test-password');
  await page.getByRole('button', { name: 'Potvrdiť odpojenie' }).click();
  await expect(page.getByRole('button', { name: 'Prepojiť Google', exact: true })).toBeVisible();
  expect(server.unlinks).toBe(1);
});

test('mock: Google-only account cannot remove its last method and driver can manage its own methods', async ({ page }) => {
  const server = await authFixture(page, driver); server.googleEnabled = true; server.password = false; server.googleLinked = true;
  await page.goto('/ucet');
  await expect(page.getByRole('heading', { name: 'Váš účet', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Odpojiť Google', exact: true })).toBeDisabled();
  await expect(page.getByText(/Google je vaša jediná prihlasovacia metóda/)).toBeVisible();
  await expect(page.getByLabel('Aktuálne heslo')).toHaveCount(0);
  await page.goto('/moje-jazdy'); await expect(page.getByRole('heading', { level: 1 })).toHaveText('Prístup nie je povolený.');
});

for (const colorScheme of ['light', 'dark'] as const) {
  for (const width of [375, 1440]) {
    test(`mock: Google UI ${width}px ${colorScheme} accessibility and text zoom`, async ({ page }) => {
      const server = await authFixture(page); server.googleEnabled = true;
      await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme });
      await page.goto('/prihlasenie'); await expect(page.getByRole('button', { name: 'Pokračovať cez Google' })).toBeEnabled();
      await page.evaluate(() => document.fonts.ready);
      expect((await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze()).violations).toEqual([]);
      await page.screenshot({ path: `${evidence}/google-login-${width}-${colorScheme}.png`, fullPage: true });
      server.account = customer; server.refreshAccount = customer;
      await page.goto('/ucet'); await expect(page.getByRole('button', { name: 'Prepojiť Google', exact: true })).toBeVisible();
      expect((await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze()).violations).toEqual([]);
      await page.screenshot({ path: `${evidence}/methods-${width}-${colorScheme}.png`, fullPage: true });
      await page.addStyleTag({ content: 'html { font-size: 200%; }' });
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
    });
  }
}
