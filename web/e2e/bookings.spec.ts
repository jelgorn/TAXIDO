import { test, expect } from './fixtures';
import { bookingFixture, bookingId, confirmCash, quoteReady } from './helpers/bookings';
import { authFixture, customer, driver } from './helpers/auth';
import AxeBuilder from '@axe-core/playwright';
import { fileURLToPath } from 'node:url';

test('CASH review, exact create DTO, synchronous double click and current GET instead of receipt', async ({ page }) => {
  const { booking, auth } = await bookingFixture(page); await quoteReady(page);
  await page.getByRole('button', { name: 'Pokračovať na potvrdenie jazdy' }).click();
  await expect(page.locator('.booking-confirmation')).toContainText('48.1, 17.1'); await expect(page.locator('.booking-confirmation')).toContainText('6,15');
  const submit = page.getByRole('button', { name: 'Potvrdiť objednávku s platbou v hotovosti' }); await expect(submit).toBeDisabled();
  await page.getByRole('checkbox', { name: 'Potvrdzujem objednávku a platbu v hotovosti.' }).check();
  // Freeze receipt as SEARCHING, then make the authoritative GET newer.
  let finish!: () => void; booking.hold = new Promise(resolve => { finish = resolve; });
  await submit.evaluate(button => { (button as HTMLButtonElement).click(); (button as HTMLButtonElement).click(); });
  await expect.poll(() => booking.posts.length).toBe(1); booking.view.status = 'ASSIGNED'; finish();
  await expect(page).toHaveURL(`/jazdy/${bookingId}`); await expect(page.getByRole('heading', { name: 'Vodič bol priradený.' })).toBeVisible();
  expect(booking.posts[0]).toEqual({ body: { quoteId: booking.view.quoteId, paymentMethod: 'CASH' }, key: expect.stringMatching(/^[0-9a-f-]{36}$/), csrf: `synthetic_${auth.csrf}` });
  expect(booking.reads).toBeGreaterThan(0); expect(await page.evaluate(() => sessionStorage.getItem('taxido-pending-booking-v1'))).toBeNull();
});

for (const mode of ['lost', 'deadline', 'reload-in-flight'] as const) test(`${mode}: committed create recovers explicitly with original key and historical receipt`, async ({ page }) => {
  await page.clock.install(); const { booking, state } = await bookingFixture(page);
  let finish!: () => void;
  if (mode === 'lost') booking.lost = true; else booking.hold = new Promise(resolve => { finish = resolve; });
  await quoteReady(page); await confirmCash(page); await expect.poll(() => booking.posts.length).toBe(1);
  if (mode === 'deadline') await page.clock.fastForward(15_001);
  if (mode !== 'reload-in-flight') await expect(page.getByText(/Výsledok objednávky sa nepodarilo potvrdiť/)).toBeVisible();
  const original = booking.posts[0];
  await page.reload(); await expect(page.getByRole('button', { name: 'Overiť výsledok pôvodnej objednávky' })).toBeEnabled();
  expect(booking.posts).toHaveLength(1); expect(state.posts).toHaveLength(1);
  const stored = await page.evaluate(() => JSON.parse(sessionStorage.getItem('taxido-pending-booking-v1')!));
  expect(Object.keys(stored).sort()).toEqual(['accountId', 'createdAt', 'key', 'quoteId']);
  booking.lost = false; booking.hold = null; booking.view.status = 'COMPLETED';
  if (finish) finish();
  await page.getByRole('button', { name: 'Overiť výsledok pôvodnej objednávky' }).click();
  await expect(page.getByRole('heading', { name: 'Jazda bola dokončená.' })).toBeVisible();
  expect(booking.posts).toHaveLength(2); expect(booking.posts[1].key).toBe(original.key); expect(booking.posts[1].body).toEqual(original.body); expect(booking.receipts.size).toBe(1);
});

for (const code of ['QUOTE_EXPIRED', 'QUOTE_ALREADY_USED', 'QUOTE_NOT_FOUND', 'IDEMPOTENCY_CONFLICT', 'INVALID_IDEMPOTENCY_KEY', 'BOOKING_CONFLICT', 'CUSTOMER_NOT_FOUND', 'INVALID_CUSTOMER_PROFILE', 'BOOKINGS_UNAVAILABLE', 'CSRF_INVALID']) test(`create ${code} never automatically retries`, async ({ page }) => {
  const { booking } = await bookingFixture(page); booking.status = code === 'BOOKINGS_UNAVAILABLE' ? 503 : code === 'CSRF_INVALID' ? 403 : 409; booking.code = code;
  await quoteReady(page); await confirmCash(page);
  if (['IDEMPOTENCY_CONFLICT', 'BOOKINGS_UNAVAILABLE'].includes(code)) await expect(page.getByText(/Výsledok objednávky sa nepodarilo potvrdiť/)).toBeVisible();
  else await expect(page.getByRole('alert')).toBeVisible();
  expect(booking.posts).toHaveLength(1); expect(booking.reads).toBe(0);
});

test('expired review cannot submit and missing/unverified profile cannot enter confirmation', async ({ page }) => {
  await page.clock.install(); const { state, profile, booking } = await bookingFixture(page); state.ttl = 2000;
  await quoteReady(page); await page.getByRole('button', { name: 'Pokračovať na potvrdenie jazdy' }).click();
  await page.clock.fastForward(2001); await expect(page.locator('.booking-confirmation')).toHaveCount(0);
  state.ttl = 60_000; profile.profile = null; await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click();
  await expect(page.getByRole('link', { name: 'doplňte zákaznícky profil' })).toBeVisible(); await expect(page.locator('.booking-confirmation')).toHaveCount(0);
  profile.readStatus = 503; await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click();
  await expect(page.getByRole('link', { name: 'skontrolujte profil' })).toBeVisible(); await expect(page.getByRole('button', { name: 'Pokračovať na potvrdenie jazdy' })).toHaveCount(0);
  expect(booking.posts).toHaveLength(0);
});

test('direct URL and reload need no route draft; foreign/missing 404 never displays contact', async ({ page }) => {
  const { booking } = await bookingFixture(page); await page.goto(`/jazdy/${bookingId}`);
  await expect(page.getByText('Test Customer')).toBeVisible(); await page.reload(); await expect(page.getByText('Test Customer')).toBeVisible();
  booking.readStatus = 404; await page.getByRole('button', { name: 'Overiť aktuálny stav' }).click();
  await expect(page.getByRole('alert')).toContainText('neexistuje alebo k nej nemáte prístup'); await expect(page.getByText('Test Customer')).toHaveCount(0);
});

test('create 401 refresh never replays the mutation; recovery remains an explicit same-key action', async ({ page }) => {
  const { booking, auth } = await bookingFixture(page); booking.status = 401; booking.code = 'UNAUTHENTICATED';
  await quoteReady(page); auth.expired = true; await confirmCash(page);
  await expect(page.getByRole('button', { name: 'Overiť výsledok pôvodnej objednávky' })).toBeEnabled();
  expect(booking.posts).toHaveLength(1); expect(auth.refreshes).toBe(1); const key = booking.posts[0].key;
  booking.status = 201; await page.getByRole('button', { name: 'Overiť výsledok pôvodnej objednávky' }).click();
  await expect(page.locator('.booking-status')).toContainText('čaká'); expect(booking.posts).toHaveLength(2); expect(booking.posts[1].key).toBe(key);
});

test('account switch removes sensitive detail and ignores an older in-flight GET', async ({ page }) => {
  const { booking, auth } = await bookingFixture(page); await page.goto(`/jazdy/${bookingId}`); await expect(page.getByText('Test Customer')).toBeVisible();
  let release!: () => void; booking.readHold = new Promise(resolve => { release = resolve; });
  await page.getByRole('button', { name: 'Overiť aktuálny stav' }).click(); await expect.poll(() => booking.activeReads).toBe(1);
  booking.readHold = null; booking.readStatus = 404; auth.account = { ...customer, accountId: '10000000-0000-4000-8000-000000000009' }; auth.refreshAccount = auth.account;
  await page.evaluate(() => { const c = new BroadcastChannel('taxido-auth'); c.postMessage('changing'); c.postMessage('changed'); c.close(); });
  await expect(page.getByRole('alert')).toContainText('neexistuje alebo k nej nemáte prístup'); release();
  await expect.poll(() => booking.activeReads).toBe(0); await expect(page.getByText('Test Customer')).toHaveCount(0);
  await expect(page.getByText('+421905123456')).toHaveCount(0);
});

test('429 and GET deadline back off without mutation and polling ends on unmount', async ({ page }) => {
  await page.clock.install(); const { booking } = await bookingFixture(page); booking.readStatus = 429;
  await page.goto(`/jazdy/${bookingId}`); await expect(page.getByRole('alert')).toContainText('Príliš veľa');
  const reads = booking.reads; await page.clock.fastForward(5001); expect(booking.reads).toBe(reads);
  booking.readStatus = 200; let release!: () => void; booking.readHold = new Promise(resolve => { release = resolve; });
  await page.clock.fastForward(5001); await expect.poll(() => booking.activeReads).toBe(1);
  await page.clock.fastForward(15_001); await expect(page.getByRole('alert')).toContainText('nepodarilo overiť');
  await page.getByRole('link', { name: 'Späť na objednanie jazdy', exact: false }).click(); const after = booking.reads;
  await page.clock.fastForward(60_000); expect(booking.reads).toBe(after); expect(booking.posts).toHaveLength(0); release();
});

test('polls sequential server statuses and stops at terminal without assigning client statuses', async ({ page }) => {
  await page.clock.install(); const { booking } = await bookingFixture(page); await page.goto(`/jazdy/${bookingId}`); await expect(page.locator('.booking-status')).toContainText('čaká');
  for (const [status, text] of [['ASSIGNED', 'priradený'], ['ARRIVED', 'dorazil'], ['IN_PROGRESS', 'prebieha'], ['COMPLETED', 'dokončená']]) {
    booking.view.status = status; await page.clock.fastForward(5001); await expect(page.locator('.booking-status')).toContainText(text);
  }
  const reads = booking.reads; await page.clock.fastForward(60_000); expect(booking.reads).toBe(reads); expect(booking.maxReads).toBe(1); expect(booking.posts).toHaveLength(0);
});

for (const status of ['CANCELLED', 'EXPIRED', 'ABORTED', 'WAITING_PAYMENT', 'UNEXPECTED']) test(`${status} detail is safe and has no automatic polling or cancel`, async ({ page }) => {
  await page.clock.install(); const { booking } = await bookingFixture(page); booking.view.status = status;
  await page.goto(`/jazdy/${bookingId}`); await expect(page.locator('.booking-status')).toBeVisible(); const reads = booking.reads;
  await page.clock.fastForward(60_000); expect(booking.reads).toBe(reads); await expect(page.getByRole('button', { name: 'Zrušiť objednávku', exact: true })).toHaveCount(0);
});

test('hidden foreground pause, return refresh, backoff and slow GET do not overlap', async ({ page }) => {
  await page.clock.install(); const { booking } = await bookingFixture(page); await page.goto(`/jazdy/${bookingId}`); await expect(page.locator('.booking-status')).toBeVisible();
  await page.evaluate(() => { Object.defineProperty(document, 'hidden', { configurable: true, value: true }); document.dispatchEvent(new Event('visibilitychange')); });
  const before = booking.reads; await page.clock.fastForward(60_000); expect(booking.reads).toBe(before);
  booking.view.status = 'ARRIVED'; await page.evaluate(() => { Object.defineProperty(document, 'hidden', { configurable: true, value: false }); document.dispatchEvent(new Event('visibilitychange')); });
  await expect(page.locator('.booking-status')).toContainText('dorazil');
  booking.readStatus = 503; await page.clock.fastForward(5001); await expect(page.getByRole('alert')).toBeVisible();
  const failed = booking.reads; await page.clock.fastForward(5001); expect(booking.reads).toBe(failed);
  booking.readStatus = 200; let release!: () => void; booking.readHold = new Promise(resolve => { release = resolve; });
  await page.clock.fastForward(5001); await expect.poll(() => booking.activeReads).toBe(1);
  await page.getByRole('button', { name: 'Overiť aktuálny stav' }).click(); await page.clock.fastForward(5001); expect(booking.maxReads).toBe(1);
  release(); await expect.poll(() => booking.activeReads).toBe(0); expect(booking.posts).toHaveLength(0);
});

for (const mode of ['success', 'conflict', 'lost', 'deadline'] as const) test(`cancel ${mode} sends one empty POST then GET reconciliation`, async ({ page }) => {
  await page.clock.install(); const { booking } = await bookingFixture(page);
  if (mode === 'conflict') booking.cancelStatus = 409;
  if (mode === 'lost') booking.cancelLost = true;
  let release!: () => void; if (mode === 'deadline') booking.cancelHold = new Promise(resolve => { release = resolve; });
  await page.goto(`/jazdy/${bookingId}`); await page.getByRole('button', { name: 'Zrušiť objednávku', exact: true }).click(); expect(booking.cancels).toHaveLength(0);
  await page.getByRole('button', { name: 'Áno, zrušiť objednávku' }).evaluate(button => { (button as HTMLButtonElement).click(); (button as HTMLButtonElement).click(); });
  await expect.poll(() => booking.cancels.length).toBe(1);
  if (mode === 'deadline') { booking.view.status = 'CANCELLED'; await page.clock.fastForward(15_001); }
  await expect(page.locator('.booking-status')).toContainText(mode === 'conflict' ? 'priradený' : 'zrušená');
  if (release) release(); expect(booking.cancels).toEqual([null]); expect(booking.reads).toBeGreaterThan(1);
  await expect(page.getByRole('button', { name: 'Zrušiť objednávku', exact: true })).toHaveCount(0);
});

for (const mode of ['logout', 'switch'] as const) test(`${mode} during create clears storage and ignores late receipt`, async ({ page }) => {
  const { booking, auth } = await bookingFixture(page); let release!: () => void; booking.hold = new Promise(resolve => { release = resolve; });
  await quoteReady(page); await confirmCash(page); await expect.poll(() => booking.posts.length).toBe(1);
  auth.account = mode === 'switch' ? { ...customer, accountId: '10000000-0000-4000-8000-000000000009' } : null; auth.refreshAccount = auth.account;
  await page.evaluate(() => { const c = new BroadcastChannel('taxido-auth'); c.postMessage('changing'); c.postMessage('changed'); c.close(); });
  await expect(page.getByLabel('Vyzdvihnutie: zemepisná šírka', { exact: true })).toBeVisible();
  await expect.poll(() => page.evaluate(() => sessionStorage.getItem('taxido-pending-booking-v1'))).toBeNull(); release();
  await expect(page).toHaveURL('/jazda'); expect(booking.posts).toHaveLength(1); expect(booking.reads).toBe(0);
});

test('Google-only customer uses CASH; separate tabs do not automatically replay another tab intent', async ({ page, context }) => {
  const f = await bookingFixture(page); f.auth.password = false; f.auth.googleLinked = true; f.auth.googleEnabled = true; f.booking.lost = true;
  await quoteReady(page); await confirmCash(page); await expect(page.getByText(/Výsledok objednávky sa nepodarilo potvrdiť/)).toBeVisible();
  const second = await context.newPage(); const other = await bookingFixture(second); await second.goto('/jazda');
  await expect(second.getByLabel('Vyzdvihnutie: zemepisná šírka', { exact: true })).toBeVisible(); expect(other.booking.posts).toHaveLength(0);
  expect(await second.evaluate(() => sessionStorage.getItem('taxido-pending-booking-v1'))).toBeNull();
  // Logout broadcast invalidates both tabs, including the first tab's pending intent.
  f.auth.account = null; f.auth.refreshAccount = null; other.auth.account = null; other.auth.refreshAccount = null;
  await second.goto('/ucet'); await expect(second.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeVisible();
  await second.evaluate(() => { const c = new BroadcastChannel('taxido-auth'); c.postMessage('changing'); c.postMessage('changed'); c.close(); });
  await expect.poll(() => page.evaluate(() => sessionStorage.getItem('taxido-pending-booking-v1'))).toBeNull();
});

for (const identity of [driver, { ...driver, roles: ['ADMIN'] }]) test(`${identity.roles[0]} cannot read customer booking`, async ({ page }) => {
  await authFixture(page, identity); await page.goto(`/jazdy/${bookingId}`); await expect(page.getByRole('heading', { name: 'Prístup nie je povolený.' })).toBeVisible();
});

for (const colorScheme of ['light', 'dark'] as const) for (const width of [375, 1440]) test(`booking ${width}px ${colorScheme}, keyboard, a11y and 200% text`, async ({ page }) => {
  await bookingFixture(page); await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme, reducedMotion: 'reduce' }); await quoteReady(page);
  const next = page.getByRole('button', { name: 'Pokračovať na potvrdenie jazdy' }); await next.focus(); await page.keyboard.press('Enter');
  await expect(page.getByRole('heading', { name: 'Potvrdenie jazdy', exact: true })).toBeFocused();
  await page.getByRole('checkbox', { name: 'Potvrdzujem objednávku a platbu v hotovosti.' }).focus(); await page.keyboard.press('Space');
  await page.screenshot({ path: fileURLToPath(new URL(`../../docs/product/web-booking-evidence/confirm-${width}-${colorScheme}.png`, import.meta.url)), fullPage: true });
  expect((await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze()).violations).toEqual([]);
  const enlarged = await page.addStyleTag({ content: 'html { font-size: 200%; }' });
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true); await enlarged.evaluate(node => node.parentNode?.removeChild(node));
  await page.getByRole('button', { name: 'Potvrdiť objednávku s platbou v hotovosti' }).focus(); await page.keyboard.press('Enter');
  await expect(page.locator('.booking-status')).toContainText('čaká');
  await page.screenshot({ path: fileURLToPath(new URL(`../../docs/product/web-booking-evidence/detail-${width}-${colorScheme}.png`, import.meta.url)), fullPage: true });
  expect((await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze()).violations).toEqual([]);
  await page.addStyleTag({ content: 'html { font-size: 200%; }' }); expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
});
