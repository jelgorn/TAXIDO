import { expect, it, vi } from 'vitest';
import { configuredMap, loadMapConfig } from './map-config';

const config = { enabled: true, provider: 'google', browserApiKey: 'test-browser-key-without-access', mapId: '0123456789abcdef', language: 'sk', region: 'SK' };
it('requires explicit Google configuration and never enables a development fallback', () => {
  expect(configuredMap({ enabled: false })).toBeNull();
  expect(configuredMap(config)).toEqual(config);
});
it.each([null, {}, { ...config, enabled: 'true' }, { ...config, provider: 'other' }, { ...config, browserApiKey: '' }, { ...config, mapId: 'DEMO_MAP_ID' }, { ...config, mapId: '' }, { ...config, language: 'en' }, { ...config, region: 'US' }])('rejects malformed or demo configuration: %j', value => {
  expect(() => configuredMap(value)).toThrow();
});
it('loads public runtime configuration without credentials or cache', async () => {
  const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify(config))); vi.stubGlobal('fetch', fetchMock);
  expect(await loadMapConfig(new AbortController().signal)).toEqual(config);
  expect(fetchMock).toHaveBeenCalledWith('/map-config.json', expect.objectContaining({ credentials: 'omit', cache: 'no-store' }));
});
it('fails closed on unavailable configuration', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('{}', { status: 503 })));
  await expect(loadMapConfig(new AbortController().signal)).rejects.toThrow();
});
