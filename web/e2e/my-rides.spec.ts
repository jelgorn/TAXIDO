import { test, expect, type Page } from './fixtures';
import { ridesFixture, rideItem } from './helpers/rides';
import { authFixture, customer, driver } from './helpers/auth';
import { confirmCash, quoteReady } from './helpers/bookings';
import AxeBuilder from '@axe-core/playwright';
import { fileURLToPath } from 'node:url';

const panel = (page: Page) => page.getByRole('tabpanel');
const cards = (page: Page) => panel(page).locator('.ride-list-card');
const tab = (page: Page, name: string) => page.getByRole('tab', { name, exact: true });

test('mock: verified CUSTOMER navigation, compact ACTIVE/HISTORY cards and no detail fan-out', async ({ page }) => {
  const { rides, booking } = await ridesFixture(page); await page.goto('/');
  await expect(page.getByRole('link', { name: 'Vaše aktívne objednávky', exact: false })).toBeVisible(); expect(rides.calls).toHaveLength(0);
  await page.locator('.desktop-navigation').getByRole('link', { name: 'Moje jazdy', exact: true }).click();
  await expect(cards(page)).toHaveCount(2); expect(rides.calls[0]).toEqual({ scope: 'ACTIVE', cursor: null, query: '?scope=ACTIVE&limit=20', method: 'GET' });
  await expect(cards(page).first()).toContainText('6,15'); await expect(cards(page).first()).toContainText('Hotovosť'); await expect(cards(page).first()).toContainText('Economy');
  await expect(panel(page)).not.toContainText('+421'); expect(booking.reads).toBe(0); expect(booking.posts).toHaveLength(0); expect(booking.cancels).toHaveLength(0);
  await tab(page, 'História').click(); await expect(cards(page)).toHaveCount(4);
  for (const text of ['dokončená', 'zrušená', 'uplynula', 'prevádzkovým zásahom']) await expect(panel(page)).toContainText(text);
  await tab(page, 'Aktívne').click(); await expect(cards(page)).toHaveCount(2); expect(rides.calls.map(call => call.scope)).toEqual(['ACTIVE', 'HISTORY']);
});

test('mock: separate verified empty states never masquerade as an API outage', async ({ page }) => {
  const { rides } = await ridesFixture(page); rides.rows = []; await page.goto('/moje-jazdy');
  await expect(page.getByRole('heading', { name: 'Nemáte žiadne aktívne objednávky.' })).toBeVisible(); await expect(panel(page).getByRole('link', { name: 'Objednať novú jazdu', exact: false })).toHaveAttribute('href', '/jazda');
  await tab(page, 'História').click(); await expect(page.getByRole('heading', { name: 'História jázd je zatiaľ prázdna.' })).toBeVisible();
  rides.status = 503; await panel(page).getByRole('button', { name: 'Obnoviť zoznam' }).click();
  await expect(page.getByRole('alert')).toContainText('nedostupná'); await expect(page.getByRole('heading', { name: 'História jázd je zatiaľ prázdna.' })).toHaveCount(0);
});

test('mock: next cursor stays opaque, double click has one request, order/dedup and refresh restart the chain', async ({ page }) => {
  const { rides } = await ridesFixture(page); rides.rows = Array.from({ length: 22 }, (_, index) => rideItem(index + 5));
  await page.goto('/moje-jazdy'); await expect(cards(page)).toHaveCount(20);
  let finish!: () => void; rides.holds.ACTIVE = new Promise(resolve => { finish = resolve; });
  rides.transform = (value, cursor) => cursor ? { ...value, items: [rideItem(5), ...value.items] } : value;
  await panel(page).getByRole('button', { name: 'Načítať ďalšie jazdy' }).evaluate(button => { (button as HTMLButtonElement).click(); (button as HTMLButtonElement).click(); });
  await expect.poll(() => rides.calls.length).toBe(2); expect(rides.calls[1].cursor).toBe('synthetic_cursor_20'); finish();
  await expect(cards(page)).toHaveCount(22); const ids = await cards(page).evaluateAll(elements => elements.map(element => element.querySelector('a')?.getAttribute('href')));
  expect(ids).toEqual(rides.rows.map(row => `/jazdy/${row.bookingId}`)); await expect(panel(page).getByRole('button', { name: 'Načítať ďalšie jazdy' })).toHaveCount(0);
  delete rides.holds.ACTIVE; await panel(page).getByRole('button', { name: 'Obnoviť zoznam' }).click(); await expect(cards(page)).toHaveCount(20);
  expect(rides.calls.at(-1)?.cursor).toBeNull();
});

for (const mode of ['repeated', 'invalid', '400'] as const) test(`mock: ${mode} continuation stops safely and offers a fresh first page`, async ({ page }) => {
  const { rides } = await ridesFixture(page); rides.rows = Array.from({ length: 22 }, (_, index) => rideItem(index + 5));
  await page.goto('/moje-jazdy'); await expect(cards(page)).toHaveCount(20);
  if (mode === 'repeated') rides.transform = (value, cursor) => ({ ...value, nextCursor: cursor });
  if (mode === 'invalid') rides.override = { items: [rideItem(25)], nextCursor: 'bad&owner=other' };
  if (mode === '400') rides.status = 400;
  await panel(page).getByRole('button', { name: 'Načítať ďalšie jazdy' }).click(); await expect(page.getByRole('alert')).toBeVisible(); await expect(cards(page)).toHaveCount(20);
  await expect(panel(page).getByRole('button', { name: 'Načítať ďalšie jazdy' })).toHaveCount(0); expect(rides.calls).toHaveLength(2);
  rides.transform = null; rides.override = undefined; rides.status = 200; await panel(page).getByRole('button', { name: 'Obnoviť zoznam' }).click();
  await expect(page.getByRole('alert')).toHaveCount(0); expect(rides.calls.at(-1)?.cursor).toBeNull();
});

test('mock: next-page 503 preserves loaded rows and explicit retry uses the same cursor', async ({ page }) => {
  const { rides } = await ridesFixture(page); rides.rows = Array.from({ length: 22 }, (_, index) => rideItem(index + 5));
  await page.goto('/moje-jazdy'); await expect(cards(page)).toHaveCount(20); rides.status = 503;
  await panel(page).getByRole('button', { name: 'Načítať ďalšie jazdy' }).click(); await expect(page.getByRole('alert')).toContainText('Doterajšie položky'); await expect(cards(page)).toHaveCount(20);
  rides.status = 200; await panel(page).getByRole('button', { name: 'Načítať ďalšie jazdy' }).click(); await expect(cards(page)).toHaveCount(22);
  expect(rides.calls[2].cursor).toBe(rides.calls[1].cursor);
});

test('mock: delayed HISTORY cannot overwrite ACTIVE and aborted page loading is restartable', async ({ page }) => {
  const { rides } = await ridesFixture(page); let finish!: () => void; rides.holds.HISTORY = new Promise(resolve => { finish = resolve; });
  await page.goto('/moje-jazdy'); await expect(cards(page)).toHaveCount(2); await tab(page, 'História').click();
  await expect(panel(page).getByRole('status')).toContainText('Načítavame'); await tab(page, 'Aktívne').click(); finish();
  await expect(cards(page)).toHaveCount(2); await expect(panel(page)).not.toContainText('dokončená');
  delete rides.holds.HISTORY; await tab(page, 'História').click(); await expect(cards(page)).toHaveCount(4);
  expect(rides.calls.filter(call => call.scope === 'HISTORY')).toHaveLength(2);
});

for (const mode of ['400', '503', 'network', 'DTO', 'timeout'] as const) test(`mock: first-page ${mode} has an explicit error and no invented empty result`, async ({ page }) => {
  await page.clock.install(); const { rides } = await ridesFixture(page); let finish!: () => void;
  if (mode === '400' || mode === '503') rides.status = Number(mode);
  if (mode === 'network') rides.offline = true;
  if (mode === 'DTO') rides.override = { items: [{ ...rideItem(5), contact: { name: 'forbidden' } }], nextCursor: null };
  if (mode === 'timeout') rides.holds.ACTIVE = new Promise(resolve => { finish = resolve; });
  await page.goto('/moje-jazdy'); if (mode === 'timeout') { await expect.poll(() => rides.calls.length).toBe(1); await page.clock.fastForward(15_001); }
  await expect(page.getByRole('alert')).toBeVisible(); await expect(cards(page)).toHaveCount(0); await expect(page.getByText('Nemáte žiadne aktívne objednávky.')).toHaveCount(0);
  expect(rides.calls).toHaveLength(1); if (finish) finish();
});

test('mock: 403 removes both cached tabs until identity is verified again', async ({ page }) => {
  const { rides } = await ridesFixture(page); await page.goto('/moje-jazdy'); await expect(cards(page)).toHaveCount(2);
  await tab(page, 'História').click(); await expect(cards(page)).toHaveCount(4); rides.status = 403;
  await panel(page).getByRole('button', { name: 'Obnoviť zoznam' }).click(); await expect(page.getByRole('alert')).toContainText('oprávnenie');
  await expect(page.locator('.ride-list-card')).toHaveCount(0); await expect(page.getByRole('tab')).toHaveCount(0);
});

test('mock: revoked 401 session removes rows and returns to login', async ({ page }) => {
  const { rides, auth } = await ridesFixture(page); await page.goto('/moje-jazdy'); await expect(cards(page)).toHaveCount(2);
  rides.status = 401; auth.account = null; auth.refreshAccount = null;
  await panel(page).getByRole('button', { name: 'Obnoviť zoznam' }).click(); await expect(page).toHaveURL('/prihlasenie'); await expect(page.locator('.ride-list-card')).toHaveCount(0);
});

for (const mode of ['switch', 'logout', 'generation'] as const) test(`mock: ${mode} during GET invalidates rows/cursors and ignores late results`, async ({ page }) => {
  const { rides, auth } = await ridesFixture(page); await page.goto('/moje-jazdy'); await expect(cards(page)).toHaveCount(2);
  let finish!: () => void; rides.holds.ACTIVE = new Promise(resolve => { finish = resolve; }); await panel(page).getByRole('button', { name: 'Obnoviť zoznam' }).click();
  await expect.poll(() => rides.calls.length).toBe(2); delete rides.holds.ACTIVE; rides.rows = [];
  if (mode !== 'generation') { auth.account = mode === 'logout' ? null : { ...customer, accountId: '10000000-0000-4000-8000-000000000009' }; auth.refreshAccount = auth.account; }
  await page.evaluate(() => { const channel = new BroadcastChannel('taxido-auth'); channel.postMessage('changing'); channel.postMessage('changed'); channel.close(); });
  if (mode === 'logout') await expect(page).toHaveURL('/prihlasenie');
  else await expect(page.getByRole('heading', { name: 'Nemáte žiadne aktívne objednávky.' })).toBeVisible();
  finish(); await expect(page.locator('.ride-list-card')).toHaveCount(0);
});

test('mock: detail cancel and return refresh ACTIVE/HISTORY from the server', async ({ page }) => {
  const { booking } = await ridesFixture(page); await page.goto('/moje-jazdy'); await cards(page).first().getByRole('link', { name: 'Zobraziť detail', exact: false }).click();
  await expect(page.locator('.booking-status')).toContainText('čaká'); await page.getByRole('button', { name: 'Zrušiť objednávku', exact: true }).click(); await page.getByRole('button', { name: 'Áno, zrušiť objednávku' }).click();
  await expect(page.locator('.booking-status')).toContainText('zrušená'); await page.getByRole('main').getByRole('link', { name: 'Moje jazdy', exact: false }).click();
  await expect(cards(page)).toHaveCount(1); await tab(page, 'História').click(); await expect(cards(page)).toHaveCount(5); expect(booking.cancels).toHaveLength(1);
});

test('mock: pending create is not cleared by an empty list, matching detail performs reconciliation without a POST replay', async ({ page }) => {
  const { booking, rides } = await ridesFixture(page); booking.lost = true; await quoteReady(page); await confirmCash(page); await expect(page.getByText(/Výsledok objednávky sa nepodarilo potvrdiť/)).toBeVisible();
  const original = await page.evaluate(() => sessionStorage.getItem('taxido-pending-booking-v1')); rides.rows = [];
  await page.goto('/moje-jazdy'); await expect(page.getByRole('heading', { name: 'Nemáte žiadne aktívne objednávky.' })).toBeVisible(); expect(await page.evaluate(() => sessionStorage.getItem('taxido-pending-booking-v1'))).toBe(original);
  rides.rows = [rideItem(5)]; await panel(page).getByRole('button', { name: 'Obnoviť zoznam' }).click(); await expect(cards(page)).toHaveCount(1);
  expect(await page.evaluate(() => sessionStorage.getItem('taxido-pending-booking-v1'))).toBe(original);
  await cards(page).getByRole('link', { name: 'Zobraziť detail', exact: false }).click(); await expect(page.locator('.booking-status')).toBeVisible();
  expect(await page.evaluate(() => sessionStorage.getItem('taxido-pending-booking-v1'))).toBeNull(); expect(booking.posts).toHaveLength(1);
});

test('mock: independent browser context logs in with no local IDs, discovers all pages and refreshes server status', async ({ page, browser }) => {
  const a = await ridesFixture(page); a.rides.rows = Array.from({ length: 22 }, (_, index) => rideItem(index + 5)); await page.goto('/moje-jazdy'); await expect(cards(page)).toHaveCount(20);
  const second = await browser.newContext({ baseURL: 'http://127.0.0.1:4173' });
  try {
    const bPage = await second.newPage(); const b = await ridesFixture(bPage); b.rides.rows = a.rides.rows; b.auth.account = null; b.auth.refreshAccount = null;
    await second.route('**/*', route => new URL(route.request().url()).origin === 'http://127.0.0.1:4173' ? route.fallback() : route.abort());
    await bPage.goto('/prihlasenie'); expect(await bPage.evaluate(() => sessionStorage.length + localStorage.length)).toBe(0);
    await bPage.getByLabel('Email', { exact: true }).fill(customer.email); await bPage.getByLabel('Heslo', { exact: true }).fill('synthetic-test-password'); await bPage.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click();
    await bPage.locator('.desktop-navigation').getByRole('link', { name: 'Moje jazdy', exact: true }).click(); await expect(cards(bPage)).toHaveCount(20);
    await panel(bPage).getByRole('button', { name: 'Načítať ďalšie jazdy' }).click(); await expect(cards(bPage)).toHaveCount(22);
    await cards(bPage).first().getByRole('link', { name: 'Zobraziť detail', exact: false }).click(); await expect(bPage.locator('.booking-status')).toContainText('čaká');
    b.booking.view.status = 'ASSIGNED'; await bPage.getByRole('button', { name: 'Overiť aktuálny stav' }).click(); await expect(bPage.locator('.booking-status')).toContainText('priradený');
    expect(await bPage.evaluate(() => sessionStorage.length + localStorage.length)).toBe(0); expect(b.booking.posts).toHaveLength(0);
  } finally { await second.close(); }
});

for (const identity of [null, driver, { ...driver, roles: ['ADMIN'] }]) test(`mock: ${identity?.roles[0] ?? 'anonymous'} has no rides navigation or list request`, async ({ page }) => {
  const auth = await authFixture(page, identity); auth.refreshAccount = identity; await page.goto('/');
  await expect(page.locator('.desktop-navigation')).not.toContainText('Moje jazdy'); await page.setViewportSize({ width: 375, height: 900 }); await page.getByRole('button', { name: 'Menu', exact: true }).click();
  await expect(page.getByRole('navigation', { name: 'Mobilná navigácia' })).not.toContainText('Moje jazdy'); await page.goto('/moje-jazdy');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(identity ? 'Prístup nie je povolený.' : 'Prihláste sa.');
});

test('mock: Google-only customer can discover rides without password credentials', async ({ page }) => {
  const { auth } = await ridesFixture(page); auth.password = false; auth.googleLinked = true; await page.goto('/moje-jazdy'); await expect(cards(page)).toHaveCount(2);
});

for (const colorScheme of ['light', 'dark'] as const) for (const width of [320, 375, 1440]) test(`mock: my rides ${width}px ${colorScheme}, keyboard, WCAG and 200% text`, async ({ page }) => {
  await ridesFixture(page); await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme, reducedMotion: 'reduce' }); await page.goto('/moje-jazdy'); await expect(cards(page)).toHaveCount(2);
  await tab(page, 'Aktívne').focus(); await page.keyboard.press('ArrowRight'); await expect(tab(page, 'História')).toBeFocused(); await expect(cards(page)).toHaveCount(4);
  for (const name of ['História', 'Aktívne']) {
    await tab(page, name).click();
    expect((await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze()).violations).toEqual([]);
    if (width !== 320) await page.screenshot({ path: fileURLToPath(new URL(`../../docs/product/web-my-rides-evidence/${name === 'Aktívne' ? 'active' : 'history'}-${width}-${colorScheme}.png`, import.meta.url)), fullPage: true });
    const style = await page.addStyleTag({ content: 'html { font-size: 200%; }' }); expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true); await style.evaluate(node => node.parentNode?.removeChild(node));
  }
  if (width < 1024) { await page.getByRole('button', { name: 'Menu', exact: true }).click(); await expect(page.getByRole('navigation', { name: 'Mobilná navigácia' }).getByRole('link', { name: 'Moje jazdy', exact: true })).toBeVisible(); }
});
