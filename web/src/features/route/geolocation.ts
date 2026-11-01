import { coordinatePoint } from "./draft.ts";
export function devicePoint(coords: Pick<GeolocationCoordinates, "latitude" | "longitude" | "accuracy">) {
  if (!Number.isFinite(coords.accuracy) || coords.accuracy < 0 || coords.accuracy > 100) return null;
  return coordinatePoint(coords.latitude, coords.longitude);
}
export function gpsMessage(code: number) {
  return code === 1 ? "Prístup k polohe ste nepovolili. Zadajte súradnice alebo vyberte adresu." : code === 3 ? "Zistenie polohy trvalo príliš dlho. Skúste to znova alebo zadajte súradnice." : "Poloha zariadenia nie je dostupná. Zadajte súradnice alebo vyberte adresu.";
}
