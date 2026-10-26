import { test, expect, type Page } from './fixtures';
import AxeBuilder from '@axe-core/playwright';
import { mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { authFixture, customer, driver } from './helpers/auth';

const evidence = fileURLToPath(new URL('../../docs/product/google-maps-evidence/', import.meta.url));
test.beforeAll(async () => { await mkdir(evidence, { recursive: true }); });
test.beforeEach(async ({ page }) => {
  await authFixture(page);
  await page.route('**/api/v1/quotes**', () => { throw new Error('I05 must never call quotes'); });
  await page.route('**/api/v1/bookings**', () => { throw new Error('I05 must never call bookings'); });
});
async function point(page: Page, label: string, latitude: string, longitude: string) {
  await page.getByLabel(`${label}: zemepisná šírka`, { exact: true }).fill(latitude);
  await page.getByLabel(`${label}: zemepisná dĺžka`, { exact: true }).fill(longitude);
}
const mapReady = (page: Page) => expect(page.locator('[data-map-state]')).toHaveAttribute('data-map-state', 'ready');

test('route: manual points, exact category, review and reset stay local; reload starts empty', async ({ page }) => {
  await page.goto('/jazda'); await mapReady(page);
  await point(page, 'Vyzdvihnutie', '48.1', '17.1'); await point(page, 'Cieľ', '49.2', '20.2');
  await page.getByRole('radio', { name: 'First Class', exact: true }).check();
  await page.getByRole('button', { name: 'Skontrolovať trasu' }).click();
  await expect(page.getByText('Návrh trasy je pripravený.')).toBeVisible(); await expect(page.getByRole('radio', { name: 'First Class' })).toBeChecked();
  await expect(page.locator('.route-marker')).toHaveCount(2); await expect(page.getByRole('button', { name: 'Zistiť cenu' })).toBeDisabled();
  expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
  await page.getByRole('button', { name: 'Vymazať trasu' }).click(); await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka')).toHaveValue('');
  await expect(page.locator('.route-marker')).toHaveCount(0); await expect(page.getByRole('radio', { name: 'Economy', exact: true })).toBeChecked();
  await point(page, 'Vyzdvihnutie', '48.1', '17.1'); await page.reload(); await mapReady(page);
  await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka')).toHaveValue('');
});

test('route: stub map click updates form; manual edit updates marker; drag updates the same point', async ({ page }) => {
  await page.goto('/jazda'); await mapReady(page);
  const canvas = page.locator('.google-test-surface');
  await canvas.click({ position: { x: 160, y: 180 } });
  const first = await page.getByLabel('Vyzdvihnutie: zemepisná šírka').inputValue(); expect(Number(first)).toBeGreaterThan(40);
  await expect(page.getByRole('button', { name: 'Upraviť bod: Vyzdvihnutie' })).toBeVisible();
  const marker = page.getByRole('button', { name: 'Upraviť bod: Vyzdvihnutie' });
  const originalPosition = await marker.getAttribute('style');
  await point(page, 'Vyzdvihnutie', '48.7', '19.5');
  await expect(marker).not.toHaveAttribute('style', originalPosition!);
  await marker.scrollIntoViewIfNeeded(); await expect(marker).toBeInViewport();
  const before = await marker.boundingBox();
  await page.mouse.move(before!.x + 22, before!.y + 22); await page.mouse.down(); await page.mouse.move(before!.x + 80, before!.y - 20, { steps: 8 }); await page.mouse.up();
  await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka')).not.toHaveValue('48.7');
  await page.getByRole('button', { name: 'Vybrať na mape: Cieľ', exact: true }).click();
  await expect(page.getByText('Vyberáte:', { exact: false })).toContainText('Cieľ');
  await canvas.click({ position: { x: 260, y: 280 } }); await expect(page.locator('.route-marker')).toHaveCount(2);
});

test('route: stops 0–8, no ninth, stable reorder and removal', async ({ page }) => {
  await page.goto('/jazda'); await mapReady(page);
  await point(page, 'Vyzdvihnutie', '48.1', '17.1'); await point(page, 'Cieľ', '49.2', '20.2');
  for (let index = 1; index <= 8; index++) {
    await page.getByRole('button', { name: /Pridať zastávku/ }).click(); await point(page, `Zastávka ${index}`, (48.2 + index / 100).toFixed(2), '18');
  }
  await expect(page.getByRole('button', { name: /Pridať zastávku/ })).toBeDisabled(); await expect(page.locator('.route-marker')).toHaveCount(10);
  await page.getByRole('button', { name: 'Posunúť vyššie: Zastávka 2', exact: true }).click();
  await expect(page.getByLabel('Zastávka 1: zemepisná šírka')).toHaveValue('48.22');
  await page.getByRole('button', { name: 'Odstrániť: Zastávka 1', exact: true }).click();
  await expect(page.getByLabel('Zastávka 1: zemepisná šírka')).toHaveValue('48.21');
  await expect(page.getByRole('button', { name: /Pridať zastávku/ })).toBeEnabled(); await expect(page.locator('.route-marker')).toHaveCount(9);
});

test('route: zoom and pan change the viewport while preserving draft coordinates', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 960 }); await page.emulateMedia({ reducedMotion: 'reduce' });
  await page.goto('/jazda'); await mapReady(page); await point(page, 'Vyzdvihnutie', '48.7', '19.5');
  const marker = page.getByRole('button', { name: 'Upraviť bod: Vyzdvihnutie' });
  const beforeZoom = await marker.getAttribute('style');
  await page.getByRole('button', { name: 'Priblížiť mapu', exact: true }).click(); await expect(marker).not.toHaveAttribute('style', beforeZoom!);
  const beforePan = await marker.getAttribute('style');
  const canvas = page.locator('.google-test-surface'); await canvas.scrollIntoViewIfNeeded();
  await canvas.dragTo(canvas, { sourcePosition: { x: 80, y: 80 }, targetPosition: { x: 150, y: 110 } });
  await expect(marker).not.toHaveAttribute('style', beforePan!); await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka')).toHaveValue('48.7');
});

test('route: required, out-of-range, precision and identical-neighbour errors are accessible', async ({ page }) => {
  await page.goto('/jazda'); await mapReady(page); await page.getByRole('button', { name: 'Skontrolovať trasu' }).click();
  await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka')).toBeFocused();
  await point(page, 'Vyzdvihnutie', '91', '17.12345678'); await expect(page.getByText('Zadajte hodnotu od −90 do 90.')).toBeVisible();
  await expect(page.getByText('Použite desatinnú bodku a najviac 7 desatinných miest.')).toBeVisible();
  await point(page, 'Vyzdvihnutie', '48.1', '17.1'); await point(page, 'Cieľ', '48.1000', '17.1000');
  await expect(page.getByText('Susedné body musia mať rozdielnu polohu.')).toBeVisible();
  await page.getByRole('button', { name: 'Skontrolovať trasu' }).click(); await expect(page.getByLabel('Cieľ: zemepisná šírka')).toBeFocused();
  await point(page, 'Cieľ', '49.1', '20.1'); await expect(page.getByText('Návrh trasy je pripravený.')).toBeVisible();
});

for (const code of [1, 2, 3]) {
  test(`route: geolocation ${code} is explicit, one-shot and leaves manual input usable`, async ({ page }) => {
    await page.addInitScript(code => {
      Object.defineProperty(navigator, 'geolocation', { value: { getCurrentPosition: (_success: unknown, error: (value: { code: number }) => void) => error({ code }), watchPosition: () => { throw new Error('Tracking prohibited'); } } });
    }, code);
    await page.goto('/jazda'); await mapReady(page); await page.getByRole('button', { name: 'Použiť moju polohu' }).click();
    await expect(page.getByText(code === 1 ? 'Prístup k polohe ste nepovolili. Použite mapu alebo súradnice.' : code === 3 ? 'Získanie polohy trvalo príliš dlho. Použite mapu alebo súradnice.' : 'Poloha momentálne nie je dostupná. Použite mapu alebo súradnice.')).toBeVisible();
    await point(page, 'Vyzdvihnutie', '48.1', '17.1'); await expect(page.locator('.route-marker')).toHaveCount(1);
  });
}

test('route: granted native geolocation fills only the selected point after explicit action', async ({ page, context }) => {
  await context.grantPermissions(['geolocation']); await context.setGeolocation({ latitude: 48.123456789, longitude: 17.123456789 });
  await page.goto('/jazda'); await mapReady(page); await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka')).toHaveValue('');
  await page.getByRole('button', { name: 'Vybrať na mape: Cieľ', exact: true }).click(); await page.getByRole('button', { name: 'Použiť moju polohu' }).click();
  await expect(page.getByLabel('Cieľ: zemepisná šírka')).toHaveValue('48.1234568'); await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka')).toHaveValue('');
});

for (const status of ['missing', 'error'] as const) {
  test(`route: ${status} map still offers the full manual editor`, async ({ page }) => {
    if (status === 'missing') await page.route('**/map-config.json', route => route.fulfill({ json: { enabled: false } }));
    else await page.route('**/map-config.json', route => route.fulfill({ status: 503, json: {} }));
    await page.goto('/jazda'); await expect(page.locator('[data-map-state]')).toHaveAttribute('data-map-state', status);
    await point(page, 'Vyzdvihnutie', '48.1', '17.1'); await point(page, 'Cieľ', '49.2', '20.2'); await page.getByRole('button', { name: 'Skontrolovať trasu' }).click();
    await expect(page.getByText('Návrh trasy je pripravený.')).toBeVisible();
  });
}

test('route: account invalidation discards locations before another account is verified', async ({ page }) => {
  const auth = await authFixture(page, customer); await page.goto('/jazda'); await mapReady(page); await point(page, 'Vyzdvihnutie', '48.1', '17.1');
  await page.evaluate(() => { const c = new BroadcastChannel('taxido-auth'); c.postMessage('changing'); c.close(); });
  await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka')).toHaveCount(0); auth.account = driver;
  await page.evaluate(() => { const c = new BroadcastChannel('taxido-auth'); c.postMessage('changed'); c.close(); });
  await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka')).toHaveValue(''); await expect(page.locator('.route-marker')).toHaveCount(0);
});

test('route: a late geolocation callback cannot populate the next account draft', async ({ page }) => {
  await page.addInitScript(() => Object.defineProperty(navigator, 'geolocation', { value: {
    getCurrentPosition: (success: (position: { coords: { latitude: number; longitude: number } }) => void) => window.addEventListener('test-position', () => success({ coords: { latitude: 48.1, longitude: 17.1 } }), { once: true }),
  } }));
  const auth = await authFixture(page, customer); await page.goto('/jazda'); await mapReady(page);
  await page.getByRole('button', { name: 'Použiť moju polohu' }).click(); await expect(page.getByRole('button', { name: 'Získavame polohu…' })).toBeDisabled();
  auth.account = driver;
  await page.evaluate(() => { const c = new BroadcastChannel('taxido-auth'); c.postMessage('changing'); c.postMessage('changed'); c.close(); });
  await expect(page.getByRole('button', { name: 'Použiť moju polohu' })).toBeEnabled();
  await page.evaluate(() => window.dispatchEvent(new Event('test-position')));
  await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka')).toHaveValue('');
});

test.describe('route on a touch viewport', () => {
  test.use({ hasTouch: true, isMobile: true, viewport: { width: 375, height: 812 } });
  test('map selection scrolls into view and a touch sets the active point', async ({ page }) => {
    await page.goto('/jazda'); await mapReady(page);
    await page.getByRole('button', { name: 'Vybrať na mape: Cieľ', exact: true }).click();
    await expect(page.getByRole('heading', { name: 'Vyberte bod na mape' })).toBeInViewport();
    const canvas = await page.locator('.google-test-surface').boundingBox();
    await page.touchscreen.tap(canvas!.x + 100, canvas!.y + 100);
    await expect(page.getByLabel('Cieľ: zemepisná šírka')).not.toHaveValue('');
    await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka')).toHaveValue('');
  });
});

for (const colorScheme of ['light', 'dark'] as const) {
  for (const width of [320, 375, 768, 1440]) {
    test(`route: ${width}px ${colorScheme}, Google API stub, keyboard, a11y and 200% text`, async ({ page }) => {
      await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme, reducedMotion: 'reduce' });
      await page.goto('/jazda'); await mapReady(page); await point(page, 'Vyzdvihnutie', '48.1486', '17.1077'); await point(page, 'Cieľ', '48.7164', '21.2611');
      await page.getByRole('radio', { name: 'Economy', exact: true }).focus(); await page.keyboard.press('ArrowRight'); await expect(page.getByRole('radio', { name: 'Business', exact: true })).toBeChecked();
      await page.getByRole('button', { name: 'Skontrolovať trasu' }).click(); await page.evaluate(() => document.fonts.ready);
      const audit = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze(); expect(audit.violations).toEqual([]);
      if ([375, 1440].includes(width)) {
        await page.getByRole('button', { name: 'Zobraziť všetky body', exact: true }).click();
        await page.getByRole('heading', { level: 1 }).focus(); await page.screenshot({ path: `${evidence}/route-${width}-${colorScheme}.png`, fullPage: true });
      }
      await page.addStyleTag({ content: 'html { font-size: 200%; }' }); expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
    });
  }
}
