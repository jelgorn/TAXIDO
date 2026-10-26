import { test, expect } from './fixtures';
import AxeBuilder from '@axe-core/playwright';
import { customer } from './helpers/auth';
import { admin } from './helpers/dispatch';
import { driverFixture } from './helpers/driver';
import { bookingId, offerId, otherOfferId } from '../src/test/driver-fixtures';

test.describe('I17 explicit mock backend', () => {
  for (const identity of [null, customer, admin]) test(`${identity?.roles[0] ?? 'anonymous'} has no DRIVER access`, async ({ page }) => {
    const { state } = await driverFixture(page, identity); await page.goto('/vodic');
    if (!identity) await expect(page).toHaveURL('/prihlasenie'); else await expect(page.getByRole('heading', { name: 'Prístup nie je povolený.' })).toBeVisible();
    expect(state.requests).toEqual([]);
  });
  test('DRIVER navigation, distinct approval/presence/vehicle and exact online/offline body', async ({ page }) => {
    const { state } = await driverFixture(page); await page.goto('/vodic'); await expect(page.getByRole('navigation', { name: 'Hlavná navigácia' }).getByRole('link', { name: 'Vodič', exact: true })).toBeVisible();
    await expect(page.getByRole('heading', { name: 'Dostupnosť: OFFLINE' })).toBeVisible(); await expect(page.getByText('I17TEST', { exact: true })).toBeVisible();
    await page.getByRole('button', { name: 'Prejsť ONLINE', exact: true }).click(); await expect(page.getByRole('heading', { name: 'Dostupnosť: ONLINE' })).toBeVisible(); await page.getByRole('button', { name: 'Prejsť OFFLINE', exact: true }).click(); await expect(page.getByRole('heading', { name: 'Dostupnosť: OFFLINE' })).toBeVisible(); expect(state.presence).toEqual([{ online: true }, { online: false }]);
  });
  test('unapproved profile cannot go online; missing profile/vehicle remain explicit', async ({ page }) => {
    const { state } = await driverFixture(page); state.profile.approvalStatus = 'PENDING'; state.noVehicle = true; await page.goto('/vodic'); await expect(page.getByRole('button', { name: 'Prejsť ONLINE', exact: true })).toBeDisabled(); await expect(page.getByText('Nemáte aktuálne priradené vozidlo.', { exact: true })).toBeVisible();
    state.missingProfile = true; await page.getByRole('button', { name: 'Obnoviť profil' }).click(); await expect(page.getByText(/Vodičský profil ešte nebol vytvorený/)).toBeVisible(); expect(state.presence).toEqual([]);
  });
  test('presence response loss reads actual profile before another decision', async ({ page }) => {
    const { state } = await driverFixture(page); state.presenceLoss = true; await page.goto('/vodic'); await page.getByRole('button', { name: 'Prejsť ONLINE', exact: true }).click(); await expect(page.getByRole('heading', { name: 'Dostupnosť: ONLINE' })).toBeVisible(); expect(state.presence).toHaveLength(1); expect(state.requests.filter(path => path === 'GET /drivers/me').length).toBeGreaterThan(1);
  });
  test('page/size offer pagination, detail read and manual first page refresh', async ({ page }) => {
    const { state } = await driverFixture(page); state.hasNext = true; await page.goto('/vodic/ponuky'); await page.getByRole('button', { name: 'Ďalšie ponuky' }).click(); await expect(page.getByRole('button', { name: `Otvoriť ponuku ${otherOfferId}` })).toBeVisible();
    await page.getByRole('button', { name: `Otvoriť ponuku ${otherOfferId}` }).click(); await expect(page.getByRole('heading', { name: 'Približná oblasť trasy' })).toBeVisible(); await page.getByRole('button', { name: 'Obnoviť ponuky od začiatku' }).click(); await expect(page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` })).toBeVisible(); expect(state.requests).toContain('GET /drivers/me/offers?page=1&size=20'); expect(state.decisions).toEqual([]);
  });
  for (const kind of ['accept', 'decline'] as const) test(`${kind} needs current detail and explicit confirmation, blocks double click and has no body/key`, async ({ page }) => {
    const { state } = await driverFixture(page); await page.goto('/vodic/ponuky'); await page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` }).click(); await page.getByRole('button', { name: kind === 'accept' ? 'Prijať ponuku' : 'Odmietnuť ponuku', exact: true }).click(); expect(state.decisions).toEqual([]);
    await expect(page.getByRole('region', { name: 'Potvrdenie rozhodnutia' })).toContainText(offerId); await page.getByRole('button', { name: kind === 'accept' ? 'Potvrdiť prijatie' : 'Potvrdiť odmietnutie', exact: true }).dblclick();
    await expect(page.getByRole('heading', { name: kind === 'accept' ? 'Prijatie potvrdené serverom: ASSIGNED v čase potvrdenia.' : 'Odmietnutie potvrdené serverom: DECLINED.' })).toBeVisible(); expect(state.decisions).toEqual([{ path: `/drivers/me/offers/${offerId}/${kind}`, body: null, key: undefined }]);
    if (kind === 'accept') { await page.reload(); await expect(page.locator('.driver-active-status')).toContainText('ASSIGNED'); expect(state.decisions).toHaveLength(1); await page.getByRole('navigation', { name: 'Vodičská navigácia' }).getByRole('link', { name: 'Aktívna jazda', exact: true }).click(); await expect(page.getByRole('heading', { name: 'Aktívna jazda', exact: true })).toBeVisible(); await expect(page.locator('.driver-active-status')).toContainText(bookingId); }
  });
  for (const status of ['EXPIRED', 'REVOKED', 'ACCEPTED', 'DECLINED']) test(`${status} with actionable=false has no new decision even if timestamp is in the past`, async ({ page }) => {
    const { state } = await driverFixture(page); Object.assign(state.offers[0], { status, effectiveStatus: status, actionable: false }); await page.goto('/vodic/ponuky'); await page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` }).click(); await expect(page.getByText('Server označil ponuku ako neakčnú. Nové rozhodnutie nie je dostupné.')).toBeVisible(); await expect(page.getByRole('button', { name: 'Prijať ponuku', exact: true })).toHaveCount(0); expect(state.decisions).toEqual([]);
  });
  test('409 refreshes detail/list/active without optimistic ASSIGNED or automatic POST', async ({ page }) => {
    const { state } = await driverFixture(page); state.commandError = 409; await page.goto('/vodic/ponuky'); await page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` }).click(); await page.getByRole('button', { name: 'Prijať ponuku', exact: true }).click(); state.offers[0].actionable = false;
    await page.getByRole('button', { name: 'Potvrdiť prijatie', exact: true }).click(); await expect(page.getByRole('alert')).toContainText('OFFER_NOT_ACTIONABLE'); await expect(page.locator('.driver-active-status')).toHaveCount(0); expect(state.decisions).toHaveLength(1); expect(state.requests.filter(path => path === 'GET /drivers/me/offers?page=0&size=20').length).toBeGreaterThan(1);
  });
  test('lost committed accept automatically reconciles only through reads', async ({ page }) => {
    const { state } = await driverFixture(page); state.loseCommand = true; await page.goto('/vodic/ponuky'); await page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` }).click(); await page.getByRole('button', { name: 'Prijať ponuku', exact: true }).click(); await page.getByRole('button', { name: 'Potvrdiť prijatie', exact: true }).click(); await expect(page.getByRole('heading', { name: 'Prijatie overené cez ponuku a aktívnu jazdu: ASSIGNED.' })).toBeVisible(); expect(state.decisions).toHaveLength(1);
  });
  test('unconfirmed accept survives reload and active 404; explicit retry uses original offer', async ({ page }) => {
    const { state } = await driverFixture(page); state.loseCommand = true; state.holdReconciliation = true; await page.goto('/vodic/ponuky'); await page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` }).click(); await page.getByRole('button', { name: 'Prijať ponuku', exact: true }).click(); await page.getByRole('button', { name: 'Potvrdiť prijatie', exact: true }).click(); await expect(page.getByRole('region', { name: 'Nepotvrdený vodičský príkaz' })).toContainText(offerId);
    await page.reload(); await expect(page.getByRole('region', { name: 'Nepotvrdený vodičský príkaz' })).toContainText(bookingId); expect(state.decisions).toHaveLength(1); state.holdReconciliation = false;
    await page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' }).click(); await expect(page.getByRole('heading', { name: 'Prijatie potvrdené serverom: ASSIGNED v čase potvrdenia.' })).toBeVisible(); expect(state.decisions.map(value => value.path)).toEqual([`/drivers/me/offers/${offerId}/accept`, `/drivers/me/offers/${offerId}/accept`]);
  });
  test('503 is an outage rather than empty offers and refresh can recover', async ({ page }) => {
    const { state } = await driverFixture(page); state.readError = 503; await page.goto('/vodic/ponuky'); await expect(page.getByRole('alert').first()).toContainText('503'); await expect(page.getByText('Na tejto stránke nemáte žiadne ponuky.')).toHaveCount(0); state.readError = 0; await page.getByRole('button', { name: 'Obnoviť ponuky od začiatku' }).click(); await expect(page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` })).toBeVisible();
  });
  test('401 expiration and role switch disconnect all old DRIVER content', async ({ page }) => {
    const { state, auth } = await driverFixture(page); await page.goto('/vodic/ponuky'); await expect(page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` })).toBeVisible(); auth.expired = true; auth.refreshStatus = 401; state.readError = 401;
    await page.getByRole('button', { name: 'Obnoviť ponuky od začiatku' }).click(); await expect(page).toHaveURL('/prihlasenie'); await expect(page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` })).toHaveCount(0);
    auth.expired = false; auth.account = customer; await page.goto('/vodic'); await expect(page.getByRole('heading', { name: 'Prístup nie je povolený.' })).toBeVisible();
  });
  test('account switch while an offer detail is in flight cannot expose its late result', async ({ page }) => {
    const { auth } = await driverFixture(page); let release!: () => void; const gate = new Promise<void>(resolve => { release = resolve; });
    await page.route(`**/api/v1/drivers/me/offers/${offerId}`, async route => { await gate; await route.fulfill({ status: 503, json: { status: 503, code: 'DISPATCH_UNAVAILABLE', message: 'old' } }).catch(() => {}); });
    await page.goto('/vodic/ponuky'); await page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` }).click(); await expect(page.getByText('Overujeme detail ponuky…')).toBeVisible(); auth.account = customer; await page.evaluate(() => window.dispatchEvent(new Event('focus'))); release(); await expect(page.getByRole('heading', { name: 'Prístup nie je povolený.' })).toBeVisible(); await expect(page.locator('.driver-panel')).toHaveCount(0);
  });
  test('mobile/desktop light/dark, keyboard, axe and 200% text; storage contains no route data', async ({ page }) => {
    await driverFixture(page); await page.goto('/vodic/ponuky'); await page.getByRole('button', { name: `Otvoriť ponuku ${offerId}` }).click();
    for (const colorScheme of ['light', 'dark'] as const) for (const width of [320, 375, 768, 1440]) { await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme }); expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true); }
    await page.getByRole('button', { name: 'Prijať ponuku', exact: true }).focus(); await page.keyboard.press('Tab'); await expect(page.getByRole('button', { name: 'Odmietnuť ponuku', exact: true })).toBeFocused(); expect((await new AxeBuilder({ page }).analyze()).violations).toEqual([]);
    await page.setViewportSize({ width: 375, height: 960 }); await page.evaluate(() => { document.documentElement.style.fontSize = '200%'; }); expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true); expect(await page.evaluate(() => Object.keys(sessionStorage).filter(key => key.startsWith('taxido.driver.pending.')))).toEqual([]);
  });
});
