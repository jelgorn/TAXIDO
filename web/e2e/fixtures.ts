import { test as base, expect } from '@playwright/test';
import { readFile } from 'node:fs/promises';

// The bootstrap response is a local Google API stub. No request reaches Google.
export const test = base.extend({
  context: async ({ context, baseURL }, runTest) => {
    const external: string[] = [];
    const googleStub = await readFile(new URL('./fixtures/google-maps.js', import.meta.url), 'utf8');
    await context.route('**/*', async route => {
      const url = new URL(route.request().url());
      if (url.origin === 'https://maps.googleapis.com' && url.pathname === '/maps/api/js') return route.fulfill({ contentType: 'text/javascript', body: googleStub });
      if (url.origin !== new URL(baseURL!).origin) { external.push(url.origin); return route.abort('blockedbyclient'); }
      if (url.pathname === '/map-config.json') return route.fulfill({ json: { enabled: true, provider: 'google', browserApiKey: 'test-browser-key-without-access', mapId: '0123456789abcdef', language: 'sk', region: 'SK' } });
      return route.fallback();
    });
    await runTest(context);
    expect(external, 'Only the locally fulfilled Google bootstrap is allowed; no real external traffic').toEqual([]);
  },
});
export { expect, type Page } from '@playwright/test';
