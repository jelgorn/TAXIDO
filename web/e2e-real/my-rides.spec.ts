import { test, expect, type Page } from '@playwright/test';
import { readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

test.skip(process.env.TAXIDO_REAL_RIDES_E2E !== 'yes', 'Requires a new isolated Spring/PostgreSQL/Google Routes stub fixture.');

test('real Spring/PostgreSQL: new browser context logs in after device A logout, discovers server rides and opens current detail', async ({ page, browser, context }) => {
  const fixture = JSON.parse(await readFile(fileURLToPath(new URL('../../backend/target/i06-browser-fixture.json', import.meta.url)), 'utf8')) as { email: string; password: string };
  expect(fixture.email).toBe('i06-customer@example.test');
  const external: string[] = [], forbidden: string[] = [];
  const protect = async (target: typeof context) => target.route('**/*', route => {
    const url = new URL(route.request().url());
    if (url.origin !== 'http://127.0.0.1:4174') { external.push(url.origin); return route.abort(); }
    if (/\/api\/v1\/(driver|admin|dispatch)/.test(url.pathname)) { forbidden.push(url.pathname); return route.abort(); }
    return route.continue();
  });
  const login = async (target: Page) => {
    await target.goto('/prihlasenie'); await target.getByLabel('Email', { exact: true }).fill(fixture.email); await target.getByLabel('Heslo', { exact: true }).fill(fixture.password);
    await target.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click(); await expect(target.locator('.auth-identity')).toHaveText(fixture.email);
  };
  await protect(context); await login(page); await page.goto('/profil');
  await page.getByLabel('Meno', { exact: true }).fill('Isolated'); await page.getByLabel('Priezvisko', { exact: true }).fill('Customer'); await page.getByLabel('Telefón', { exact: true }).fill('+421905123456');
  await page.getByRole('button', { name: 'Vytvoriť profil', exact: false }).click(); await expect(page.getByText(/Profil je pripravený/)).toBeVisible();
  const ids: string[] = [];
  for (let i = 0; i < 2; i++) {
    await page.goto('/jazda');
    for (const [label, value] of [['Vyzdvihnutie: zemepisná šírka', '48.1'], ['Vyzdvihnutie: zemepisná dĺžka', '17.1'], ['Cieľ: zemepisná šírka', '48.4'], ['Cieľ: zemepisná dĺžka', '17.4']]) await page.getByLabel(label, { exact: true }).fill(value);
    await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click(); await page.getByRole('button', { name: 'Pokračovať na potvrdenie jazdy' }).click();
    await page.getByRole('checkbox', { name: 'Potvrdzujem objednávku a platbu v hotovosti.' }).check();
    const posted = page.waitForResponse(response => new URL(response.url()).pathname === '/api/v1/bookings' && response.request().method() === 'POST');
    await page.getByRole('button', { name: 'Potvrdiť objednávku s platbou v hotovosti' }).click(); const created = await posted;
    expect(created.status()).toBe(201); ids.push((await created.json()).bookingId); await expect(page.locator('.booking-status')).toContainText('čaká');
  }
  await page.goto('/prihlasenie'); await page.getByRole('button', { name: 'Odhlásiť sa', exact: true }).click(); await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeVisible();
  const deviceB = await browser.newContext({ baseURL: 'http://127.0.0.1:4174' });
  try {
    await protect(deviceB); const second = await deviceB.newPage(); const listRequests: string[] = [], details: string[] = [], mutations: string[] = [];
    second.on('request', request => {
      const url = new URL(request.url());
      if (url.pathname === '/api/v1/bookings') { listRequests.push(url.search); if (request.method() !== 'GET') mutations.push(request.method()); }
      else if (/\/api\/v1\/bookings\/[0-9a-f-]+$/.test(url.pathname)) details.push(request.method());
    });
    await second.goto('/prihlasenie'); expect(await second.evaluate(() => sessionStorage.length + localStorage.length)).toBe(0);
    await login(second); await second.locator('.desktop-navigation').getByRole('link', { name: 'Moje jazdy', exact: true }).click();
    const visibleCards = second.getByRole('tabpanel').locator('.ride-list-card');
    await expect(visibleCards).toHaveCount(2);
    const hrefs = await visibleCards.locator('a').evaluateAll(elements => elements.map(element => element.getAttribute('href')));
    expect(hrefs).toEqual([`/jazdy/${ids[1]}`, `/jazdy/${ids[0]}`]); expect(details).toEqual([]); expect(mutations).toEqual([]);
    expect(await second.evaluate(() => sessionStorage.length + localStorage.length)).toBe(0);
    for (const colorScheme of ['light', 'dark'] as const) for (const width of [375, 1440]) {
      await second.setViewportSize({ width, height: 960 }); await second.emulateMedia({ colorScheme });
      await second.screenshot({ path: fileURLToPath(new URL(`../../docs/product/web-my-rides-evidence/real-active-${width}-${colorScheme}.png`, import.meta.url)), fullPage: true });
    }
    await visibleCards.first().getByRole('link', { name: 'Zobraziť detail', exact: false }).click(); await expect(second.locator('.booking-status')).toContainText('čaká');
    expect(details.length).toBeGreaterThan(0);
    await second.getByRole('button', { name: 'Zrušiť objednávku', exact: true }).click(); await second.getByRole('button', { name: 'Áno, zrušiť objednávku' }).click(); await expect(second.locator('.booking-status')).toContainText('zrušená');
    await second.getByRole('main').getByRole('link', { name: 'Moje jazdy', exact: false }).click(); await expect(visibleCards).toHaveCount(1);
    await second.getByRole('tab', { name: 'História', exact: true }).click(); await expect(visibleCards).toHaveCount(1); await expect(visibleCards).toContainText('zrušená');
    expect(listRequests.every(query => query === '?scope=ACTIVE&limit=20' || query === '?scope=HISTORY&limit=20')).toBe(true);
    expect(mutations).toEqual([]); expect(await second.evaluate(() => sessionStorage.length + localStorage.length)).toBe(0); expect(external).toEqual([]); expect(forbidden).toEqual([]);
    await writeFile(fileURLToPath(new URL('../../docs/product/web-my-rides-evidence/real-results.json', import.meta.url)), JSON.stringify({ scenario: 'Real Spring/PostgreSQL, two separate browser contexts; synthetic identities/tariff, local Google Routes HTTP stub', createdOnDeviceA: 2, deviceALogout: true, deviceBInitiallyEmptyStorage: true, discoveredActiveOnDeviceB: 2, activeAfterCancel: 1, historyAfterCancel: 1, listMutations: 0, detailFetchedOnlyAfterClick: true, deviceBStorageAfterFlow: 0, externalRequests: external.length, forbiddenRequests: forbidden.length }, null, 2) + '\n');
  } finally { await deviceB.close(); }
});
