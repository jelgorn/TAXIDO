import { test, expect } from './fixtures';
import AxeBuilder from '@axe-core/playwright';
import { customer, driver } from './helpers/auth';
import { admin, at, bookingA, bookingB, candidate, candidateCursor, chooseOffer, dispatchFixture, driverA, driverB, prepareAbort, queueCursor, queueItem } from './helpers/dispatch';

test.describe('I16 explicit mock backend', () => {
  test('anonymous ADMIN route returns to cookie login', async ({ page }) => {
    await dispatchFixture(page, null); await page.goto('/admin/dispecing'); await expect(page).toHaveURL('/prihlasenie'); await expect(page.getByRole('heading', { name: 'Dispečing', exact: true })).toHaveCount(0);
  });
  for (const identity of [customer, driver]) test(`${identity.roles[0]} without ADMIN gets 403 and no dispatch navigation`, async ({ page }) => {
    const { state } = await dispatchFixture(page, identity); await page.goto('/admin/dispecing'); await expect(page.getByRole('heading', { name: 'Prístup nie je povolený.' })).toBeVisible();
    await expect(page.getByRole('link', { name: 'Dispečing', exact: true })).toHaveCount(0); expect(state.queues).toEqual([]);
  });
  test('ADMIN queue paginates, deduplicates and refreshes from first page', async ({ page }) => {
    const { state } = await dispatchFixture(page); state.queueNext = queueCursor; await page.goto('/admin/dispecing');
    await expect(page.getByRole('navigation', { name: 'Hlavná navigácia' }).getByRole('link', { name: 'Dispečing' })).toBeVisible();
    await page.getByRole('button', { name: 'Ďalšie objednávky' }).click(); await expect(page.getByRole('button', { name: /Vybrať objednávku / })).toHaveCount(2);
    await page.getByRole('button', { name: 'Obnoviť objednávky' }).click(); await expect(page.getByRole('button', { name: /Vybrať objednávku / })).toHaveCount(1);
    expect(state.queues).toEqual(['?limit=20', `?limit=20&cursor=${queueCursor}`, '?limit=20']);
  });
  test('cursor loop fails closed and first-page refresh recovers', async ({ page }) => {
    const { state } = await dispatchFixture(page); state.queueNext = queueCursor; state.loop = true; await page.goto('/admin/dispecing'); await page.getByRole('button', { name: 'Ďalšie objednávky' }).click();
    await expect(page.getByRole('alert')).toContainText('overiteľnú'); await expect(page.getByRole('button', { name: /Vybrať objednávku / })).toHaveCount(0);
    state.queueNext = null; await page.getByRole('button', { name: 'Obnoviť objednávky' }).click(); await expect(page.getByRole('button', { name: /Vybrať objednávku / })).toHaveCount(1);
  });
  test('loading, empty, 503, readiness and candidate pagination stay distinct', async ({ page }) => {
    const { state } = await dispatchFixture(page); state.queue = []; await page.goto('/admin/dispecing'); await expect(page.getByText('Žiadne čakajúce objednávky.')).toBeVisible();
    state.queue = [queueItem()]; state.queueError = 503; await page.getByRole('button', { name: 'Obnoviť objednávky' }).click(); await expect(page.getByRole('alert')).toContainText('503');
    state.queueError = 0; await page.getByRole('button', { name: 'Obnoviť objednávky' }).click(); state.ready = false;
    await page.getByRole('button', { name: `Vybrať objednávku ${bookingA}` }).click(); await expect(page.getByText(/Vytváranie ponúk je vypnuté/)).toBeVisible();
    state.ready = true; state.candidates = []; await page.getByRole('button', { name: 'Obnoviť kandidátov' }).click(); await expect(page.getByText('Pri čítaní nebol dostupný vhodný kandidát.')).toBeVisible();
    state.candidates = [candidate()]; state.candidateNext = candidateCursor; await page.getByRole('button', { name: 'Obnoviť kandidátov' }).click();
    state.candidates = [candidate(driverB)]; state.candidateNext = null; await page.getByRole('button', { name: 'Ďalší kandidáti' }).click(); await expect(page.getByRole('button', { name: /Vybrať vodiča / })).toHaveCount(2);
    expect(state.candidateQueries.at(-1)).toBe(`?limit=20&cursor=${candidateCursor}`);
  });
  test('explicit offer confirmation, double click, real receipt semantics and 200 replay', async ({ page }) => {
    const { state } = await dispatchFixture(page); await page.goto('/admin/dispecing'); await chooseOffer(page); expect(state.offers).toEqual([]);
    await page.getByRole('button', { name: 'Odoslať ponuku', exact: true }).dblclick(); await expect(page.getByRole('heading', { name: 'Nová ponuka vytvorená (201)' })).toBeVisible();
    expect(state.offers).toEqual([{ bookingId: bookingA, driverId: driverA }]); await expect(page.locator('.dispatch-receipt')).toContainText('OFFERED');
    await page.getByRole('button', { name: 'Overiť túto ponuku opakovaním' }).click(); await expect(page.getByRole('heading', { name: 'Existujúca ponuka overená (200 replay)' })).toBeVisible();
    expect(state.offers).toHaveLength(2); await expect(page.locator('.dispatch-receipt')).not.toContainText('ASSIGNED');
  });
  test('offer response loss persists exact pair across selection and reload, no automatic POST', async ({ page }) => {
    const { state } = await dispatchFixture(page); state.loseOffer = true; state.queue.push(queueItem(bookingB)); await page.goto('/admin/dispecing'); await chooseOffer(page);
    await page.getByRole('button', { name: 'Odoslať ponuku', exact: true }).click(); await expect(page.getByRole('region', { name: 'Nepotvrdená ponuka' })).toContainText('Výsledok odoslania ponuky sa nepodarilo potvrdiť');
    await page.getByRole('button', { name: `Vybrať objednávku ${bookingB}` }).click(); await expect(page.getByRole('button', { name: `Vybrať vodiča ${driverA}` })).toBeDisabled();
    await page.reload(); await expect(page.getByRole('region', { name: 'Nepotvrdená ponuka' })).toContainText(bookingA); expect(state.offers).toHaveLength(1);
    await page.getByRole('button', { name: 'Overiť opakovaním', exact: true }).click(); await expect(page.getByRole('heading', { name: 'Existujúca ponuka overená (200 replay)' })).toBeVisible();
    expect(state.offers).toEqual([{ bookingId: bookingA, driverId: driverA }, { bookingId: bookingA, driverId: driverA }]);
  });
  test('stale eligibility 409 requires a new conscious selection', async ({ page }) => {
    const { state } = await dispatchFixture(page); await page.goto('/admin/dispecing'); await chooseOffer(page); state.offerError = 409; state.candidates = [];
    await page.getByRole('button', { name: 'Odoslať ponuku', exact: true }).click(); await expect(page.getByRole('alert')).toContainText('CANDIDATE_NOT_ELIGIBLE'); await expect(page.getByText('Pri čítaní nebol dostupný vhodný kandidát.')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Odoslať ponuku', exact: true })).toHaveCount(0); await expect(page.getByRole('heading', { name: 'Nová ponuka vytvorená (201)' })).toHaveCount(0);
  });
  test('401 refresh never replays offer POST; explicit retry stays bound to the pending pair', async ({ page }) => {
    const { state } = await dispatchFixture(page); state.offerError = 401; await page.goto('/admin/dispecing'); await chooseOffer(page);
    await page.getByRole('button', { name: 'Odoslať ponuku', exact: true }).click(); await expect(page.getByRole('region', { name: 'Nepotvrdená ponuka' })).toBeVisible(); expect(state.offers).toHaveLength(1);
    state.offerError = 0; await page.getByRole('button', { name: 'Overiť opakovaním', exact: true }).click(); await expect(page.getByRole('heading', { name: 'Nová ponuka vytvorená (201)' })).toBeVisible(); expect(state.offers).toEqual([{ bookingId: bookingA, driverId: driverA }, { bookingId: bookingA, driverId: driverA }]);
  });
  test('503 keeps offer outcome unknown and does not automatically retry', async ({ page }) => {
    const { state } = await dispatchFixture(page); state.offerError = 503; await page.goto('/admin/dispecing'); await chooseOffer(page); await page.getByRole('button', { name: 'Odoslať ponuku', exact: true }).click();
    await expect(page.getByRole('region', { name: 'Nepotvrdená ponuka' })).toBeVisible(); await expect(page.getByRole('alert')).toContainText('503'); expect(state.offers).toHaveLength(1);
  });
  test('candidate 404 never infers assigned and a changed booking rejects delayed candidates', async ({ page }) => {
    const { state } = await dispatchFixture(page); state.queue.push(queueItem(bookingB)); let release!: () => void;
    const gate = new Promise<void>(resolve => { release = resolve; });
    await page.route(`**/queue/${bookingA}/candidates?*`, async route => { await gate; await route.fulfill({ json: { items: [candidate(driverB)], nextCursor: null, ready: true, unavailableReason: null } }).catch(() => {}); });
    await page.goto('/admin/dispecing'); await page.getByRole('button', { name: `Vybrať objednávku ${bookingA}` }).click(); await expect(page.getByText('Načítavame kandidátov…')).toBeVisible();
    state.candidateError = 404; await page.getByRole('button', { name: `Vybrať objednávku ${bookingB}` }).click(); release();
    await expect(page.getByRole('alert')).toContainText('BOOKING_NOT_FOUND'); await expect(page.getByRole('button', { name: /Vybrať vodiča / })).toHaveCount(0);
  });
  test('abort requires current active detail, reason and explicit confirmation', async ({ page }) => {
    const { state } = await dispatchFixture(page); await page.goto('/admin/dispecing'); await page.getByLabel('Booking ID (UUID)').fill(bookingA); await page.getByRole('button', { name: 'Načítať recovery detail' }).click();
    await expect(page.getByRole('button', { name: 'Pripraviť ukončenie jazdy' })).toBeDisabled(); await page.getByLabel('Dôvod ukončenia').selectOption('DRIVER_UNAVAILABLE');
    await page.getByRole('button', { name: 'Pripraviť ukončenie jazdy' }).click(); expect(state.aborts).toHaveLength(0);
    await expect(page.getByRole('region', { name: 'Potvrdenie abortu' })).toContainText('ASSIGNED'); await page.getByRole('button', { name: 'Potvrdiť abort', exact: true }).dblclick();
    await expect(page.getByRole('heading', { name: 'Abort potvrdený: ABORTED' })).toBeVisible(); expect(state.aborts).toHaveLength(1); expect(state.aborts[0].body).toEqual({ reasonCode: 'DRIVER_UNAVAILABLE' }); expect(state.aborts[0].key).toMatch(/^[0-9a-f-]{36}$/);
  });
  test('abort response loss, GET 404 and reload keep identical key/payload until replay', async ({ page }) => {
    const { state } = await dispatchFixture(page); state.loseAbort = true; await page.goto('/admin/dispecing'); await prepareAbort(page); await page.getByRole('button', { name: 'Potvrdiť abort', exact: true }).click();
    await expect(page.getByRole('region', { name: 'Nepotvrdený abort' })).toBeVisible(); await page.getByRole('button', { name: 'Načítať recovery detail' }).click(); await expect(page.getByRole('alert').first()).toContainText('BOOKING_NOT_FOUND');
    await expect(page.getByRole('heading', { name: 'Abort potvrdený: ABORTED' })).toHaveCount(0); await page.reload(); expect(state.aborts).toHaveLength(1);
    await page.getByRole('button', { name: 'Overiť abort opakovaním' }).click(); await expect(page.getByRole('heading', { name: 'Abort potvrdený: ABORTED' })).toBeVisible(); expect(state.aborts[1]).toEqual(state.aborts[0]);
  });
  for (const code of ['IDEMPOTENCY_CONFLICT', 'RECOVERY_STATE_INCONSISTENT']) test(`abort ${code} blocks new intents and persists the diagnostic block`, async ({ page }) => {
    const { state } = await dispatchFixture(page); state.abortError = code; await page.goto('/admin/dispecing'); await prepareAbort(page); await page.getByRole('button', { name: 'Potvrdiť abort', exact: true }).click();
    await expect(page.getByRole('region', { name: 'Nepotvrdený abort' })).toContainText('zablokované'); await page.reload(); await expect(page.getByRole('region', { name: 'Nepotvrdený abort' })).toContainText(code);
    await expect(page.getByRole('button', { name: 'Overiť abort opakovaním' })).toHaveCount(0); expect(state.aborts).toHaveLength(1);
  });
  test('unavailable sessionStorage prevents unrecoverable abort POST', async ({ page }) => {
    const { state } = await dispatchFixture(page); await page.addInitScript(() => { Storage.prototype.setItem = () => { throw new Error('fixture denied'); }; });
    await page.goto('/admin/dispecing'); await prepareAbort(page); await page.getByRole('button', { name: 'Potvrdiť abort', exact: true }).click(); await expect(page.getByRole('alert')).toContainText('úložisko'); expect(state.aborts).toHaveLength(0);
  });
  test('403 disconnects all sensitive content and revalidates server role', async ({ page }) => {
    const { state, auth } = await dispatchFixture(page); await page.goto('/admin/dispecing'); await chooseOffer(page); state.queueError = 403; auth.account = customer;
    await page.getByRole('button', { name: 'Obnoviť objednávky' }).click(); await expect(page.getByRole('alert')).toContainText('Citlivý obsah bol odpojený'); await expect(page.getByRole('heading', { name: 'Recovery aktívnej jazdy' })).toHaveCount(0);
    await page.getByRole('button', { name: 'Overiť prihlásenie a oprávnenia' }).click(); await expect(page.getByRole('heading', { name: 'Prístup nie je povolený.' })).toBeVisible();
  });
  test('account/role change aborts an in-flight read and isolates stored pending metadata', async ({ page }) => {
    const { auth } = await dispatchFixture(page); await page.addInitScript(({ accountId, bookingId, driverId, createdAt }) => sessionStorage.setItem(`taxido.dispatch.offer.${accountId}`, JSON.stringify({ type: 'offer', accountId, bookingId, driverId, createdAt })), { accountId: admin.accountId, bookingId: bookingA, driverId: driverA, createdAt: at });
    await page.goto('/admin/dispecing'); await expect(page.getByRole('region', { name: 'Nepotvrdená ponuka' })).toBeVisible(); auth.account = { ...admin, accountId: bookingB };
    await page.evaluate(() => window.dispatchEvent(new Event('focus'))); await expect(page.getByRole('region', { name: 'Nepotvrdená ponuka' })).toHaveCount(0);
    auth.account = driver; await page.evaluate(() => window.dispatchEvent(new Event('focus'))); await expect(page.getByRole('heading', { name: 'Prístup nie je povolený.' })).toBeVisible();
  });
  test('account switch during offer POST ignores its late receipt and preserves the original account recovery hint', async ({ page }) => {
    const { auth } = await dispatchFixture(page); let release!: () => void, started!: () => void;
    const gate = new Promise<void>(resolve => { release = resolve; }), entered = new Promise<void>(resolve => { started = resolve; });
    await page.route('**/api/v1/admin/dispatch/offers', async route => { started(); await gate; await route.fulfill({ status: 201, json: { bookingId: bookingA, driverId: driverA, offerId: bookingB, vehicleId: bookingB, status: 'OFFERED', effectiveStatus: 'OFFERED', actionable: true, createdAt: at, expiresAt: at, unavailabilityReason: null, created: true } }).catch(() => {}); });
    await page.goto('/admin/dispecing'); await chooseOffer(page); await page.getByRole('button', { name: 'Odoslať ponuku', exact: true }).click(); await entered;
    auth.account = { ...admin, accountId: bookingB }; await page.evaluate(() => window.dispatchEvent(new Event('focus'))); await expect(page.getByRole('region', { name: 'Nepotvrdená ponuka' })).toHaveCount(0); release();
    await expect(page.getByRole('heading', { name: 'Nová ponuka vytvorená (201)' })).toHaveCount(0); expect(await page.evaluate(account => JSON.parse(sessionStorage.getItem(`taxido.dispatch.offer.${account}`)!).driverId, admin.accountId)).toBe(driverA);
  });
  test('light/dark 320/375/768/1440, mobile navigation, keyboard, 200% text and a11y', async ({ page }) => {
    await dispatchFixture(page); await page.goto('/admin/dispecing'); await chooseOffer(page);
    for (const colorScheme of ['light', 'dark'] as const) for (const width of [320, 375, 768, 1440]) {
      await page.setViewportSize({ width, height: 1000 }); await page.emulateMedia({ colorScheme });
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
      await expect(page.getByRole('button', { name: 'Odoslať ponuku', exact: true })).toBeVisible();
    }
    await page.setViewportSize({ width: 375, height: 960 }); await page.getByRole('button', { name: 'Menu', exact: false }).click(); await expect(page.getByRole('navigation', { name: 'Mobilná navigácia' }).getByRole('link', { name: 'Dispečing' })).toBeVisible(); await page.keyboard.press('Escape');
    await page.getByRole('button', { name: 'Odoslať ponuku', exact: true }).focus(); await page.keyboard.press('Tab'); await expect(page.getByRole('button', { name: 'Zrušiť výber vodiča' })).toBeFocused();
    expect((await new AxeBuilder({ page }).analyze()).violations).toEqual([]);
    await page.evaluate(() => { document.documentElement.style.fontSize = '200%'; }); expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  });
});
