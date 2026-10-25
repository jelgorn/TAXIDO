import { test, expect, type Page } from '@playwright/test';
import AxeBuilder from '@axe-core/playwright';
import { mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { authFixture, customer, driver } from './helpers/auth';
import { customerProfile, profileFixture } from './helpers/profile';

const evidence = fileURLToPath(new URL('../../docs/product/web-customer-profile-evidence/', import.meta.url));
test.beforeAll(async () => { await mkdir(evidence, { recursive: true }); });
const save = (page: Page) => page.getByRole('button', { name: 'Uložiť zmeny', exact: true });
async function fill(page: Page) {
  await page.getByLabel('Meno', { exact: true }).fill('Test');
  await page.getByLabel('Priezvisko', { exact: true }).fill('Customer');
  await page.getByLabel('Telefón', { exact: true }).fill('+421905123456');
}

test('mock profile: GET 200, changed-only PATCH, fresh CSRF, no-op and reload from server', async ({ page }) => {
  const { state } = await profileFixture(page);
  await page.goto('/profil'); await expect(page.getByLabel('Meno', { exact: true })).toHaveValue('Test');
  await expect(page.getByText(customer.email, { exact: true })).toBeVisible();
  await page.getByLabel('Priezvisko', { exact: true }).fill('Changed'); await save(page).click();
  await expect(page.getByRole('status')).toContainText('Zmeny profilu sú uložené');
  expect(state.writes).toEqual([{ method: 'PATCH', body: { lastName: 'Changed' }, csrf: expect.stringMatching(/^synthetic_/) }]);
  await save(page).click(); await expect(page.getByRole('status')).toContainText('Údaje sa nezmenili'); expect(state.writes).toHaveLength(1);
  await page.reload(); await expect(page.getByLabel('Priezvisko', { exact: true })).toHaveValue('Changed');
  expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
});

for (const existing of [false, true]) {
  test(`mock profile: GET 404 → POST ${existing ? 200 : 201} uses server values without overwriting an existing profile`, async ({ page }) => {
    const { state } = await profileFixture(page, null);
    if (!existing) await page.setViewportSize({ width: 375, height: 960 });
    await page.goto('/profil'); await expect(page.getByRole('button', { name: 'Vytvoriť profil', exact: true })).toBeVisible();
    await expect(page.getByLabel('Jazyk', { exact: true })).toHaveValue('sk');
    if (!existing) { await page.evaluate(() => document.fonts.ready); await page.screenshot({ path: `${evidence}/profile-create-375-light.png`, fullPage: true }); }
    await fill(page);
    if (existing) state.profile = { ...customerProfile, firstName: 'Already saved' };
    await page.getByRole('button', { name: 'Vytvoriť profil', exact: true }).click();
    await expect(save(page)).toBeVisible(); await expect(page.getByLabel('Meno', { exact: true })).toHaveValue(existing ? 'Already saved' : 'Test');
    expect(state.writes[0].body).toEqual({ firstName: 'Test', lastName: 'Customer', phoneNumber: '+421905123456', preferredLanguage: 'sk' });
  });
}

test('mock profile: accessible required names and E.164 validation, keyboard submit and language', async ({ page }) => {
  const { state } = await profileFixture(page, null);
  await page.goto('/profil'); await page.getByRole('button', { name: 'Vytvoriť profil', exact: true }).click();
  await expect(page.getByLabel('Meno', { exact: true })).toBeFocused();
  await expect(page.getByText('Zadajte meno.', { exact: true })).toBeVisible();
  await fill(page); await page.getByLabel('Telefón', { exact: true }).fill('0905123456');
  await page.getByRole('button', { name: 'Vytvoriť profil', exact: true }).click();
  await expect(page.getByLabel('Telefón', { exact: true })).toBeFocused();
  await expect(page.getByLabel('Telefón', { exact: true })).toHaveAttribute('aria-invalid', 'true');
  await page.screenshot({ path: `${evidence}/profile-validation-desktop-light.png`, fullPage: true });
  expect(state.writes).toHaveLength(0);
  await page.getByLabel('Telefón', { exact: true }).fill('+421905123456'); await page.getByLabel('Jazyk', { exact: true }).selectOption('en');
  await page.getByRole('button', { name: 'Vytvoriť profil', exact: true }).focus(); await page.keyboard.press('Enter');
  await expect(save(page)).toBeVisible(); expect(state.writes[0].body.preferredLanguage).toBe('en');
});

test('mock profile: loading and saving prevent duplicate submission', async ({ page }) => {
  const { state } = await profileFixture(page);
  let releaseRead!: () => void; state.holdRead = new Promise(resolve => { releaseRead = resolve; });
  await page.goto('/profil'); await expect(page.getByText('Načítavame profil…')).toBeVisible(); await expect(save(page)).toHaveCount(0);
  releaseRead(); await expect(save(page)).toBeVisible();
  let releaseWrite!: () => void; state.holdWrite = new Promise(resolve => { releaseWrite = resolve; });
  await page.getByLabel('Meno', { exact: true }).fill('Changed'); await save(page).click();
  await expect(page.getByRole('button', { name: 'Ukladáme profil…' })).toBeDisabled();
  await expect(page.getByLabel('Meno', { exact: true })).toHaveAttribute('readonly', '');
  releaseWrite(); await expect(save(page)).toBeEnabled(); expect(state.writes).toHaveLength(1);
});

for (const [status, code, message] of [[403, 'FORBIDDEN', 'oprávnenie'], [404, 'HTTP_ERROR', 'nebola nájdená'], [503, 'CUSTOMERS_UNAVAILABLE', 'nie je dostupná']] as const) {
  test(`mock profile: GET ${status} ${code} does not open onboarding`, async ({ page }) => {
    const { state } = await profileFixture(page); state.readStatus = status; state.readCode = code;
    await page.goto('/profil'); await expect(page.getByRole('alert')).toContainText(message);
    await expect(page.getByRole('alert')).toBeFocused(); await expect(page.getByRole('textbox')).toHaveCount(0);
    state.readStatus = 200; await page.getByRole('button', { name: 'Načítať aktuálny stav' }).click();
    await expect(save(page)).toBeEnabled();
  });
}

for (const method of ['POST', 'PATCH']) {
  for (const status of [400, 403, 404, 409, 503]) {
    test(`mock profile: ${method} ${status} never retries and reconciles uncertain outcomes`, async ({ page }) => {
      const { state } = await profileFixture(page, method === 'POST' ? null : customerProfile);
      state.writeStatus = status; state.writeCode = status === 403 ? 'CSRF_INVALID' : status === 404 ? 'CUSTOMER_NOT_FOUND' : 'INVALID_REQUEST';
      await page.goto('/profil'); await fill(page); await page.getByLabel('Meno', { exact: true }).fill('Changed');
      await page.getByRole('button', { name: method === 'POST' ? 'Vytvoriť profil' : 'Uložiť zmeny', exact: true }).click();
      await expect(page.getByRole('alert')).toBeVisible(); expect(state.writes).toHaveLength(1);
      if ([404, 409, 503].includes(status)) { expect(state.reads).toBe(2); await expect(page.getByRole('status')).toContainText('automaticky nezopakovali'); }
      else expect(state.reads).toBe(1);
    });
  }
  test(`mock profile: ${method} response loss after commit reads actual result without replay`, async ({ page }) => {
    const { state } = await profileFixture(page, method === 'POST' ? null : customerProfile); state.responseLoss = true;
    await page.goto('/profil'); await fill(page); await page.getByLabel('Meno', { exact: true }).fill('Saved before response loss');
    await page.getByRole('button', { name: method === 'POST' ? 'Vytvoriť profil' : 'Uložiť zmeny', exact: true }).click();
    await expect(page.getByRole('status')).toContainText('automaticky nezopakovali');
    await expect(page.getByLabel('Meno', { exact: true })).toHaveValue('Saved before response loss');
    expect(state.writes).toHaveLength(1); expect(state.reads).toBe(2);
  });
  test(`mock profile: ${method} 401 restores same-account read without mutation retry`, async ({ page }) => {
    const { state } = await profileFixture(page, method === 'POST' ? null : customerProfile); state.writeStatus = 401;
    await page.goto('/profil'); await fill(page); await page.getByLabel('Meno', { exact: true }).fill('Changed');
    await page.getByRole('button', { name: method === 'POST' ? 'Vytvoriť profil' : 'Uložiť zmeny', exact: true }).click();
    await expect(page.getByRole('status')).toContainText('automaticky nezopakovali');
    expect(state.writes).toHaveLength(1); expect(state.reads).toBeGreaterThan(1);
  });
}

test('mock profile: expired read session hides profile and returns to login', async ({ page }) => {
  const { state } = await profileFixture(page); state.readStatus = 401;
  await page.goto('/profil'); await expect(page).toHaveURL('/prihlasenie');
  await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeVisible(); await expect(page.getByLabel('Meno', { exact: true })).toHaveCount(0);
  expect(state.reads).toBe(2);
});

test('mock profile: network failure during initial read permits an explicit reload', async ({ page }) => {
  const { state } = await profileFixture(page); state.readOffline = true;
  await page.goto('/profil'); await expect(page.getByRole('alert')).toContainText('spojenie prerušilo');
  state.readOffline = false; await page.getByRole('button', { name: 'Načítať aktuálny stav' }).click(); await expect(save(page)).toBeEnabled();
});

test('mock profile: password login returns to the safe /profil path', async ({ page }) => {
  const { auth } = await profileFixture(page); auth.account = null; auth.refreshAccount = null;
  await page.goto('/profil'); await expect(page).toHaveURL('/prihlasenie');
  await page.getByLabel('Email', { exact: true }).fill(customer.email); await page.getByLabel('Heslo', { exact: true }).fill('synthetic-test-password');
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click();
  await expect(page).toHaveURL('/profil'); await expect(save(page)).toBeEnabled();
});

test('mock profile: Google-only customer can edit profile and retain account methods', async ({ page }) => {
  const { auth } = await profileFixture(page); auth.password = false; auth.googleLinked = true; auth.googleEnabled = true;
  await page.goto('/ucet'); await page.getByRole('link', { name: 'Váš zákaznícky profil' }).click();
  await expect(save(page)).toBeEnabled(); await page.getByLabel('Meno', { exact: true }).fill('Google customer'); await save(page).click();
  await expect(page.getByRole('status')).toContainText('uložené'); await page.getByRole('link', { name: 'Správa prihlásenia', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Odpojiť Google' })).toBeDisabled();
});

for (const roles of [['DRIVER'], ['ADMIN'], ['DRIVER', 'ADMIN']]) {
  test(`mock profile: ${roles.join('+')} without CUSTOMER cannot request profile but can use /ucet`, async ({ page }) => {
    await authFixture(page, { ...customer, roles }); let reads = 0;
    page.on('request', request => { if (request.url().endsWith('/customers/me')) reads++; });
    await page.goto('/profil'); await expect(page.getByRole('heading', { level: 1 })).toHaveText('Prístup nie je povolený.');
    expect(reads).toBe(0); await page.goto('/ucet'); await expect(page.getByRole('heading', { level: 1 })).toHaveText('Váš účet');
    await expect(page.getByRole('link', { name: 'Váš zákaznícky profil' })).toHaveCount(0);
  });
}

test('mock profile: cross-tab invalidation hides private fields before another account is verified', async ({ page }) => {
  const { auth } = await profileFixture(page); await page.goto('/profil'); await expect(save(page)).toBeEnabled();
  await page.evaluate(() => { const c = new BroadcastChannel('taxido-auth'); c.postMessage('changing'); c.close(); });
  await expect(page.getByLabel('Meno', { exact: true })).toHaveCount(0); await expect(page.locator('main')).not.toContainText(customer.email);
  auth.account = driver;
  await page.evaluate(() => { const c = new BroadcastChannel('taxido-auth'); c.postMessage('changed'); c.close(); });
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Prístup nie je povolený.');
});

test('mock profile: logout in another tab removes current data', async ({ page }) => {
  const { auth } = await profileFixture(page); await page.goto('/profil'); await expect(save(page)).toBeEnabled();
  auth.account = null; auth.refreshAccount = null;
  await page.evaluate(() => { const c = new BroadcastChannel('taxido-auth'); c.postMessage('changing'); c.postMessage('changed'); c.close(); });
  await expect(page).toHaveURL('/prihlasenie'); await expect(page.getByLabel('Meno', { exact: true })).toHaveCount(0);
});

test('mock profile: another tab save blocks a stale draft until explicit reload', async ({ page }) => {
  const { state } = await profileFixture(page); await page.goto('/profil'); await expect(save(page)).toBeEnabled();
  await page.getByLabel('Meno', { exact: true }).fill('Local draft'); state.profile = { ...customerProfile, firstName: 'Other tab' };
  await page.evaluate(() => { const c = new BroadcastChannel('taxido-profile'); c.postMessage('changed'); c.close(); });
  await expect(save(page)).toBeDisabled(); await expect(page.getByRole('status')).toContainText('inej karte');
  await page.getByRole('button', { name: 'Načítať aktuálne údaje' }).click(); await expect(page.getByLabel('Meno', { exact: true })).toHaveValue('Other tab');
});

test('mock profile: late old-account read cannot replace the new customer profile', async ({ page }) => {
  const { auth, state } = await profileFixture(page);
  let release!: () => void; state.holdRead = new Promise(resolve => { release = resolve; });
  await page.goto('/profil'); await expect.poll(() => state.reads).toBe(1);
  auth.account = { ...customer, accountId: '40000000-0000-4000-8000-000000000004', email: 'other@example.test' };
  state.profile = { ...customerProfile, accountId: auth.account.accountId, firstName: 'Other customer' }; state.holdRead = null;
  await page.evaluate(() => { const c = new BroadcastChannel('taxido-auth'); c.postMessage('changing'); c.postMessage('changed'); c.close(); });
  await expect(page.getByLabel('Meno', { exact: true })).toHaveValue('Other customer'); release();
  await expect(page.getByLabel('Meno', { exact: true })).toHaveValue('Other customer');
  await expect(page.locator('main')).not.toContainText(customer.email);
});

test('mock profile: two open tabs receive profile save notification', async ({ page, context }) => {
  await profileFixture(page); await page.goto('/profil'); await expect(save(page)).toBeEnabled();
  const second = await context.newPage(); const { state } = await profileFixture(second);
  await second.goto('/profil'); await expect(save(second)).toBeEnabled(); await expect(save(page)).toBeEnabled();
  await second.getByLabel('Meno', { exact: true }).fill('Unsaved second tab');
  state.profile = { ...customerProfile, firstName: 'Saved first tab' };
  await page.getByLabel('Meno', { exact: true }).fill('Saved first tab'); await save(page).click();
  await expect(save(second)).toBeDisabled(); await expect(second.getByRole('status')).toContainText('inej karte');
  await second.getByRole('button', { name: 'Načítať aktuálne údaje' }).click();
  await expect(second.getByLabel('Meno', { exact: true })).toHaveValue('Saved first tab'); await second.close();
});

test('mock profile: late mutation after session/account switch is neither replayed nor displayed', async ({ page }) => {
  const { auth, state } = await profileFixture(page); await page.goto('/profil'); await expect(save(page)).toBeEnabled();
  let release!: () => void; state.holdWrite = new Promise(resolve => { release = resolve; });
  await page.getByLabel('Meno', { exact: true }).fill('Previous account mutation'); await save(page).click();
  await expect.poll(() => state.writes.length).toBe(1);
  auth.account = { ...customer, accountId: '40000000-0000-4000-8000-000000000004', email: 'other@example.test' };
  state.profile = { ...customerProfile, accountId: auth.account.accountId, firstName: 'Current customer' };
  await page.evaluate(() => { const c = new BroadcastChannel('taxido-auth'); c.postMessage('changing'); c.postMessage('changed'); c.close(); });
  await expect(page.getByLabel('Meno', { exact: true })).toHaveValue('Current customer'); release();
  await expect(page.getByLabel('Meno', { exact: true })).toHaveValue('Current customer'); expect(state.writes).toHaveLength(1);
});

for (const colorScheme of ['light', 'dark'] as const) {
  for (const width of [320, 375, 768, 1440]) {
    test(`mock profile: ${width}px ${colorScheme}, keyboard, a11y and 200% text`, async ({ page }) => {
      await profileFixture(page); await page.setViewportSize({ width, height: 960 }); await page.emulateMedia({ colorScheme });
      await page.goto('/profil'); await expect(save(page)).toBeEnabled(); await page.evaluate(() => document.fonts.ready);
      const audit = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze(); expect(audit.violations).toEqual([]);
      if ([375, 1440].includes(width)) await page.screenshot({ path: `${evidence}/profile-${width}-${colorScheme}.png`, fullPage: true });
      await page.getByLabel('Meno', { exact: true }).focus(); await page.keyboard.press('Tab'); await expect(page.getByLabel('Priezvisko', { exact: true })).toBeFocused();
      await page.addStyleTag({ content: 'html { font-size: 200%; }' });
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth)).toBe(true);
    });
  }
}
