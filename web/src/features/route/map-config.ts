export type MapConfig = { enabled: true; provider: 'google'; browserApiKey: string; mapId: string; language: 'sk'; region: 'SK' };

export function configuredMap(value: unknown): MapConfig | null {
  if (typeof value !== 'object' || value === null || !('enabled' in value)) throw new Error('Invalid map configuration');
  if (value.enabled === false) return null;
  if (value.enabled !== true || !('provider' in value) || value.provider !== 'google'
    || !('browserApiKey' in value) || typeof value.browserApiKey !== 'string' || !/^[A-Za-z0-9_-]{20,200}$/.test(value.browserApiKey)
    || !('mapId' in value) || typeof value.mapId !== 'string' || !/^[a-f0-9]{16,32}$/i.test(value.mapId)
    || !('language' in value) || value.language !== 'sk' || !('region' in value) || value.region !== 'SK') {
    throw new Error('Invalid Google Maps configuration');
  }
  return { enabled: true, provider: 'google', browserApiKey: value.browserApiKey, mapId: value.mapId, language: 'sk', region: 'SK' };
}

export async function loadMapConfig(signal: AbortSignal) {
  const response = await fetch('/map-config.json', { signal, credentials: 'omit', cache: 'no-store' });
  if (!response.ok) throw new Error('Map configuration unavailable');
  return configuredMap(await response.json());
}
