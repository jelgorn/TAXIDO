import { test, expect } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';

// Opt-in only: requires disposable test accounts and the explicitly named isolated DB container.
test.skip(!process.env.TAXIDO_REAL_ACCOUNTS_FILE, 'Requires isolated real backend/account setup; never counted as mocked E2E.');

test('real backend: cookie/CSRF lifecycle, reload, refresh, revocation and account switch', async ({ page }) => {
  const fixtures = JSON.parse(readFileSync(process.env.TAXIDO_REAL_ACCOUNTS_FILE!, 'utf8')) as {
    customer: { email: string; password: string }; driver: { email: string; password: string };
  };
  for (const account of [fixtures.customer, fixtures.driver]) expect(account.email.endsWith('@example.test')).toBe(true);
  const requests: string[] = [];
  page.on('request', request => { if (new URL(request.url()).pathname === '/api/v1/web/auth/refresh') requests.push('refresh'); });
  await page.goto('/prihlasenie');
  await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeEnabled();
  const before = await page.context().cookies();
  const csrfBefore = before.find(cookie => cookie.name.endsWith('XSRF-TOKEN') || cookie.name === 'TAXIDO_DEV_XSRF_TOKEN')?.value;
  await page.getByLabel('Email', { exact: true }).fill(fixtures.customer.email);
  await page.getByLabel('Heslo', { exact: true }).fill('deliberately-wrong-test-password');
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('Email alebo heslo nie sú správne');
  await page.getByLabel('Heslo', { exact: true }).fill(fixtures.customer.password);
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click();
  await expect(page.locator('.auth-identity')).toHaveText(fixtures.customer.email);
  const cookies = await page.context().cookies();
  const sessionCookie = cookies.find(cookie => ['__Host-TAXIDO_SESSION', 'TAXIDO_DEV_SESSION'].includes(cookie.name))!;
  expect(!!sessionCookie?.httpOnly).toBe(true);
  expect(cookies.some(cookie => ['__Host-TAXIDO_REFRESH', 'TAXIDO_DEV_REFRESH'].includes(cookie.name) && cookie.httpOnly)).toBe(true);
  expect(cookies.find(cookie => cookie.name.endsWith('XSRF-TOKEN') || cookie.name === 'TAXIDO_DEV_XSRF_TOKEN')?.value !== csrfBefore).toBe(true);
  expect(await page.evaluate(() => document.cookie.includes('TAXIDO_SESSION') || document.cookie.includes('TAXIDO_REFRESH'))).toBe(false);
  expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
  // Rejected CSRF must not revoke the existing session.
  const rejected = await page.evaluate(async () => (await fetch('/api/v1/web/auth/logout', { method: 'POST', headers: { 'X-XSRF-TOKEN': 'invalid' }, credentials: 'same-origin' })).status);
  expect(rejected).toBe(403);
  await page.reload(); await expect(page.locator('.auth-identity')).toHaveText(fixtures.customer.email);
  const response = await page.request.get('/api/v1/web/auth/me');
  const me = await response.json();
  expect(me.roles).toEqual(['CUSTOMER']);
  expect(/^[0-9a-f-]{36}$/i.test(me.accountId)).toBe(true);
  const refreshedBefore = requests.length;
  // Exact isolated container/database; never alters an existing development database.
  execFileSync('docker', ['exec', '-i', 'taxido-i02-postgres', 'psql', '-X', '-v', 'ON_ERROR_STOP=1', '-U', 'test_bootstrap', '-d', 'taxido_i02_test'], {
    input: `UPDATE taxido.identity_session SET created_at=now()-interval '2 hours', expires_at=now()-interval '1 hour' WHERE account_id='${me.accountId}' AND revoked_at IS NULL;`, stdio: ['pipe', 'pipe', 'pipe'],
  });
  await page.reload(); await expect(page.locator('.auth-identity')).toHaveText(fixtures.customer.email);
  expect(requests.length - refreshedBefore).toBe(1);
  const rotatedCookie = (await page.context().cookies()).find(cookie => cookie.name === sessionCookie.name)!;
  expect(rotatedCookie.value !== sessionCookie.value).toBe(true);
  await page.getByRole('button', { name: 'Odhlásiť sa', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeEnabled();
  expect((await page.context().cookies()).some(cookie => ['__Host-TAXIDO_SESSION', 'TAXIDO_DEV_SESSION', '__Host-TAXIDO_REFRESH', 'TAXIDO_DEV_REFRESH'].includes(cookie.name))).toBe(false);
  const revoked = await page.request.get('/api/v1/web/auth/me', { headers: { Cookie: `${rotatedCookie.name}=${rotatedCookie.value}` } });
  expect(revoked.status()).toBe(401);
  await page.getByLabel('Email', { exact: true }).fill(fixtures.driver.email);
  await page.getByLabel('Heslo', { exact: true }).fill(fixtures.driver.password);
  await page.getByRole('button', { name: 'Prihlásiť sa', exact: true }).click();
  await expect(page.locator('.auth-identity')).toHaveText(fixtures.driver.email);
  await expect(page.locator('main')).not.toContainText(fixtures.customer.email);
  await page.goto('/moje-jazdy'); await expect(page.getByRole('heading', { level: 1 })).toHaveText('Prístup nie je povolený.');
  await page.goto('/vodic'); await expect(page.getByRole('heading', { level: 1 })).toHaveText('Vodičskú zónu pripravujeme.');
  await page.goto('/prihlasenie'); await page.getByRole('button', { name: 'Odhlásiť sa', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Prihlásiť sa', exact: true })).toBeEnabled();
});
