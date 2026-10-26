import { test, expect } from './fixtures';
import AxeBuilder from '@axe-core/playwright';
import { activeRideFixture, confirmStep } from './helpers/active-ride';
import { activeBooking, at, bookingId, vehicleId } from '../src/test/driver-fixtures';
import { customer } from './helpers/auth';

test.describe('I18 explicit mock backend', () => {
  test('exact stops, contact, three explicit confirmations and server completion receipt', async ({ page }) => {
    const { ride } = await activeRideFixture(page); await page.goto('/vodic/aktivna-jazda'); await expect(page.getByText('Synthetic I18 A', { exact: true })).toBeVisible();
    await expect(page.getByText('Zemepisná šírka: 48.123456', { exact: false })).toBeVisible(); await expect(page.getByRole('button', { name: 'Začať jazdu', exact: true })).toHaveCount(0);
    await page.getByRole('button', { name: 'Potvrdiť príchod', exact: true }).click(); expect(ride.posts).toEqual([]); await page.getByRole('button', { name: 'Späť', exact: true }).click(); expect(ride.posts).toEqual([]);
    await confirmStep(page, 'Potvrdiť príchod'); await expect(page.locator('.driver-active-status')).toContainText('ARRIVED'); await confirmStep(page, 'Začať jazdu'); await expect(page.locator('.driver-active-status')).toContainText('IN_PROGRESS');
    await confirmStep(page, 'Dokončiť jazdu'); await expect(page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toContainText(bookingId);
    await expect(page.getByText('Služba nevrátila žiadnu aktívnu jazdu.', { exact: true })).toBeVisible(); await expect(page.getByText('Synthetic I18 A', { exact: true })).toHaveCount(0); expect(ride.posts.map(path => path.split('/').at(-1))).toEqual(['arrive', 'start', 'complete']); await expect(page).toHaveURL('/vodic/aktivna-jazda');
  });
  test('ARRIVED reload and reconnect only read; OFFLINE does not finish the ride', async ({ page }) => {
    const { state, ride } = await activeRideFixture(page); Object.assign(state.active!, { status: 'ARRIVED', arrivedAt: at }); await page.goto('/vodic/aktivna-jazda'); await expect(page.getByRole('button', { name: 'Začať jazdu', exact: true })).toBeEnabled(); await page.reload(); await page.evaluate(() => window.dispatchEvent(new Event('online'))); await expect(page.getByRole('button', { name: 'Začať jazdu', exact: true })).toBeEnabled(); expect(ride.posts).toEqual([]);
  });
  test('lost complete, reload, route change and old A replay preserve active B and its newly read contact', async ({ page }) => {
    const { state, ride } = await activeRideFixture(page); Object.assign(state.active!, { status: 'IN_PROGRESS', arrivedAt: at, startedAt: at }); ride.loseNext = true;
    await page.goto('/vodic/aktivna-jazda'); await confirmStep(page, 'Dokončiť jazdu'); await expect(page.getByRole('region', { name: 'Nepotvrdený vodičský príkaz' })).toContainText(bookingId); await expect(page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toHaveCount(0); await expect(page.getByText('Synthetic I18 A', { exact: true })).toHaveCount(0);
    await page.reload(); await expect(page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' })).toBeEnabled(); expect(ride.posts).toHaveLength(1);
    state.active = { ...activeBooking, bookingId: vehicleId }; ride.contactId = vehicleId;
    await page.getByRole('button', { name: 'Obnoviť aktívnu jazdu', exact: true }).click(); await expect(page.locator('.driver-active-status')).toContainText(vehicleId); await expect(page.getByText('Synthetic I18 B', { exact: true })).toBeVisible(); await expect(page.getByRole('button', { name: 'Potvrdiť príchod', exact: true })).toBeDisabled();
    await page.getByRole('link', { name: 'Ponuky jázd', exact: true }).click(); await expect(page.getByRole('region', { name: 'Nepotvrdený vodičský príkaz' })).toContainText(bookingId); await page.getByRole('button', { name: 'Zopakovať pôvodný príkaz' }).click(); await expect(page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toContainText(bookingId);
    await page.getByRole('link', { name: 'Aktívna jazda', exact: true }).click(); await expect(page.locator('.driver-active-status')).toContainText(vehicleId); await expect(page.getByText('Synthetic I18 B', { exact: true })).toBeVisible(); expect(ride.posts).toEqual(Array(2).fill(`/api/v1/drivers/me/bookings/${bookingId}/complete`));
  });
  test('lost arrival is reconciled as server current state without automatic POST', async ({ page }) => {
    const { ride } = await activeRideFixture(page); ride.loseNext = true; await page.goto('/vodic/aktivna-jazda'); await confirmStep(page, 'Potvrdiť príchod'); await expect(page.getByRole('heading', { name: /Server potvrdil aktuálny stav ARRIVED/ })).toBeVisible(); expect(ride.posts).toHaveLength(1); await expect(page.getByRole('button', { name: 'Začať jazdu', exact: true })).toBeEnabled();
  });
  test('mismatched contact is never displayed and prevents mutations until revalidation', async ({ page }) => {
    const { ride } = await activeRideFixture(page); ride.contactId = vehicleId; await page.goto('/vodic/aktivna-jazda'); await expect(page.getByRole('alert')).toContainText('overiteľné'); await expect(page.getByText('Synthetic I18 B', { exact: true })).toHaveCount(0); await expect(page.getByRole('button', { name: 'Potvrdiť príchod', exact: true })).toBeDisabled();
  });
  test('abort removes contact and active controls on next read', async ({ page }) => {
    const { state, ride } = await activeRideFixture(page); await page.goto('/vodic/aktivna-jazda'); await expect(page.getByText('Synthetic I18 A', { exact: true })).toBeVisible(); state.active = null; await page.getByRole('button', { name: 'Obnoviť aktívnu jazdu', exact: true }).click(); await expect(page.getByText('Synthetic I18 A', { exact: true })).toHaveCount(0); await expect(page.getByRole('button', { name: 'Potvrdiť príchod', exact: true })).toHaveCount(0); expect(ride.posts).toEqual([]);
  });
  test('suspension, contact 404 and unavailable backend disable new lifecycle commands', async ({ page }) => {
    const { state, ride } = await activeRideFixture(page); ride.contactError = 404; state.profile.approvalStatus = 'SUSPENDED'; await page.goto('/vodic/aktivna-jazda'); await expect(page.getByRole('button', { name: 'Potvrdiť príchod', exact: true })).toBeDisabled(); await expect(page.getByText(/Kontakt zákazníka nie je dostupný/)).toBeVisible();
    state.profile.approvalStatus = 'APPROVED'; ride.contactError = 0; state.readError = 503; await page.getByRole('button', { name: 'Obnoviť aktívnu jazdu', exact: true }).click(); await expect(page.getByRole('alert').first()).toContainText('503'); await expect(page.getByRole('button', { name: 'Potvrdiť príchod', exact: true })).toBeDisabled(); expect(ride.posts).toEqual([]);
  });
  test('role boundary removes in-flight contact and all driver content', async ({ page }) => {
    const { auth } = await activeRideFixture(page); await page.goto('/vodic/aktivna-jazda'); await expect(page.getByText('Synthetic I18 A', { exact: true })).toBeVisible(); auth.account = customer; await page.evaluate(() => window.dispatchEvent(new Event('focus'))); await expect(page.getByRole('heading', { name: 'Prístup nie je povolený.' })).toBeVisible(); await expect(page.getByText('Synthetic I18 A', { exact: true })).toHaveCount(0);
  });
  test('blocked storage fails closed before lifecycle POST', async ({ page }) => {
    const { ride } = await activeRideFixture(page); await page.addInitScript(() => { Storage.prototype.setItem = () => { throw new Error('synthetic blocked storage'); }; }); await page.goto('/vodic/aktivna-jazda'); await confirmStep(page, 'Potvrdiť príchod'); await expect(page.getByRole('alert')).toContainText('Recovery úložisko'); expect(ride.posts).toEqual([]);
  });
  test('invalid completion response remains uncertain, never shows receipt', async ({ page }) => {
    const { state, ride } = await activeRideFixture(page); Object.assign(state.active!, { status: 'IN_PROGRESS', arrivedAt: at, startedAt: at }); ride.malformed = true; await page.goto('/vodic/aktivna-jazda'); await confirmStep(page, 'Dokončiť jazdu'); await expect(page.getByRole('region', { name: 'Nepotvrdený vodičský príkaz' })).toContainText(bookingId); await expect(page.getByRole('region', { name: 'Potvrdenie dokončenia jazdy' })).toHaveCount(0);
    expect(await page.evaluate(() => Object.values(sessionStorage).join(''))).not.toMatch(/Synthetic|421900|48\.123456|stops|customer/);
  });
  test('responsive light/dark, keyboard confirmations and axe across all active states', async ({ page }) => {
    const { state } = await activeRideFixture(page); await page.goto('/vodic/aktivna-jazda');
    for (const status of ['ASSIGNED', 'ARRIVED', 'IN_PROGRESS']) {
      Object.assign(state.active!, { status, arrivedAt: status === 'ASSIGNED' ? null : at, startedAt: status === 'IN_PROGRESS' ? at : null }); await page.getByRole('button', { name: 'Obnoviť aktívnu jazdu', exact: true }).click(); await expect(page.getByText('Synthetic I18 A', { exact: true })).toBeVisible();
      for (const colorScheme of ['light', 'dark'] as const) for (const width of [320, 375, 768, 1440]) { await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme }); expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true); }
      expect((await new AxeBuilder({ page }).analyze()).violations).toEqual([]);
    }
    await page.getByRole('button', { name: 'Dokončiť jazdu', exact: true }).focus(); await page.keyboard.press('Enter'); await expect(page.getByRole('region', { name: 'Potvrdenie: Dokončiť jazdu' })).toContainText('uvoľní rezervovanú kapacitu'); await page.keyboard.press('Tab'); await expect(page.getByRole('button', { name: 'Áno, dokončiť jazdu', exact: true })).toBeFocused(); await page.keyboard.press('Tab'); await page.keyboard.press('Enter'); await expect(page.getByRole('region', { name: 'Potvrdenie: Dokončiť jazdu' })).toHaveCount(0);
    await page.setViewportSize({ width: 375, height: 960 }); await page.evaluate(() => { document.documentElement.style.fontSize = '200%'; }); expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  });
});
