import { expect, it, vi } from 'vitest';
import { configuredStyle, loadMapStyle } from './map-config';

it('has no production community/demo map fallback', () => {
  expect(configuredStyle({ styleUrl: null }, false)).toBeNull();
  for (const url of ['https://demotiles.maplibre.org/style.json', 'https://tile.openstreetmap.org/style.json', '//foreign.test/style.json', 'javascript:alert(1)', 'https://user:secret@provider.test/style.json']) {
    expect(() => configuredStyle({ styleUrl: url }, false)).toThrow();
  }
});
it('allows an explicit provider or same-origin style and dev-only OSM with visible attribution', () => {
  expect(configuredStyle({ styleUrl: 'https://provider.example.test/style.json' }, false)).toBe('https://provider.example.test/style.json');
  expect(configuredStyle({ styleUrl: '/maps/style.json' }, false)).toBe(new URL('/maps/style.json', window.location.origin).href);
  const development = configuredStyle({ styleUrl: null }, true);
  expect(JSON.stringify(development)).toContain('https://tile.openstreetmap.org/{z}/{x}/{y}.png');
  expect(JSON.stringify(development)).toContain('OpenStreetMap');
});
it('fails closed on an invalid or unavailable config without authenticating to a tile provider', async () => {
  const fetchMock = vi.fn().mockResolvedValue(new Response('{}', { status: 503 })); vi.stubGlobal('fetch', fetchMock);
  await expect(loadMapStyle(new AbortController().signal)).rejects.toThrow();
  expect(fetchMock).toHaveBeenCalledWith('/map-config.json', expect.objectContaining({ credentials: 'omit' }));
  expect(() => configuredStyle({}, false)).toThrow();
});
