import { coordinatePoint } from "./draft.ts";

export function placeLocation(expectedId: string, place?: google.maps.places.Place) {
  if (!expectedId || place?.id !== expectedId || !place.location) return null;
  const point = coordinatePoint(place.location.lat(), place.location.lng());
  return point ? { point, placeId: expectedId } : null;
}
