import { test, expect, type Page } from './fixtures';
import AxeBuilder from '@axe-core/playwright';
import { mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { authFixture as baseAuthFixture, customer, driver, type FixtureIdentity } from './helpers/auth';
import { emptyRides } from './helpers/rides';

async function authFixture(page: Page, identity: FixtureIdentity | null = null) {
  const state = await baseAuthFixture(page, identity); await emptyRides(page); return state;
}

const evidence = fileURLToPath(new URL('../../docs/product/web-registration-evidence/', import.meta.url));
test.beforeAll(async () => { await mkdir(evidence, { recursive: true }); });

async function submit(page: Page) {
  await page.getByLabel('Email', { exact: true }).fill(customer.email);
  await page.getByLabel('Heslo', { exact: true }).fill('synthetic-test-password');
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click();
}

test('mock: validation, invalid login, successful login and CSRF renewal without JS token storage', async ({ page }) => {
  const server = await authFixture(page); server.loginStatus = 401;
  await page.goto('/prihlasenie');
  await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeEnabled();
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click();
  await expect(page.getByText('Zadajte platný email.')).toBeVisible();
  await expect(page.getByLabel('Email', { exact: true })).toBeFocused();
  expect(server.logins).toBe(0);
  await submit(page);
  await expect(page.getByRole('alert')).toContainText('Email alebo heslo nie sú správne');
  await expect(page.getByLabel('Heslo', { exact: true })).toHaveValue('');
  server.loginStatus = 204;
  const before = server.csrf;
  await submit(page);
  await expect(page.getByRole('heading', { name: 'Ste prihlásený.' })).toBeVisible();
  await expect(page.locator('.auth-identity')).toHaveText(customer.email);
  expect(server.csrf).toBeGreaterThan(before + 1);
  expect(server.csrfHeaders.every(Boolean)).toBe(true);
  expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
});

for (const status of [403, 429, 503]) {
  test(`mock: login ${status} has a safe error and remains usable`, async ({ page }) => {
    const server = await authFixture(page); server.loginStatus = status;
    await page.goto('/prihlasenie'); await submit(page);
    await expect(page.getByRole('alert')).toContainText(status === 403 ? 'oprávnenie' : status === 429 ? 'Príliš veľa pokusov' : 'nepodarilo');
    await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeEnabled();
  });
}

test('mock: network error fails closed and allows an explicit retry', async ({ page }) => {
  const server = await authFixture(page); server.offline = true;
  await page.goto('/admin');
  await expect(page.getByRole('heading', { name: 'Prihlásenie nemožno overiť.' })).toBeVisible();
  await expect(page.getByRole('alert')).toContainText('Spojenie');
  await expect(page.locator('main')).not.toContainText('Administráciu pripravujeme.');
  server.offline = false;
  await page.getByRole('button', { name: 'Skúsiť znovu' }).click();
  await expect(page).toHaveURL('/prihlasenie');
});

test('mock: anonymous protected navigation returns to the intended route after login', async ({ page }) => {
  await authFixture(page);
  await page.goto('/moje-jazdy');
  await expect(page).toHaveURL('/prihlasenie');
  await submit(page);
  await expect(page).toHaveURL('/moje-jazdy');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Moje jazdy');
});

for (const role of ['CUSTOMER', 'DRIVER', 'ADMIN']) {
  test(`mock: server ${role} role permits only its existing shells`, async ({ page }) => {
    await authFixture(page, { ...customer, roles: [role] });
    for (const [path, required] of [['/ucet', 'CUSTOMER'], ['/moje-jazdy', 'CUSTOMER'], ['/jazdy/synthetic-id', 'CUSTOMER'], ['/vodic', 'DRIVER'], ['/vodic/ponuky', 'DRIVER'], ['/vodic/aktivna-jazda', 'DRIVER'], ['/admin', 'ADMIN'], ['/admin/dispecing', 'ADMIN']]) {
      await page.goto(path);
      await expect(page.locator('.desktop-navigation')).toContainText('Účet');
      if (path === '/ucet' || role === required) await expect(page.getByRole('heading', { level: 1 })).not.toHaveText('Prístup nie je povolený.');
      else await expect(page.getByRole('heading', { level: 1 })).toHaveText('Prístup nie je povolený.');
    }
  });
}

test('mock: reload recovers session, refresh rotates and expired refresh removes identity', async ({ page }) => {
  const server = await authFixture(page, customer);
  await page.goto('/prihlasenie');
  await expect(page.locator('.auth-identity')).toHaveText(customer.email);
  await page.reload();
  await expect(page.locator('.auth-identity')).toHaveText(customer.email);
  expect(server.logins).toBe(0);
  server.expired = true;
  await page.reload();
  await expect(page.locator('.auth-identity')).toHaveText(customer.email);
  expect(server.refreshes).toBe(1);
  server.expired = true; server.refreshStatus = 401;
  await page.evaluate(() => window.dispatchEvent(new Event('focus')));
  await expect(page.getByRole('alert')).toContainText('Platnosť prihlásenia vypršala');
  await expect(page.locator('main')).not.toContainText(customer.email);
});

test('mock: logout failure hides old account; retry revokes and account switch drops old roles', async ({ page }) => {
  const server = await authFixture(page, customer);
  await page.goto('/prihlasenie'); server.logoutStatus = 503;
  await page.getByRole('button', { name: 'Odhlásiť sa', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('Odhlásenie sa nepotvrdilo');
  await expect(page.locator('main')).not.toContainText(customer.email);
  await expect(page.getByLabel('Email', { exact: true })).toHaveCount(0);
  server.logoutStatus = 204;
  await page.getByRole('button', { name: 'Zopakovať odhlásenie' }).click();
  await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeEnabled();
  server.nextAccount = driver; await submit(page);
  await expect(page.locator('.auth-identity')).toHaveText(driver.email);
  await expect(page.getByRole('navigation', { name: 'Časti vášho účtu' })).not.toContainText('Zákaznícka časť');
  await page.goto('/moje-jazdy');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Prístup nie je povolený.');
});

test('mock: cross-tab change notification unmounts old identity before revalidation', async ({ page }) => {
  const server = await authFixture(page, customer);
  await page.goto('/prihlasenie'); await expect(page.locator('.auth-identity')).toHaveText(customer.email);
  await page.evaluate(() => { const channel = new BroadcastChannel('taxido-auth'); channel.postMessage('changing'); channel.close(); });
  await expect(page.locator('.auth-identity')).toHaveCount(0);
  server.account = driver;
  await page.evaluate(() => { const channel = new BroadcastChannel('taxido-auth'); channel.postMessage('changed'); channel.close(); });
  await expect(page.locator('.auth-identity')).toHaveText(driver.email);
  await expect(page.locator('main')).not.toContainText(customer.email);
});

for (const colorScheme of ['light', 'dark'] as const) {
  for (const width of [320, 375, 768, 1024, 1440]) {
    test(`mock: login ${width}px ${colorScheme}, keyboard, contrast and 200% text`, async ({ page }) => {
      await authFixture(page);
      await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme });
      await page.goto('/prihlasenie');
      await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeEnabled();
      await page.evaluate(() => document.fonts.ready);
      const accessibility = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze();
      expect(accessibility.violations).toEqual([]);
      await page.getByLabel('Email', { exact: true }).focus(); await page.keyboard.press('Tab');
      await expect(page.getByLabel('Heslo', { exact: true })).toBeFocused();
      expect(await page.getByLabel('Heslo', { exact: true }).evaluate(element => getComputedStyle(element).outlineStyle)).toBe('solid');
      if (width === 375 || width === 1440) await page.screenshot({ path: `${evidence}/login-${width}-${colorScheme}.png`, fullPage: true });
      await page.addStyleTag({ content: 'html { font-size: 200%; }' });
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
    });
  }
}
