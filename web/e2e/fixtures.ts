import { test as base, expect } from '@playwright/test';
import { readFile } from 'node:fs/promises';

// Every mock browser test uses local map data. Unexpected external traffic is blocked AND fails.
export const test = base.extend({
  context: async ({ context, baseURL }, runTest) => {
    const external: string[] = [];
    const countries = await readFile(new URL('./fixtures/countries.geojson', import.meta.url), 'utf8');
    await context.route('**/*', async route => {
      const url = new URL(route.request().url());
      if (url.origin !== new URL(baseURL!).origin) { external.push(url.origin); return route.abort('blockedbyclient'); }
      if (url.pathname === '/map-config.json') return route.fulfill({ json: { styleUrl: '/__map-fixture__/style.json' } });
      if (url.pathname === '/__map-fixture__/countries.geojson') return route.fulfill({ contentType: 'application/json', body: countries });
      if (url.pathname === '/__map-fixture__/style.json') return route.fulfill({ json: {
        version: 8, sources: { countries: { type: 'geojson', data: `${baseURL}/__map-fixture__/countries.geojson`, attribution: 'TEST MAP · Natural Earth 1:110m · public domain' } },
        layers: [{ id: 'background', type: 'background', paint: { 'background-color': '#e5ebe8' } },
          { id: 'countries', type: 'fill', source: 'countries', paint: { 'fill-color': ['case', ['==', ['get', 'code'], 'SVK'], '#f5d8c9', '#d1dcd3'] } },
          { id: 'borders', type: 'line', source: 'countries', paint: { 'line-color': '#758a82', 'line-width': 1.5 } }],
      } });
      return route.fallback();
    });
    await runTest(context);
    expect(external, 'No real external requests (including map tiles, styles or glyphs) are allowed').toEqual([]);
  },
});
export { expect, type Page } from '@playwright/test';
