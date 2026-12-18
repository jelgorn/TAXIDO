export type MapConfig = { enabled: true; provider: "google"; browserApiKey: string; mapId: string; language: "sk"; region: "SK"; temporaryPlaces?: true };
export function configuredMap(value: unknown): MapConfig | null {
  if (!value || typeof value !== "object" || !("enabled" in value)) throw new Error("Invalid map configuration");
  if (value.enabled === false) return null;
  const d = value as Record<string, unknown>;
  if (d.enabled !== true || d.provider !== "google" || typeof d.browserApiKey !== "string" || !/^[A-Za-z0-9_-]{20,200}$/.test(d.browserApiKey) ||
    typeof d.mapId !== "string" || !/^[a-f0-9]{16,32}$/i.test(d.mapId) || d.language !== "sk" || d.region !== "SK") throw new Error("Invalid Google Maps configuration");
  return { enabled: true, provider: "google", browserApiKey: d.browserApiKey, mapId: d.mapId, language: "sk", region: "SK" };
}
export async function loadMapConfig(signal: AbortSignal): Promise<MapConfig | null> {
  const response = await fetch("/map-config.json", { signal, credentials: "omit", cache: "no-store" });
  if (!response.ok) throw new Error("Map configuration unavailable");
  const data = await response.json();
  const config = configuredMap(data);
  return config && data.temporaryPlaces === true ? { ...config, temporaryPlaces: true } : config;
}
