import { coordinatePoint } from "./draft.ts";
export function devicePoint(coords: Pick<GeolocationCoordinates, "latitude" | "longitude" | "accuracy">) {
  if (!Number.isFinite(coords.accuracy) || coords.accuracy < 0 || coords.accuracy > 100) return null;
  return coordinatePoint(coords.latitude, coords.longitude);
}
export function gpsMessage(code: number) {
  return code === 1 ? "Prístup k polohe ste nepovolili. Vyberte adresu alebo bod na dostupnej mape." : code === 3 ? "Zistenie polohy trvalo príliš dlho. Skúste to znova alebo použite mapu." : "Poloha zariadenia nie je dostupná. Vyberte adresu alebo bod na dostupnej mape.";
}
