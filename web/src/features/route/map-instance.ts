import type { MapConfig } from "./map-config";

type Kept = { map: google.maps.Map; element: HTMLDivElement; mapId: string };
/** Google bills every `new Map()`. One idle map is kept in the tab and moved to the next screen that needs one. */
let idle: Kept | null = null;
const defaults: google.maps.MapOptions = { keyboardShortcuts: true, gestureHandling: "cooperative", mapTypeControl: true,
  streetViewControl: false, fullscreenControl: true, zoomControl: true, clickableIcons: true };

export function takeMap(maps: google.maps.MapsLibrary, config: MapConfig, container: HTMLElement, options: google.maps.MapOptions) {
  const kept = idle?.mapId === config.mapId ? idle : null;
  idle = null;
  if (kept) {
    container.replaceChildren(kept.element);
    kept.map.setOptions({ ...defaults, ...options });
    return { ...kept, reused: true };
  }
  const element = document.createElement("div");
  element.className = "google-map-host";
  container.replaceChildren(element);
  return { map: new maps.Map(element, { ...defaults, ...options, mapId: config.mapId }), element, mapId: config.mapId, reused: false };
}
/** Only a working map without the caller's listeners, markers and lines may be given back. */
export function keepMap({ map, element, mapId }: Kept) {
  element.remove();
  idle ??= { map, element, mapId };
}
export function discardIdleMap() { idle = null; }
