import { test, expect } from '@playwright/test';
import { authFixture } from './helpers/auth';

test.beforeEach(async ({ page }) => { await authFixture(page); });

for (const colorScheme of ['light', 'dark'] as const) {
  test(`${colorScheme}: official responsive logos, fonts and semantic contrast`, async ({ page }) => {
    await page.emulateMedia({ colorScheme });
    await page.goto('/');
    await page.evaluate(() => document.fonts.ready);
    for (const width of [320, 375, 768, 1024, 1440]) {
      await page.setViewportSize({ width, height: 960 });
      for (const region of ['header', 'footer']) {
        const logo = page.locator(`${region} .wordmark`);
        await expect(logo).toHaveAccessibleName('TAXIDO, úvodná stránka');
        const img = logo.locator('img');
        await expect(img).toHaveAttribute('alt', '');
        const dimensions = await img.evaluate((element: HTMLImageElement) => ({
          src: element.currentSrc, complete: element.complete,
          width: element.width, height: element.height, natural: element.naturalWidth,
        }));
        expect(dimensions.src).toContain(colorScheme === 'dark' ? 'taxido-reverse-no-tagline.svg' : 'taxido-primary-no-tagline.svg');
        expect(dimensions.complete && dimensions.natural > 0).toBe(true);
        expect(dimensions.width / dimensions.height).toBeCloseTo(663 / 178, 1);
      }
    }
    const loaded = await page.evaluate(() => ({
      body: document.fonts.check('400 16px "Inter"'),
      heading: document.fonts.check('600 32px "Inter Display"'),
    }));
    expect(loaded).toEqual({ body: true, heading: true });
    // Resolve tokens through actual CSS colors, including references to the brand primitives.
    const contrasts = await page.evaluate(() => {
      const probe = document.createElement('span');
      document.body.append(probe);
      function luminance(token: string) {
        probe.style.color = `var(${token})`;
        const rgb = getComputedStyle(probe).color.match(/[\d.]+/g)!.slice(0, 3).map(Number);
        const linear = rgb.map(channel => {
          const value = channel / 255;
          return value <= .04045 ? value / 12.92 : ((value + .055) / 1.055) ** 2.4;
        });
        return .2126 * linear[0] + .7152 * linear[1] + .0722 * linear[2];
      }
      const pairs = [
        ...['--color-background', '--color-surface', '--color-surface-subtle', '--color-accent-subtle']
          .flatMap(background => ['--color-text', '--color-text-muted'].map(foreground => ({ foreground, background, minimum: 4.5 }))),
        { foreground: '--color-on-accent', background: '--color-accent', minimum: 4.5 },
        ...['--color-background', '--color-surface', '--color-surface-subtle']
          .flatMap(background => ['--color-focus', '--color-border'].map(foreground => ({ foreground, background, minimum: 3 }))),
      ];
      const results = pairs.map(pair => {
        const values = [luminance(pair.foreground), luminance(pair.background)].sort((a, b) => b - a);
        return { ...pair, ratio: (values[0] + .05) / (values[1] + .05) };
      });
      probe.remove();
      return results;
    });
    for (const contrast of contrasts) {
      expect(contrast.ratio, `${contrast.foreground} on ${contrast.background}`).toBeGreaterThanOrEqual(contrast.minimum);
    }
  });
}

test('metadata assets and truthful browser manifest resolve locally', async ({ page, request }) => {
  await page.goto('/');
  const manifestPath = await page.locator('link[rel="manifest"]').getAttribute('href');
  const response = await request.get(manifestPath!);
  expect(response.ok()).toBe(true);
  const manifest = await response.json();
  expect(manifest.display).toBe('browser');
  expect(manifest.start_url).toBe('/');
  expect(manifest.scope).toBe('/');
  const assets = await page.locator('link[rel="icon"], link[rel="apple-touch-icon"], link[rel="preload"]').evaluateAll(elements => elements.map(element => element.getAttribute('href')!));
  for (const path of [...assets, ...manifest.icons.map((icon: { src: string }) => icon.src), '/banners/og-share-1200x630.png']) {
    expect(path).toMatch(/^\/(icons|fonts|banners)\//);
    const asset = await request.get(path);
    expect(asset.ok(), path).toBe(true);
    expect(asset.headers()['content-type'], path).not.toContain('text/html');
  }
  // A deployment origin has not been confirmed; no fabricated social/canonical URL.
  await expect(page.locator('meta[property="og:url"], meta[property="og:image"], link[rel="canonical"]')).toHaveCount(0);
  expect(await page.evaluate(async () => (await navigator.serviceWorker.getRegistrations()).length)).toBe(0);
});
