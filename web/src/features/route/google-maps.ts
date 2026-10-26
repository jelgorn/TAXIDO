import { importLibrary, setOptions } from '@googlemaps/js-api-loader';
import type { MapConfig } from './map-config';

let configured: string | undefined;
export function googleLibrary<T extends keyof google.maps.ImportLibraryMap>(config: MapConfig, name: T) {
  const signature = JSON.stringify(config);
  if (configured && configured !== signature) throw new Error('Google configuration changed; reload the page');
  if (!configured) {
    setOptions({ key: config.browserApiKey, v: 'weekly', language: config.language, region: config.region, mapIds: [config.mapId], authReferrerPolicy: 'origin' });
    configured = signature;
  }
  return importLibrary(name);
}
