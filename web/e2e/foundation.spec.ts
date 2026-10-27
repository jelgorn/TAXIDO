import { test, expect } from './fixtures';
import AxeBuilder from '@axe-core/playwright';
import { mkdir, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { authFixture, customer } from './helpers/auth';

const evidence = fileURLToPath(new URL('../../docs/product/web-registration-evidence/', import.meta.url));
const routes = ['/', '/jazda', '/pre-vodicov', '/ako-to-funguje', '/prihlasenie', '/registracia', '/overenie-emailu', '/moje-jazdy', '/jazdy/synthetic-id', '/ucet', '/vodic', '/vodic/ponuky', '/vodic/aktivna-jazda', '/admin', '/admin/dispecing', '/neexistuje'];
const measurements: unknown[] = [];

test.beforeAll(async () => { await mkdir(evidence, { recursive: true }); });
test.beforeEach(async ({ page }) => {
  await authFixture(page, { ...customer, roles: ['CUSTOMER', 'DRIVER', 'ADMIN'] });
  await page.route('**/api/v1/bookings?*', route => {
    expect(route.request().method()).toBe('GET');
    expect(new URL(route.request().url()).search).toBe('?scope=ACTIVE&limit=20');
    return route.fulfill({ json: { items: [], nextCursor: null } });
  });
});
test.afterAll(async ({ browser }) => {
  await writeFile(`${evidence}/responsive-checks.json`, JSON.stringify({
    date: '2026-10-25', timezone: 'Europe/Bratislava', browser: `Microsoft Edge ${browser.version()}`,
    build: 'Vite production preview', measurements,
  }, null, 2) + '\n');
});

for (const colorScheme of ['light', 'dark'] as const) {
  for (const width of [320, 375, 768, 1024, 1440]) {
    test(`${colorScheme} ${width}px: all routes, overflow, targets, only authorized read models`, async ({ page }) => {
      await page.setViewportSize({ width, height: 960 });
      await page.emulateMedia({ colorScheme, reducedMotion: 'reduce' });
      const apiRequests: string[] = [];
      const externalRequests: string[] = [];
      const errors: string[] = [];
      page.on('request', request => {
        if (new URL(request.url()).pathname.startsWith('/api/') && !new URL(request.url()).pathname.startsWith('/api/v1/web/auth/')) apiRequests.push(request.url());
        const url = new URL(request.url());
        if (url.origin !== 'http://127.0.0.1:4173' && !(url.origin === 'https://maps.googleapis.com' && url.pathname === '/maps/api/js')) externalRequests.push(request.url());
      });
      page.on('pageerror', error => errors.push(error.message));
      for (const route of routes) {
        await page.goto(route);
        if (route === '/jazda') await expect(page.locator('[data-map-state]')).toHaveAttribute('data-map-state', 'ready');
        await expect(page.locator('.desktop-navigation')).toContainText('Účet');
        await page.evaluate(() => document.fonts.ready);
        await expect(page.locator('main h1')).toBeVisible();
        await expect(page.locator('main h1')).toBeFocused();
        await expect(page.getByRole('main')).toHaveCount(1);
        const size = await page.evaluate(() => ({ viewport: document.documentElement.clientWidth, content: document.documentElement.scrollWidth }));
        expect(size.content, `${route} overflows at ${width}px`).toBeLessThanOrEqual(size.viewport);
        const smallTargets = await page.locator('a, button, input, select').evaluateAll(elements => elements.filter(element => {
          const rect = element.getBoundingClientRect();
          return rect.width > 0 && rect.height > 0 && getComputedStyle(element).visibility !== 'hidden'
            && !element.classList.contains('skip-link') && (rect.height < 44 || rect.width < 44);
        }).map(element => ({ text: element.textContent, height: element.getBoundingClientRect().height, width: element.getBoundingClientRect().width })));
        expect(smallTargets, `${route}: touch targets`).toEqual([]);
        let axeViolations: number | undefined;
        if (width === 375 || width === 1440) {
          const accessibility = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze();
          expect(accessibility.violations, `${route}: accessibility`).toEqual([]);
          axeViolations = accessibility.violations.length;
        }
        measurements.push({ route, width, height: 960, colorScheme, ...size, axeViolations });
        if (route === '/' && width < 1024) {
          const trigger = page.locator('button[aria-controls="mobile-navigation"]');
          await trigger.click();
          await expect(trigger).toHaveAttribute('aria-expanded', 'true');
          const menuSize = await page.evaluate(() => ({ viewport: document.documentElement.clientWidth, content: document.documentElement.scrollWidth }));
          expect(menuSize.content).toBeLessThanOrEqual(menuSize.viewport);
          measurements.push({ route, width, colorScheme, menuOpen: true, ...menuSize });
          if (width === 375 && colorScheme === 'light') {
            await page.screenshot({ path: `${evidence}/menu-375-light.png`, fullPage: true });
          }
          await trigger.click();
        }
        if ((route === '/' || route === '/jazda') && (width === 375 || width === 1440)) {
          await page.screenshot({ path: `${evidence}/${route === '/' ? 'home' : 'ride'}-${width}-${colorScheme}.png`, fullPage: true });
        }
      }
      const expectedReads = ['/bookings?scope=ACTIVE&limit=20', '/admin/dispatch/queue?limit=20', '/drivers/me', '/drivers/me', '/drivers/me', '/drivers/me/active-booking', '/drivers/me/active-booking', '/drivers/me/active-booking', '/drivers/me/active-vehicle', '/drivers/me/active-vehicle', '/drivers/me/vehicles', '/drivers/me/offers?page=0&size=20'];
      expect(apiRequests.sort()).toEqual(expectedReads.map(path => `http://127.0.0.1:4173/api/v1${path}`).sort());
      expect(externalRequests).toEqual([]);
      expect(errors).toEqual([]);
    });
  }
}

test('mobile keyboard menu, Escape, navigation, current link and desktop reset', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 900 });
  await page.goto('/');
  // Session bootstrap moves focus to the heading; wait before exercising keyboard input.
  await expect(page.locator('.desktop-navigation')).toContainText('Účet');
  await expect(page.locator('main h1')).toBeFocused();
  const trigger = page.locator('button[aria-controls="mobile-navigation"]');
  await trigger.focus();
  await page.keyboard.press('Enter');
  await expect(trigger).toHaveAttribute('aria-expanded', 'true');
  await page.keyboard.press('Tab');
  await expect(page.locator('.header-action')).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(page.getByRole('navigation', { name: 'Mobilná navigácia' }).getByRole('link', { name: 'Ako to funguje' })).toBeFocused();
  await page.keyboard.press('Escape');
  await expect(trigger).toBeFocused();
  await expect(trigger).toHaveAttribute('aria-expanded', 'false');
  await page.keyboard.press('Space');
  await page.getByRole('navigation', { name: 'Mobilná navigácia' }).getByRole('link', { name: 'Pre vodičov' }).click();
  await expect(page).toHaveURL('/pre-vodicov');
  await expect(page.locator('main h1')).toBeFocused();
  await expect(trigger).toHaveAttribute('aria-expanded', 'false');
  await trigger.click();
  const current = page.getByRole('navigation', { name: 'Mobilná navigácia' }).getByRole('link', { name: 'Pre vodičov' });
  await expect(current).toHaveAttribute('aria-current', 'page');
  await current.click();
  await expect(trigger).toHaveAttribute('aria-expanded', 'false');
  await trigger.click();
  await page.setViewportSize({ width: 1440, height: 960 });
  await expect(trigger).toBeHidden();
  await page.setViewportSize({ width: 375, height: 900 });
  await expect(trigger).toHaveAttribute('aria-expanded', 'false');
});

test('keyboard skip link, focus indicator, CTA and browser history', async ({ page }) => {
  await page.goto('/');
  const skip = page.getByRole('link', { name: 'Preskočiť na obsah' });
  await expect(page.locator('.desktop-navigation')).toContainText('Účet');
  await expect(page.locator('main h1')).toBeFocused();
  const headerTargets = await page.locator('header a:visible, header button:visible').count();
  // Route navigation focuses H1; Shift+Tab traverses the header back to the skip link.
  for (let step = 0; step < headerTargets + 1 && !(await skip.evaluate(element => element === document.activeElement)); step++) {
    await page.keyboard.press('Shift+Tab');
  }
  await expect(skip).toBeFocused();
  await expect(skip).toBeInViewport();
  expect(await skip.evaluate(element => getComputedStyle(element).outlineStyle)).not.toBe('none');
  await page.keyboard.press('Enter');
  await expect(page.getByRole('main')).toBeFocused();
  await page.getByRole('main').getByRole('link', { name: 'Objednať jazdu', exact: true }).click();
  await expect(page).toHaveURL('/jazda');
  await expect(page.getByRole('button', { name: 'Zistiť cenu' })).toBeDisabled();
  await page.goBack();
  await expect(page.locator('main h1')).toHaveText('Vaša cesta sa začína tu.');
  await page.goForward();
  await expect(page.locator('main h1')).toHaveText('Objednať jazdu');
});

for (const colorScheme of ['light', 'dark'] as const) {
  for (const width of [320, 768, 1440]) {
    test(`${colorScheme}: 200% text at ${width}px and reduced motion`, async ({ page }) => {
      await page.setViewportSize({ width, height: 960 });
      await page.emulateMedia({ colorScheme, reducedMotion: 'reduce' });
      for (const route of routes) {
        await page.goto(route);
        await expect(page.locator('.desktop-navigation')).toContainText('Účet');
        await page.evaluate(() => document.fonts.ready);
        await page.addStyleTag({ content: 'html { font-size: 200%; }' });
        const size = await page.evaluate(() => ({ viewport: document.documentElement.clientWidth, content: document.documentElement.scrollWidth }));
        expect(size.content, `${route}: 200% text at ${width}px`).toBeLessThanOrEqual(size.viewport);
        expect(await page.locator(':root').evaluate(element => parseFloat(getComputedStyle(element).getPropertyValue('--motion-base')))).toBe(0);
        measurements.push({ route, width, colorScheme, textZoom: '200%', reducedMotion: true, ...size });
      }
    });
  }
}
