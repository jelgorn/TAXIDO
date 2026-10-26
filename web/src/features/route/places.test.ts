import { expect, it, vi } from 'vitest';
import { placeLocation, validPlaceId } from './places';

function places(location: unknown) {
  const fetchFields = vi.fn().mockResolvedValue({ place: { location } });
  const Place = vi.fn(class { fetchFields = fetchFields; });
  return { library: { Place } as unknown as google.maps.PlacesLibrary, Place, fetchFields };
}
it.each([undefined, null, '', ' ', 'place id', 'id\n'])('rejects an invalid ID before calling Google: %j', async id => {
  const { library, Place } = places(null);
  expect(validPlaceId(id)).toBe(false);
  await expect(placeLocation(library, id)).rejects.toThrow(); expect(Place).not.toHaveBeenCalled();
});
it('accepts opaque IDs and requests only location, never address/name/viewport', async () => {
  const { library, Place, fetchFields } = places({ lat: () => 48.123456789, lng: () => 17.1 });
  expect(await placeLocation(library, 'opaque-google-id')).toEqual({ latitude: 48.123456789, longitude: 17.1 });
  expect(Place).toHaveBeenCalledWith({ id: 'opaque-google-id' }); expect(fetchFields).toHaveBeenCalledWith({ fields: ['location'] });
});
it.each([null, undefined, { lat: () => NaN, lng: () => 17 }, { lat: () => 91, lng: () => 17 }, { lat: () => 48, lng: () => Infinity }, { lat: () => 48, lng: () => -181 }])('rejects missing or invalid location: %j', async location => {
  await expect(placeLocation(places(location).library, 'valid-id')).rejects.toThrow();
});
it('propagates authorization/quota/network rejections', async () => {
  const { library, fetchFields } = places(null); fetchFields.mockRejectedValue(new Error('REQUEST_DENIED'));
  await expect(placeLocation(library, 'valid-id')).rejects.toThrow('REQUEST_DENIED');
});
