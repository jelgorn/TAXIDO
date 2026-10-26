import { test, expect, type Page } from './fixtures';
import AxeBuilder from '@axe-core/playwright';
import { authFixture, customer, driver } from './helpers/auth';
import { fileURLToPath } from 'node:url';

test.beforeEach(async ({ page }) => {
  await authFixture(page);
  await page.route('**/api/v1/quotes**', () => { throw new Error('No quote requests in I05.1'); });
  await page.route('**/api/v1/bookings**', () => { throw new Error('No booking requests in I05.1'); });
});
const latitude = (page: Page, label = 'Vyzdvihnutie') => page.getByLabel(`${label}: zemepisná šírka`, { exact: true });
const input = (page: Page, label = 'Vyzdvihnutie') => page.getByRole('textbox', { name: `Adresa alebo miesto: ${label}`, exact: true });
async function search(page: Page, id: string, label = 'Vyzdvihnutie') {
  await page.getByRole('button', { name: `Vyhľadať / zmeniť adresu: ${label}`, exact: true }).click();
  await input(page, label).fill(id); await input(page, label).press('Enter');
}
async function fields(page: Page) {
  return page.evaluate(() => (window as unknown as { __googleCalls: { fields: { id: string; fields: string[] }[] } }).__googleCalls.fields);
}
test('Google loads lazily through the official loader with Slovak configuration and a map ID', async ({ page }) => {
  const scripts: string[] = []; page.on('request', request => { if (request.url().startsWith('https://maps.googleapis.com/')) scripts.push(request.url()); });
  await page.goto('/'); await expect(page.getByRole('heading', { level: 1 })).toBeVisible(); expect(scripts).toEqual([]);
  await page.getByRole('link', { name: 'Objednať jazdu', exact: true }).first().click();
  await expect(page.locator('[data-map-state]')).toHaveAttribute('data-map-state', 'ready');
  expect(scripts).toHaveLength(1); const url = new URL(scripts[0]);
  expect(url.searchParams.get('key')).toBe('test-browser-key-without-access'); expect(url.searchParams.get('language')).toBe('sk');
  expect(url.searchParams.get('region')).toBe('SK'); expect(url.searchParams.get('map_ids')).toBe('0123456789abcdef');
  expect(url.searchParams.get('v')).toBe('weekly');
  expect(await page.evaluate(() => (window as unknown as { __googleCalls: { maps: { mapId: string }[] } }).__googleCalls.maps[0].mapId)).toBe('0123456789abcdef');
});
for (const config of [{ enabled: false }, {}, { enabled: true, provider: 'google', browserApiKey: '', mapId: 'DEMO_MAP_ID', language: 'sk', region: 'SK' }]) {
  test(`Google never loads without valid configuration: ${JSON.stringify(config)}`, async ({ page }) => {
    const scripts: string[] = []; page.on('request', request => { if (request.url().includes('maps.googleapis.com') || /\/assets\/google-maps-/.test(request.url())) scripts.push(request.url()); });
    await page.route('**/map-config.json', route => route.fulfill({ json: config })); await page.goto('/jazda');
    await expect(page.locator('[data-map-state]')).toHaveAttribute('data-map-state', config.enabled === false ? 'missing' : 'error');
    expect(scripts).toEqual([]); await latitude(page).fill('48.1'); await expect(latitude(page)).toHaveValue('48.1');
  });
}
test('Places selects coordinates for pickup, dropoff and a stop, requests only location and clears a confirmed selection before editing', async ({ page }) => {
  await page.goto('/jazda');
  for (const label of ['Vyzdvihnutie', 'Cieľ']) {
    await search(page, 'opaque-place-id', label); await expect(latitude(page, label)).toHaveValue('48.1234568');
  }
  await page.getByRole('button', { name: /Pridať zastávku/ }).click();
  await search(page, 'opaque-stop-id', 'Zastávka 1'); await expect(latitude(page, 'Zastávka 1')).toHaveValue('48.1234568');
  expect((await fields(page)).map(call => call.fields)).toEqual([['location'], ['location'], ['location']]);
  await page.getByRole('button', { name: 'Vyhľadať / zmeniť adresu: Vyzdvihnutie', exact: true }).click();
  await expect(latitude(page)).toHaveValue(''); await expect(page.getByLabel('Vyzdvihnutie: zemepisná dĺžka')).toHaveValue('');
  await expect(page.locator('.route-marker')).toHaveCount(2); await input(page).fill('unconfirmed text');
  await expect(latitude(page)).toHaveValue('');
  await page.getByRole('button', { name: 'Zrušiť vyhľadávanie: Vyzdvihnutie', exact: true }).click();
  await page.getByRole('button', { name: 'Skontrolovať trasu' }).click(); await expect(latitude(page)).toBeFocused();
});
for (const id of ['', 'invalid', 'missing', 'denied', 'quota']) {
  test(`Places rejects ${id || 'empty ID'} without restoring old coordinates and permits retry`, async ({ page }) => {
    await page.goto('/jazda'); await latitude(page).fill('48.1');
    await search(page, id); await expect(page.getByText('Google miesto sa nepodarilo overiť.', { exact: false })).toBeVisible();
    await expect(latitude(page)).toHaveValue(''); await expect(input(page)).toBeEnabled();
    if (!id) expect(await fields(page)).toEqual([]);
    await input(page).fill('new-valid-id'); await input(page).press('Enter'); await expect(latitude(page)).toHaveValue('48.1234568');
  });
}
test('gmp-error leaves the manual editor available', async ({ page }) => {
  await page.goto('/jazda'); await page.getByRole('button', { name: 'Vyhľadať / zmeniť adresu: Vyzdvihnutie', exact: true }).click();
  await page.locator('gmp-basic-place-autocomplete').evaluate(element => element.dispatchEvent(new Event('gmp-error')));
  await expect(page.getByText('Google miesto sa nepodarilo overiť.', { exact: false })).toBeVisible();
  await latitude(page).fill('48.2'); await expect(latitude(page)).toHaveValue('48.2');
});
for (const action of ['manual', 'other-point', 'reset', 'category', 'reorder', 'remove', 'logout', 'identity', 'new-selection']) {
  test(`late Places result cannot overwrite ${action}`, async ({ page }) => {
    const auth = await authFixture(page, customer); await page.goto('/jazda');
    if (action === 'reorder' || action === 'remove') {
      await page.getByRole('button', { name: /Pridať zastávku/ }).click(); await page.getByRole('button', { name: /Pridať zastávku/ }).click();
    }
    await search(page, 'slow'); await expect(input(page)).toBeDisabled();
    if (action === 'manual') await latitude(page).fill('48.9');
    if (action === 'other-point') await page.getByRole('button', { name: 'Vybrať na mape: Cieľ', exact: true }).click();
    if (action === 'reset') await page.getByRole('button', { name: 'Vymazať trasu' }).click();
    if (action === 'category') await page.getByRole('radio', { name: 'Business', exact: true }).check();
    if (action === 'reorder') await page.getByRole('button', { name: 'Posunúť vyššie: Zastávka 2', exact: true }).click();
    if (action === 'remove') await page.getByRole('button', { name: 'Odstrániť: Zastávka 1', exact: true }).click();
    if (action === 'logout') {
      await page.locator('.desktop-navigation').getByRole('link', { name: 'Účet', exact: true }).click();
      await page.getByRole('button', { name: 'Odhlásiť sa', exact: true }).click();
      await page.locator('.header-action').click(); await expect(latitude(page)).toHaveValue('');
    }
    if (action === 'identity') {
      auth.account = driver;
      await page.evaluate(() => { const channel = new BroadcastChannel('taxido-auth'); channel.postMessage('changing'); channel.postMessage('changed'); channel.close(); });
      await expect(latitude(page)).toHaveValue('');
    }
    if (action === 'new-selection') {
      await page.getByRole('button', { name: 'Zrušiť vyhľadávanie: Vyzdvihnutie', exact: true }).click();
      await search(page, 'new-place'); await expect(latitude(page)).toHaveValue('48.1234568');
    }
    await page.evaluate(() => window.dispatchEvent(new Event('resolve-google-place')));
    await expect(latitude(page)).toHaveValue(action === 'manual' ? '48.9' : action === 'new-selection' ? '48.1234568' : '');
  });
}
test('Google authorization failure clears the presentation and keeps the draft', async ({ page }) => {
  await page.goto('/jazda'); await search(page, 'valid-place'); await expect(latitude(page)).toHaveValue('48.1234568');
  await page.evaluate(() => (window as Window & { gm_authFailure?: () => void }).gm_authFailure?.());
  await expect(page.locator('[data-map-state]')).toHaveAttribute('data-map-state', 'error');
  await expect(page.locator('.route-marker')).toHaveCount(0); await expect(latitude(page)).toHaveValue('48.1234568');
});
test('Google network failure does not crash the editor', async ({ page }) => {
  await page.route('https://maps.googleapis.com/maps/api/js?**', route => route.abort('failed'));
  await page.goto('/jazda'); await expect(page.locator('[data-map-state]')).toHaveAttribute('data-map-state', 'error');
  await latitude(page).fill('48.1'); await expect(latitude(page)).toHaveValue('48.1');
});
test('fit bounds preserves coordinates and leaving the editor detaches Google markers', async ({ page }) => {
  await page.goto('/jazda'); await search(page, 'valid-place'); await expect(latitude(page)).toHaveValue('48.1234568');
  await page.getByRole('button', { name: 'Zobraziť všetky body', exact: true }).click();
  await expect(latitude(page)).toHaveValue('48.1234568');
  await page.getByRole('link', { name: '← Späť na úvod', exact: true }).click();
  await expect(page.locator('.route-marker')).toHaveCount(0);
  expect(await page.evaluate(() => (window as unknown as { __googleCalls: { disposed: number } }).__googleCalls.disposed)).toBeGreaterThan(0);
});
for (const mode of ['map', 'map-id', 'places']) {
  test(`Google ${mode} failure keeps manual coordinates available`, async ({ page }) => {
    await page.addInitScript(mode => Object.assign(window, { __googleFailure: mode }), mode);
    await page.goto('/jazda');
    await expect(page.locator('[data-map-state]')).toHaveAttribute('data-map-state', mode === 'places' ? 'ready' : 'error');
    if (mode === 'places') await expect(page.getByText('Google adresné vyhľadávanie nie je dostupné.', { exact: false })).toBeVisible();
    await latitude(page).fill('48.1'); await expect(latitude(page)).toHaveValue('48.1');
  });
}
for (const colorScheme of ['light', 'dark'] as const) {
  test(`Places keyboard, mobile, ${colorScheme}, 200% text and accessibility (stub)`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 812 }); await page.emulateMedia({ colorScheme }); await page.goto('/jazda');
    const start = page.getByRole('button', { name: 'Vyhľadať / zmeniť adresu: Vyzdvihnutie', exact: true });
    await expect(start).toBeEnabled(); await start.focus(); await page.keyboard.press('Enter');
    await expect(input(page)).toBeFocused(); await page.keyboard.type('keyboard-place'); await page.keyboard.press('Enter');
    await expect(latitude(page)).toHaveValue('48.1234568');
    await start.click(); await expect(input(page)).toBeVisible();
    await page.evaluate(() => document.fonts.ready);
    await page.screenshot({ path: fileURLToPath(new URL(`../../docs/product/google-maps-evidence/places-375-${colorScheme}.png`, import.meta.url)), fullPage: true });
    const audit = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze(); expect(audit.violations).toEqual([]);
    await page.addStyleTag({ content: 'html { font-size: 200%; }' });
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
  });
}
