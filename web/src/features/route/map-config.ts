import type { StyleSpecification } from 'maplibre-gl';

export function configuredStyle(value: unknown, development: boolean): string | StyleSpecification | null {
  if (typeof value !== 'object' || value === null || !('styleUrl' in value)) throw new Error('Invalid map configuration');
  if (value.styleUrl === null) {
    if (!development) return null;
    return { version: 8, sources: { osm: { type: 'raster', tiles: ['https://tile.openstreetmap.org/{z}/{x}/{y}.png'],
      tileSize: 256, maxzoom: 19, attribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' } },
    layers: [{ id: 'osm', type: 'raster', source: 'osm' }] };
  }
  if (typeof value.styleUrl !== 'string') throw new Error('Invalid map style URL');
  const path = value.styleUrl;
  const url = new URL(path, window.location.origin);
  if (url.username || url.password || url.hash || (!path.startsWith('/') && url.protocol !== 'https:')
    || path.startsWith('//') || path.includes('\\') || /(?:^|\.)openstreetmap\.org$|(?:^|\.)maplibre\.org$|(?:^|\.)maplibre\.com$/i.test(url.hostname)) {
    throw new Error('Use a configured production map provider');
  }
  return url.href;
}

export async function loadMapStyle(signal: AbortSignal) {
  const response = await fetch('/map-config.json', { signal, credentials: 'omit', cache: 'no-store' });
  if (!response.ok) throw new Error('Map configuration unavailable');
  return configuredStyle(await response.json(), import.meta.env.DEV && ['localhost', '127.0.0.1', '[::1]'].includes(window.location.hostname));
}
