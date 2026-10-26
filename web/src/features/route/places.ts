import { pointInput, type RoutePoint } from './draft';

// Place IDs are opaque: Google does not guarantee a fixed prefix or length.
export function validPlaceId(id: unknown): id is string {
  return typeof id === 'string' && id.length > 0 && !/\s/.test(id);
}

export async function placeLocation(library: google.maps.PlacesLibrary, id: unknown): Promise<RoutePoint> {
  if (!validPlaceId(id)) throw new Error('Invalid place ID');
  const { place } = await new library.Place({ id }).fetchFields({ fields: ['location'] });
  const location = place.location;
  if (!location) throw new Error('Place has no location');
  const point = { latitude: location.lat(), longitude: location.lng() };
  if (!pointInput(point)) throw new Error('Invalid place location');
  return point;
}
