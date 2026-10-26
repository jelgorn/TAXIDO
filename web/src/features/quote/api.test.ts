import { expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { kilometres, money, parseQuote, quoteMessage, requestQuote, travelMinutes } from './api';
import type { QuoteRequest } from '../route/draft';

const account = '10000000-0000-4000-8000-000000000001';
const body: QuoteRequest = { serviceType: 'TAXI', vehicleCategory: 'ECONOMY', pickup: { latitude: 48.1, longitude: 17.1 }, dropoff: { latitude: 48.4, longitude: 17.4 }, stops: [] };
function response() {
  return { quoteId: '20000000-0000-4000-8000-000000000002', ownerAccountId: account,
    route: { request: { pickup: body.pickup, dropoff: body.dropoff, stops: [] }, distanceMeters: 5000, durationSeconds: 600 },
    tariff: { serviceType: 'TAXI', vehicleCategory: 'ECONOMY', currency: 'EUR' }, currency: 'EUR',
    breakdown: { grossTotal: 6.15, netTotal: 5, vatTotal: 1.15, vatPercent: 23 }, createdAt: '2026-10-26T10:00:00Z', expiresAt: '2026-10-26T10:05:00Z' };
}
it('reads only actual PriceQuote wire fields and binds the quote to owner, points and category', () => {
  expect(parseQuote(response(), body, account)).toMatchObject({ grossTotal: 6.15, netTotal: 5, vatTotal: 1.15, distanceMeters: 5000, durationSeconds: 600, vehicleCategory: 'ECONOMY' });
});
it.each(['owner', 'point', 'stops', 'category', 'currency', 'price', 'metrics', 'expiry', 'id'])('rejects an invalid quote %s', mode => {
  const value = response();
  if (mode === 'owner') value.ownerAccountId = 'another-account';
  if (mode === 'point') value.route.request.pickup = { latitude: 49, longitude: 17 };
  if (mode === 'stops') (value.route.request.stops as unknown[]) = [body.pickup];
  if (mode === 'category') value.tariff.vehicleCategory = 'XX7';
  if (mode === 'currency') value.currency = 'USD';
  if (mode === 'price') value.breakdown.grossTotal = NaN;
  if (mode === 'metrics') value.route.durationSeconds = 0;
  if (mode === 'expiry') value.expiresAt = value.createdAt;
  if (mode === 'id') value.quoteId = 'not-a-uuid';
  expect(() => parseQuote(value, body, account)).toThrow();
});
it('uses AuthSession for a single POST and an explicit GET with the exact route body', async () => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request').mockResolvedValue(response());
  const quote = await requestQuote(session, body, account, new AbortController().signal);
  expect(request).toHaveBeenCalledExactlyOnceWith('/quotes', expect.objectContaining({ method: 'POST', body, expectedStatus: 201 }));
  await requestQuote(session, body, account, new AbortController().signal, quote.quoteId);
  expect(request).toHaveBeenLastCalledWith(`/quotes/${quote.quoteId}`, expect.objectContaining({ expectedStatus: 200 }));
});
it.each([new ApiError(401, 'UNAUTHENTICATED', 'safe'), new Error('network timeout')])('never repeats a failed POST', async failure => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request').mockRejectedValue(failure);
  await expect(requestQuote(session, body, account, new AbortController().signal)).rejects.toThrow(); expect(request).toHaveBeenCalledTimes(1);
});
it('formats server amounts and converts units only for display', () => {
  expect(money(6.15, 'EUR').replace(/\s/g, ' ')).toBe('6,15 €');
  expect(kilometres(5123)).toBe('5,12 km'); expect(travelMinutes(630)).toBe('10,5 min');
});
it.each(['INVALID_REQUEST','ROUTE_NOT_FOUND','ROUTING_OUTSIDE_COVERAGE','ROUTING_UNAVAILABLE','ROUTING_TIMEOUT','ROUTING_UPSTREAM_LIMITED','ROUTING_RATE_LIMITED','ROUTING_INVALID','TARIFF_UNAVAILABLE','QUOTE_EXPIRED'])('maps the actual error code %s without showing upstream details', code => {
  const message = quoteMessage(new ApiError(503, code, 'RAW_PROVIDER_SECRET'));
  expect(message).not.toContain('RAW_PROVIDER_SECRET'); expect(message.length).toBeGreaterThan(10);
});
