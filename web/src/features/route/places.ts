import { coordinatePoint } from "./draft.ts";
export async function placeLocation(library: google.maps.PlacesLibrary, id: unknown) {
  if (typeof id !== "string" || !id.length || /\s/.test(id)) throw new Error("Invalid place ID");
  const { place } = await new library.Place({ id }).fetchFields({ fields: ["location"] });
  const location = place.location;
  if (!location) throw new Error("Missing place location");
  const point = coordinatePoint(location.lat(), location.lng());
  if (!point) throw new Error("Invalid place location");
  return point;
}
