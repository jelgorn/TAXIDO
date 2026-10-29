import { expect, test } from '@playwright/test';
import AxeBuilder from '@axe-core/playwright';
import { mkdirSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';

const evidence = resolve('../docs/design/ds01-evidence/web');
test.beforeEach(async ({ page }) => {
  await page.route('**/*', route => {
    const url = new URL(route.request().url());
    if (url.origin !== 'http://127.0.0.1:4175' || url.pathname.startsWith('/api/')) {
      throw new Error('Component fixture attempted an external/API request: ' + url.origin + url.pathname);
    }
    return route.continue();
  });
});

for (const theme of ['light', 'dark']) {
  test(`${theme}: real keyboard, blocked states, hover/pressed, computed contrast and axe`, async ({ page }) => {
    await page.goto('/fixtures/design-system.html?theme=' + theme);
    await page.evaluate(() => document.fonts.ready);
    const client = await page.context().newCDPSession(page);
    const domDocument = await client.send('DOM.getDocument');
    const fontNode = await client.send('DOM.querySelector', { nodeId: domDocument.root.nodeId, selector: 'button' });
    await client.send('CSS.enable');
    const renderedFonts = await client.send('CSS.getPlatformFontsForNode', { nodeId: fontNode.nodeId });
    expect(renderedFonts.fonts.length).toBeGreaterThan(0);
    expect(renderedFonts.fonts.every(font => font.familyName === 'Lato' && font.isCustomFont)).toBe(true);
    const primary = page.getByRole('button', { name: 'Pokračovať', exact: true });
    await page.keyboard.press('Tab'); await expect(primary).toBeFocused();
    await page.keyboard.press('Enter'); await page.keyboard.press('Space');
    await expect(page.getByRole('status')).toHaveText('Aktivácie: 2');
    await expect(page.getByRole('button', { name: 'Potvrdiť · Načítava sa' })).toBeDisabled();
    await expect(page.getByRole('button', { name: 'Potvrdiť · Načítava sa' })).toHaveAttribute('aria-busy', 'true');
    await expect(page.getByRole('button', { name: 'Nedostupné' })).toBeDisabled();
    const measured: object[] = [];
    for (const label of ['Pokračovať', 'Upraviť výber', 'Zobraziť možnosti', 'Odstrániť testovací výber', 'Nedostupné', 'Potvrdiť · Načítava sa']) {
      const button = page.getByRole('button', { name: label, exact: true });
      for (const state of ['default', 'hover', 'pressed']) {
        await page.mouse.move(0, 0);
        if (state !== 'default') await button.hover({ force: true });
        if (state === 'pressed') await page.mouse.down();
        const result = await button.evaluate(node => {
          const c = getComputedStyle(node), host = getComputedStyle(node.closest('.tx-surface')!);
          const rgb = (v: string) => v.match(/[\d.]+/g)!.slice(0, 3).map(Number);
          const lum = (v: string) => rgb(v).map(n => n / 255).map(n => n <= .04045 ? n / 12.92 : ((n + .055) / 1.055) ** 2.4)
            .reduce((sum, n, i) => sum + n * [.2126, .7152, .0722][i], 0);
          const bg = c.backgroundColor === 'rgba(0, 0, 0, 0)' ? host.backgroundColor : c.backgroundColor;
          const a = lum(c.color), b = lum(bg);
          return { ratio: (Math.max(a, b) + .05) / (Math.min(a, b) + .05), foreground: c.color, background: bg,
            width: node.getBoundingClientRect().width, height: node.getBoundingClientRect().height };
        });
        if (state === 'pressed') await page.mouse.up();
        expect(result.ratio).toBeGreaterThanOrEqual(4.5);
        expect(result.width).toBeGreaterThanOrEqual(44); expect(result.height).toBeGreaterThanOrEqual(44);
        measured.push({ label, state, ...result });
      }
    }
    await primary.focus();
    await page.keyboard.press('Tab');
    await expect(page.getByTestId('focus')).toBeFocused();
    const focus = await page.getByTestId('focus').evaluate(node => {
      const c = getComputedStyle(node); return { style: c.outlineStyle, width: c.outlineWidth, duration: c.transitionDuration };
    });
    expect(focus.style).toBe('solid'); expect(focus.width).toBe('3px'); expect(focus.duration).toBe('0s');
    expect((await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa']).analyze()).violations).toEqual([]);
    mkdirSync(evidence, { recursive: true });
    writeFileSync(resolve(evidence, `computed-${theme}.json`), JSON.stringify(measured, null, 2) + '\n');
    writeFileSync(resolve(evidence, `fonts-${theme}.json`), JSON.stringify(renderedFonts, null, 2) + '\n');
  });
}

for (const width of [320, 390, 768, 1440]) for (const theme of ['light', 'dark']) for (const scale of [1, 2]) {
  test(`fixture ${width}px ${theme} ${scale * 100}% text`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 });
    await page.goto(`/fixtures/design-system.html?theme=${theme}&scale=${scale}`);
    await page.evaluate(() => document.fonts.ready);
    expect(await page.evaluate(() => document.fonts.check('700 16px Lato'))).toBe(true);
    await page.getByRole('button', { name: 'Pokračovať', exact: true }).focus();
    await page.keyboard.press('Tab');
    await expect(page.getByTestId('focus')).toBeFocused();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
    const boxes = await page.getByRole('button').evaluateAll(nodes => nodes.map(node => {
      const r = node.getBoundingClientRect(); return { left: r.left, right: r.right };
    }));
    expect(boxes.every(b => b.left >= 0 && b.right <= width)).toBe(true);
    mkdirSync(evidence, { recursive: true });
    await page.screenshot({ path: resolve(evidence, `${width}-${theme}-${scale * 100}.png`), fullPage: true });
  });
}

test('200% CSS zoom reflows without clipping at 390px', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 900 });
  await page.goto('/fixtures/design-system.html');
  await page.evaluate(() => { document.documentElement.style.zoom = '2'; });
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await page.getByRole('button', { name: 'Pokračovať', exact: true }).click();
  await expect(page.getByRole('status')).toHaveText('Aktivácie: 1');
});
