import { test, expect, type Page } from './fixtures';
import { authFixture, customer, driver } from './helpers/auth';
import { quoteFixture } from './helpers/quotes';
import AxeBuilder from '@axe-core/playwright';
import { fileURLToPath } from 'node:url';

async function draft(page: Page) {
  await page.getByLabel('Vyzdvihnutie: zemepisná šírka', { exact: true }).fill('48.1');
  await page.getByLabel('Vyzdvihnutie: zemepisná dĺžka', { exact: true }).fill('17.1');
  await page.getByLabel('Cieľ: zemepisná šírka', { exact: true }).fill('48.4');
  await page.getByLabel('Cieľ: zemepisná dĺžka', { exact: true }).fill('17.4');
}
const price = (page: Page) => page.locator('.quote-total');
test('anonymous route leads to safe login and returns to an empty ride draft', async ({ page }) => {
  const auth = await authFixture(page); await page.goto('/jazda'); await draft(page);
  await page.getByRole('link', { name: 'Prihlásiť sa pre cenu', exact: false }).click();
  await page.getByLabel('Email', { exact: true }).fill(customer.email); await page.getByLabel('Heslo', { exact: true }).fill('synthetic-test-password');
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click(); await expect(page).toHaveURL('/jazda');
  await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka', { exact: true })).toHaveValue(''); expect(auth.logins).toBe(1);
});
test('customer POST uses exact DTO and fresh CSRF, displays server values and explicitly GETs the same quote', async ({ page }) => {
  const { state, auth } = await quoteFixture(page); await page.goto('/jazda'); await draft(page);
  await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); await expect(price(page)).toContainText('6,15');
  expect(state.posts).toEqual([{ body: { serviceType: 'TAXI', vehicleCategory: 'ECONOMY', pickup: { latitude: 48.1, longitude: 17.1 }, dropoff: { latitude: 48.4, longitude: 17.4 }, stops: [] }, csrf: `synthetic_${auth.csrf}` }]);
  await expect(page.locator('.quote-result')).toContainText('5 km'); await expect(page.locator('.quote-result')).toContainText('10 min');
  await expect(page.locator('.quote-result')).toContainText('1,15'); await expect(page.locator('.quote-result')).toContainText('Bez DPH');
  await page.getByRole('button', { name: 'Overiť ponuku', exact: true }).click(); await expect(price(page)).toContainText('6,15'); expect(state.reads).toBe(1); expect(state.posts).toHaveLength(1);
});
test('Google-only customer can obtain a quote without password credentials', async ({ page }) => {
  const { auth } = await quoteFixture(page); auth.password = false; auth.googleLinked = true; auth.googleEnabled = true;
  await page.goto('/jazda'); await draft(page); await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click();
  await expect(price(page)).toContainText('6,15'); await expect(page.getByLabel('Heslo', { exact: true })).toHaveCount(0);
});
test('missing profile is a separate next step and does not masquerade as a Pricing requirement', async ({ page }) => {
  const { profile } = await quoteFixture(page); profile.profile = null;
  await page.goto('/jazda'); await draft(page); await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click();
  await expect(price(page)).toContainText('6,15'); await expect(page.getByRole('link', { name: 'doplňte zákaznícky profil' })).toHaveAttribute('href', '/profil');
});
test('expiry removes the current price and requires another explicit POST', async ({ page }) => {
  await page.clock.install(); const { state } = await quoteFixture(page); state.ttl = 2000;
  await page.goto('/jazda'); await draft(page); await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); await expect(price(page)).toBeVisible();
  await page.clock.fastForward(2001); await expect(page.getByText('Cenová ponuka už neplatí.', { exact: true })).toBeVisible(); await expect(price(page)).toHaveCount(0); expect(state.posts).toHaveLength(1);
  state.ttl = 60_000;
  await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); await expect(price(page)).toBeVisible(); expect(state.posts).toHaveLength(2);
});
test('a draft edit discards a pending POST and an older result cannot replace the new quote', async ({ page }) => {
  const { state } = await quoteFixture(page); let finish!: () => void; state.hold = new Promise(resolve => { finish = resolve; }); state.gross = 99;
  await page.goto('/jazda'); await draft(page); await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click();
  await expect.poll(() => state.posts.length).toBe(1); await page.getByLabel('Cieľ: zemepisná šírka', { exact: true }).fill('48.5');
  state.hold = null; state.gross = 6.15; await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); await expect(price(page)).toContainText('6,15');
  finish(); await expect.poll(() => state.finished).toBe(2); await expect(price(page)).toContainText('6,15');
});
test('account switch during POST removes the quote and never shows another account price', async ({ page }) => {
  const { state, auth } = await quoteFixture(page); let finish!: () => void; state.hold = new Promise(resolve => { finish = resolve; });
  await page.goto('/jazda'); await draft(page); await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); await expect.poll(() => state.posts.length).toBe(1);
  auth.account = driver; await page.evaluate(() => { const channel = new BroadcastChannel('taxido-auth'); channel.postMessage('changing'); channel.postMessage('changed'); channel.close(); });
  await expect(page.getByText('Tento účet nemá oprávnenie CUSTOMER.')).toBeVisible(); finish(); await expect.poll(() => state.finished).toBe(1); await expect(price(page)).toHaveCount(0);
});
test('changing category invalidates a displayed quote without creating another automatically', async ({ page }) => {
  const { state } = await quoteFixture(page); await page.goto('/jazda'); await draft(page); await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); await expect(price(page)).toBeVisible();
  await page.getByRole('radio', { name: 'Business', exact: true }).check(); await expect(price(page)).toHaveCount(0); expect(state.posts).toHaveLength(1);
});
test('quote network deadline is bounded and does not replay POST after an uncertain result', async ({ page }) => {
  await page.clock.install(); const { state } = await quoteFixture(page); let finish!: () => void; state.hold = new Promise(resolve => { finish = resolve; });
  await page.goto('/jazda'); await expect(page.locator('[data-map-state]')).toHaveAttribute('data-map-state', 'ready'); await draft(page);
  await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); await expect.poll(() => state.posts.length).toBe(1);
  await page.clock.fastForward(15_001); await expect(page.locator('.quote-panel [role="alert"]')).toContainText('požiadavku sme nezopakovali');
  finish(); await expect.poll(() => state.finished).toBe(1); await expect(price(page)).toHaveCount(0); expect(state.posts).toHaveLength(1);
});
test('GET of a historical expired quote cannot restore its current price', async ({ page }) => {
  const { state } = await quoteFixture(page); await page.goto('/jazda'); await draft(page);
  await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); await expect(price(page)).toBeVisible();
  state.last!.expiresAt = new Date(Date.now() - 500).toISOString();
  await page.getByRole('button', { name: 'Overiť ponuku', exact: true }).click();
  await expect(page.getByText('Cenová ponuka už neplatí.', { exact: true })).toBeVisible(); await expect(price(page)).toHaveCount(0); expect(state.posts).toHaveLength(1);
});
test('logout discards an already displayed quote before returning to the editor', async ({ page }) => {
  await quoteFixture(page); await page.goto('/jazda'); await draft(page); await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); await expect(price(page)).toBeVisible();
  await page.locator('.desktop-navigation').getByRole('link', { name: 'Účet', exact: true }).click(); await page.getByRole('button', { name: 'Odhlásiť sa', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeEnabled(); await page.locator('.header-action').click();
  await expect(price(page)).toHaveCount(0); await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka', { exact: true })).toHaveValue('');
});
for (const [status, code] of [[409, 'TARIFF_UNAVAILABLE'], [503, 'ROUTING_UNAVAILABLE'], [503, 'ROUTING_TIMEOUT'], [422, 'ROUTE_NOT_FOUND'], [422, 'ROUTING_OUTSIDE_COVERAGE'], [429, 'ROUTING_RATE_LIMITED'], [503, 'ROUTING_UPSTREAM_LIMITED'], [503, 'ROUTING_INVALID'], [403, 'CSRF_INVALID'], [403, 'FORBIDDEN'], [401, 'UNAUTHENTICATED']] as const) {
  test(`quote error ${status} ${code} is safe and POST is not replayed`, async ({ page }) => {
    const { state } = await quoteFixture(page); state.status = status; state.code = code;
    await page.goto('/jazda'); await draft(page); await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click();
    if (status === 401) await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka', { exact: true })).toHaveValue('');
    else await expect(page.locator('.quote-panel [role="alert"]')).toBeVisible();
    await expect(price(page)).toHaveCount(0); expect(state.posts).toHaveLength(1);
  });
}
for (const mode of ['network', 'invalid'] as const) {
  test(`${mode} quote response is never turned into a price or an automatic retry`, async ({ page }) => {
    const { state } = await quoteFixture(page); state.offline = mode === 'network'; state.malformed = mode === 'invalid';
    await page.goto('/jazda'); await draft(page); await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click();
    await expect(page.locator('.quote-panel [role="alert"]')).toBeVisible(); await expect(price(page)).toHaveCount(0); expect(state.posts).toHaveLength(1);
  });
}
for (const colorScheme of ['light', 'dark'] as const) for (const width of [375, 1440]) {
  test(`quote ${width}px ${colorScheme}, keyboard, a11y and 200% text (local contract stubs)`, async ({ page }) => {
    await quoteFixture(page); await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme, reducedMotion: 'reduce' });
    await page.goto('/jazda'); await draft(page); const button = page.getByRole('button', { name: 'Zistiť cenu', exact: true });
    await button.focus(); await page.keyboard.press('Enter'); await expect(price(page)).toContainText('6,15');
    await page.evaluate(() => document.fonts.ready); await page.getByRole('heading', { level: 1 }).focus();
    await page.screenshot({ path: fileURLToPath(new URL(`../../docs/product/google-routes-evidence/quote-${width}-${colorScheme}.png`, import.meta.url)), fullPage: true });
    expect((await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze()).violations).toEqual([]);
    await page.addStyleTag({ content: 'html { font-size: 200%; }' }); expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
  });
}
