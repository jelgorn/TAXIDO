import { feedback } from "../../lib/feedback.ts";
import { coordinatePoint } from "./draft.ts";
export function devicePoint(coords: Pick<GeolocationCoordinates, "latitude" | "longitude" | "accuracy">) {
  if (!Number.isFinite(coords.accuracy) || coords.accuracy < 0 || coords.accuracy > 100) return null;
  return coordinatePoint(coords.latitude, coords.longitude);
}
export function gpsMessage(code: number) {
  return code === 1 ? feedback.gpsDenied : code === 3 ? feedback.gpsTimeout : feedback.gpsUnavailable;
}
