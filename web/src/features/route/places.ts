import { coordinatePoint } from "./draft.ts";
export async function placeLocation(prediction: google.maps.places.PlacePrediction) {
  const { place } = await prediction.toPlace().fetchFields({ fields: ["id", "displayName", "formattedAddress", "location"] });
  if (!place.id || !place.formattedAddress?.trim() || !place.location) throw new Error("Missing place details");
  const point = coordinatePoint(place.location.lat(), place.location.lng());
  if (!point) throw new Error("Invalid place location");
  return { point, name: place.displayName?.trim() || undefined, address: place.formattedAddress.trim(), placeId: place.id };
}
