import { expect, it } from 'vitest';
import { coordinateError, newDraft, pointInput, routeEntries, toQuoteRequest, updateDraft, validateDraft, vehicleCategories, type PointId, type RouteDraft } from './draft';

function complete(): RouteDraft {
  let draft = updateDraft(newDraft(), { type: 'point', id: 'pickup', point: { latitude: 48.1, longitude: 17.1 } });
  draft = updateDraft(draft, { type: 'point', id: 'dropoff', point: { latitude: 49.2, longitude: 20.2 } });
  return draft;
}

it('starts empty and requires both pickup and dropoff without fabricating a quote', () => {
  expect(toQuoteRequest(newDraft())).toBeNull();
  expect(validateDraft(newDraft())).toHaveProperty('pickup'); expect(validateDraft(newDraft())).toHaveProperty('dropoff');
  expect(complete().quoteId).toBeNull();
});

it.each(Array.from({ length: 9 }, (_, index) => index))('preserves exactly %i ordered stops in the future request', count => {
  let draft = complete();
  for (let index = 0; index < count; index++) {
    const id: PointId = `stop-${index}`;
    draft = updateDraft(draft, { type: 'add', id });
    draft = updateDraft(draft, { type: 'point', id, point: { latitude: 48.2 + index / 100, longitude: 18 } });
  }
  const request = toQuoteRequest(draft)!;
  expect(request.serviceType).toBe('TAXI'); expect(request.vehicleCategory).toBe('ECONOMY');
  expect(request.stops).toHaveLength(count);
  expect(request.stops.map(point => point.latitude)).toEqual(Array.from({ length: count }, (_, index) => Number((48.2 + index / 100).toFixed(7))));
  expect(Object.keys(request)).toEqual(['serviceType', 'vehicleCategory', 'pickup', 'dropoff', 'stops']);
  expect(JSON.stringify(request)).not.toMatch(/quoteId|stop-|accountId|price/);
});

it('rejects a ninth stop and malformed oversized drafts', () => {
  let draft = complete();
  for (let index = 0; index < 8; index++) draft = updateDraft(draft, { type: 'add', id: `stop-${index}` });
  expect(updateDraft(draft, { type: 'add', id: 'stop-nine' })).toBe(draft);
  expect(toQuoteRequest({ ...draft, stops: [...draft.stops, { id: 'stop-nine', point: draft.pickup }] })).toBeNull();
});

it('adds/removes/reorders stable stop IDs and updates the same authoritative coordinates', () => {
  let draft = complete();
  for (const id of ['stop-one', 'stop-two'] as const) draft = updateDraft(draft, { type: 'add', id });
  draft = updateDraft(draft, { type: 'point', id: 'stop-one', point: { latitude: 48.4, longitude: 18.5 } });
  draft = updateDraft(draft, { type: 'coordinate', id: 'stop-two', axis: 'latitude', value: '48.6' });
  draft = updateDraft(draft, { type: 'coordinate', id: 'stop-two', axis: 'longitude', value: '19.5' });
  draft = updateDraft({ ...draft, quoteId: 'previous-reference' }, { type: 'move', id: 'stop-two', direction: -1 });
  expect(draft.quoteId).toBeNull();
  expect(routeEntries(draft).map(entry => entry.id)).toEqual(['pickup', 'stop-two', 'stop-one', 'dropoff']);
  expect(toQuoteRequest(draft)!.stops).toEqual([{ latitude: 48.6, longitude: 19.5 }, { latitude: 48.4, longitude: 18.5 }]);
  expect(updateDraft(draft, { type: 'move', id: 'stop-two', direction: -1 })).toBe(draft);
  draft = updateDraft(draft, { type: 'remove', id: 'stop-two' }); expect(draft.stops.map(stop => stop.id)).toEqual(['stop-one']);
});

it('rejects adjacent numerically identical points including scale and signed zero, but permits non-adjacent repeats', () => {
  let draft = complete();
  draft = { ...draft, dropoff: { latitude: '48.1000000', longitude: '17.1000' } };
  expect(validateDraft(draft).dropoff?.point).toContain('Susedné');
  draft = updateDraft(draft, { type: 'add', id: 'stop-middle' });
  draft = updateDraft(draft, { type: 'point', id: 'stop-middle', point: { latitude: 48.3, longitude: 18 } });
  expect(toQuoteRequest(draft)).not.toBeNull();
  draft = { ...draft, pickup: { latitude: '-0', longitude: '0' }, stops: [{ id: 'stop-middle', point: { latitude: '0', longitude: '-0.0000000' } }] };
  expect(validateDraft(draft)['stop-middle']?.point).toContain('Susedné');
});

it.each(['', 'NaN', 'Infinity', '48,1', '1e-7', '0.12345678', '48.12345670', '90.0000001', '-90.0000001', '91'])('rejects invalid latitude or precision: %s', value => {
  expect(coordinateError(value, 'latitude')).toBeDefined();
});
it.each(['180.0000001', '-181', '181', '0.00000001'])('rejects invalid longitude: %s', value => {
  expect(coordinateError(value, 'longitude')).toBeDefined();
});
it.each(['-90', '90', '0.0000001', ' 48.1234567 ', '-0'])('accepts boundary/7-decimal latitude: %s', value => {
  expect(coordinateError(value, 'latitude')).toBeUndefined();
});
it.each(['-180', '180'])('accepts longitude boundary %s', value => expect(coordinateError(value, 'longitude')).toBeUndefined());

it('rounds map/GPS values to seven decimals and rejects invalid native coordinates', () => {
  expect(pointInput({ latitude: 48.123456789, longitude: 17.987654321 })).toEqual({ latitude: '48.1234568', longitude: '17.9876543' });
  expect(pointInput({ latitude: NaN, longitude: 17 })).toBeNull(); expect(pointInput({ latitude: 91, longitude: 17 })).toBeNull();
});

it.each(Object.keys(vehicleCategories))('maps the exact backend category %s and invalidates a previous quote reference', category => {
  const draft = updateDraft({ ...complete(), quoteId: 'previous-reference' }, { type: 'category', value: category as keyof typeof vehicleCategories });
  expect(toQuoteRequest(draft)!.vehicleCategory).toBe(category); expect(draft.quoteId).toBeNull();
});

it('invalidates the quote on route changes and resets all positions/category/reference', () => {
  const original = { ...complete(), quoteId: 'previous-reference' };
  expect(updateDraft(complete(), { type: 'quote', id: 'server-reference' }).quoteId).toBe('server-reference');
  expect(updateDraft(newDraft(), { type: 'quote', id: 'server-reference' }).quoteId).toBeNull();
  const cleared = updateDraft(original, { type: 'clear', id: 'pickup' });
  expect(cleared.pickup).toEqual({ latitude: '', longitude: '' }); expect(cleared.quoteId).toBeNull(); expect(toQuoteRequest(cleared)).toBeNull();
  expect(updateDraft(original, { type: 'coordinate', id: 'pickup', axis: 'latitude', value: '48.2' }).quoteId).toBeNull();
  expect(updateDraft(original, { type: 'point', id: 'dropoff', point: { latitude: 49, longitude: 20 } }).quoteId).toBeNull();
  const added = updateDraft(original, { type: 'add', id: 'stop-one' }); expect(added.quoteId).toBeNull();
  expect(updateDraft({ ...added, quoteId: 'reference' }, { type: 'remove', id: 'stop-one' }).quoteId).toBeNull();
  expect(updateDraft(original, { type: 'reset' })).toEqual(newDraft());
});
