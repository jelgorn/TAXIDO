import { expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { bookingMessage, cancelBooking, createBooking, parseBooking, readBooking, terminal } from './api';
import { bookingSnapshot } from '../../../e2e/helpers/bookings';

it('validates the actual snapshot without requiring omitted lifecycle timestamps', () => {
  const view = bookingSnapshot(); expect(parseBooking(view)).toEqual(view);
  expect(parseBooking({ ...view, completedAt: null, status: 'COMPLETED' }).status).toBe('COMPLETED');
  expect(parseBooking({ ...view, status: 'WAITING_PAYMENT' }).status).toBe('WAITING_PAYMENT');
});
it.each(['id', 'contact', 'price', 'currency', 'category', 'stop', 'order', 'timestamp', 'payment'])('rejects corrupt %s', field => {
  const b = bookingSnapshot();
  if (field === 'id') b.bookingId = 'bad';
  if (field === 'contact') b.contact.name = '';
  if (field === 'price') b.price.grossTotal = NaN;
  if (field === 'currency') Object.assign(b.price, { currency: 'USD' });
  if (field === 'category') Object.assign(b.price, { vehicleCategory: 'ALIEN' });
  if (field === 'stop') b.stops[0].latitude = 91;
  if (field === 'order') b.stops[0].position = 1;
  if (field === 'timestamp') b.arrivedAt = 'tomorrow';
  if (field === 'payment') Object.assign(b, { paymentMethod: 'CARD' });
  expect(() => parseBooking(b)).toThrow();
});
it('sends only quoteId/CASH, one key header, no cancel body, and verifies the GET id', async () => {
  const session = new AuthSession(), b = bookingSnapshot(), request = vi.spyOn(session, 'request').mockResolvedValue(b), signal = new AbortController().signal;
  expect(await createBooking(session, b.quoteId, 'test-key', signal)).toBe(b.bookingId);
  expect(request).toHaveBeenCalledExactlyOnceWith('/bookings', expect.objectContaining({ method: 'POST', body: { quoteId: b.quoteId, paymentMethod: 'CASH' }, headers: { 'Idempotency-Key': 'test-key' }, expectedStatus: 201 }));
  await readBooking(session, b.bookingId, signal); await cancelBooking(session, b.bookingId, signal);
  expect(request.mock.calls[2][1]).not.toHaveProperty('body');
  await expect(readBooking(session, 'another-id', signal)).rejects.toThrow();
  await expect(createBooking(session, crypto.randomUUID(), 'test-key', signal)).rejects.toThrow();
});
it.each(['QUOTE_EXPIRED', 'QUOTE_ALREADY_USED', 'QUOTE_NOT_FOUND', 'IDEMPOTENCY_CONFLICT', 'INVALID_IDEMPOTENCY_KEY', 'BOOKING_STATE_CONFLICT', 'BOOKING_CONFLICT', 'CUSTOMER_NOT_FOUND', 'INVALID_CUSTOMER_PROFILE', 'BOOKINGS_UNAVAILABLE', 'BOOKING_NOT_FOUND', 'CSRF_INVALID', 'OTHER'])('maps %s without leaking server messages', code => {
  expect(bookingMessage(new ApiError(409, code, 'SECRET'))).not.toContain('SECRET');
});
it('recognizes only server terminal statuses', () => {
  for (const s of ['COMPLETED', 'CANCELLED', 'EXPIRED', 'ABORTED']) expect(terminal(s)).toBe(true);
  for (const s of ['SEARCHING', 'ASSIGNED', 'ARRIVED', 'IN_PROGRESS', 'WAITING_PAYMENT']) expect(terminal(s)).toBe(false);
});
