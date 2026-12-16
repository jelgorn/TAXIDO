import { coordinatePoint } from "./draft.ts";
export function devicePoint(coords: Pick<GeolocationCoordinates, "latitude" | "longitude" | "accuracy">) {
  if (!Number.isFinite(coords.accuracy) || coords.accuracy < 0 || coords.accuracy > 100) return null;
  return coordinatePoint(coords.latitude, coords.longitude);
}
export function gpsMessage(code: number, mapAvailable = false) {
  const reason = code === 1 ? "Prístup k polohe ste nepovolili." : code === 3 ? "Zistenie polohy trvalo príliš dlho." : "Poloha zariadenia nie je dostupná.";
  if (mapAvailable) return reason + " Skúste to znova alebo vyberte bod na mape.";
  return reason + (code === 1 ? " Povoľte polohu v nastaveniach prehliadača." : " Skúste znova zistiť polohu.");
}
