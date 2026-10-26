import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { ApiError, TransportError } from '../../shared/api/http';
import { OfferConfirmation } from './OfferConfirmation';
import { AbortConfirmation } from './AbortConfirmation';
import type { RecoveryView } from './api';

const session = new AuthSession(), accountId = '90000000-0000-4000-8000-000000000009';
vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ session, identity: { accountId } }) }));
const bookingId = '10000000-0000-4000-8000-000000000001', driverId = '20000000-0000-4000-8000-000000000002', other = '30000000-0000-4000-8000-000000000003', at = '2026-10-26T10:00:00Z';
const pair = { bookingId, driverId }, offer = { ...pair, offerId: other, vehicleId: other, status: 'OFFERED', effectiveStatus: 'OFFERED', actionable: true, createdAt: at, expiresAt: at, unavailabilityReason: null, created: true };
const detail: RecoveryView = { bookingId, driverId, vehicleId: other, status: 'ASSIGNED', createdAt: at, arrivedAt: null, startedAt: null, capacityReserved: true };
const receipt = { bookingId, previousStatus: 'ASSIGNED', status: 'ABORTED', abortedAt: at, capacityReleased: true, decisionId: other };
beforeEach(() => { sessionStorage.clear(); vi.restoreAllMocks(); });
const handlers = () => ({ onCancel: vi.fn(), onDenied: vi.fn(), onChanged: vi.fn(), onLocked: vi.fn(), onBusy: vi.fn() });
const deferred = <T,>() => { let resolve!: (value: T) => void; const promise = new Promise<T>(done => { resolve = done; }); return { promise, resolve }; };
it('requires explicit confirmation, synchronously blocks double submit and binds the receipt to the original pair', async () => {
  const pending = deferred<typeof offer>(), request = vi.spyOn(session, 'request').mockImplementation(async (_path, options) => { options?.onStatus?.(201); return pending.promise; });
  const props = handlers(), { rerender } = render(<OfferConfirmation intent={pair} {...props} />); expect(request).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: 'Odoslať ponuku' })); fireEvent.click(screen.getByRole('button', { name: 'Overiť opakovaním' })); expect(request).toHaveBeenCalledOnce();
  rerender(<OfferConfirmation intent={{ bookingId: other, driverId: other }} {...props} />);
  await act(async () => pending.resolve(offer)); expect(await screen.findByRole('heading', { name: 'Nová ponuka vytvorená (201)' })).toBeInTheDocument();
  expect(request.mock.calls[0][1]?.body).toEqual(pair); expect(screen.getByRole('status')).toHaveTextContent(bookingId); expect(sessionStorage.length).toBe(0);
});
it('restores unknown offer after remount without POST and manually retries exactly the original pair', async () => {
  const request = vi.spyOn(session, 'request').mockRejectedValue(new TransportError('network', 'Network failure')), props = handlers();
  const first = render(<OfferConfirmation intent={pair} {...props} />); fireEvent.click(screen.getByRole('button', { name: 'Odoslať ponuku' }));
  await screen.findByText('Výsledok odoslania ponuky sa nepodarilo potvrdiť.'); first.unmount();
  render(<OfferConfirmation intent={null} {...props} />); expect(request).toHaveBeenCalledOnce(); expect(screen.getByRole('region', { name: 'Nepotvrdená ponuka' })).toHaveTextContent(driverId);
  request.mockImplementation(async (_path, options) => { options?.onStatus?.(200); return { ...offer, created: false }; }); fireEvent.click(screen.getByRole('button', { name: 'Overiť opakovaním' }));
  await screen.findByRole('heading', { name: 'Existujúca ponuka overená (200 replay)' }); expect(request.mock.calls[1][1]?.body).toEqual(pair); expect(sessionStorage.length).toBe(0);
});
it('retains an offer intent on malformed successful response and never reports assigned', async () => {
  vi.spyOn(session, 'request').mockImplementation(async (_path, options) => { options?.onStatus?.(201); return { ...offer, driverId: other }; });
  render(<OfferConfirmation intent={pair} {...handlers()} />); fireEvent.click(screen.getByRole('button', { name: 'Odoslať ponuku' }));
  await screen.findByText('Výsledok odoslania ponuky sa nepodarilo potvrdiť.'); expect(screen.queryByRole('heading', { name: 'Nová ponuka vytvorená (201)' })).not.toBeInTheDocument(); expect(sessionStorage.length).toBe(1);
});
function confirmAbort() {
  fireEvent.change(screen.getByLabelText('Dôvod ukončenia'), { target: { value: 'OTHER' } }); fireEvent.click(screen.getByRole('button', { name: 'Pripraviť ukončenie jazdy' })); fireEvent.click(screen.getByRole('button', { name: 'Potvrdiť abort' }));
}
it('requires active recovery, reason and confirmation; preserves abort payload and key through response loss/remount', async () => {
  const request = vi.spyOn(session, 'request').mockRejectedValue(new TransportError('network', 'Lost')), props = handlers();
  const first = render(<AbortConfirmation detail={detail} {...props} />); expect(screen.getByRole('button', { name: 'Pripraviť ukončenie jazdy' })).toBeDisabled(); expect(request).not.toHaveBeenCalled(); confirmAbort();
  await screen.findByText('Výsledok abortu sa nepodarilo potvrdiť.'); const original = request.mock.calls[0][1]; first.unmount();
  render(<AbortConfirmation detail={null} {...props} />); expect(request).toHaveBeenCalledOnce(); expect(screen.queryByLabelText('Dôvod ukončenia')).not.toBeInTheDocument();
  request.mockResolvedValue(receipt); fireEvent.click(screen.getByRole('button', { name: 'Overiť abort opakovaním' })); await screen.findByRole('heading', { name: 'Abort potvrdený: ABORTED' });
  expect(request.mock.calls[1][1]?.headers).toEqual(original?.headers); expect(request.mock.calls[1][1]?.body).toEqual({ reasonCode: 'OTHER' }); expect(original?.body).toEqual({ reasonCode: 'OTHER' }); expect(sessionStorage.length).toBe(0);
});
it.each(['IDEMPOTENCY_CONFLICT', 'RECOVERY_STATE_INCONSISTENT'])('persists an abort diagnostic lock on %s', async code => {
  vi.spyOn(session, 'request').mockRejectedValue(new ApiError(409, code, 'secret')); const first = render(<AbortConfirmation detail={detail} {...handlers()} />); confirmAbort();
  await waitFor(() => expect(screen.getByRole('region', { name: 'Nepotvrdený abort' })).toHaveTextContent('zablokované')); first.unmount();
  render(<AbortConfirmation detail={detail} {...handlers()} />); expect(screen.getByRole('region', { name: 'Nepotvrdený abort' })).toHaveTextContent(code); expect(screen.queryByRole('button', { name: 'Overiť abort opakovaním' })).not.toBeInTheDocument(); expect(screen.queryByLabelText('Dôvod ukončenia')).not.toBeInTheDocument();
});
it('fails closed before abort when storage cannot preserve the key', async () => {
  const request = vi.spyOn(session, 'request'); vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('Storage denied'); });
  render(<AbortConfirmation detail={detail} {...handlers()} />); confirmAbort(); await screen.findByRole('alert'); expect(request).not.toHaveBeenCalled();
});
it('aborts outstanding POST on unmount while retaining recovery metadata', async () => {
  const pending = deferred<typeof offer>(), request = vi.spyOn(session, 'request').mockImplementation(async (_path, options) => { options?.onStatus?.(201); return pending.promise; }), props = handlers();
  const rendered = render(<OfferConfirmation intent={pair} {...props} />); fireEvent.click(screen.getByRole('button', { name: 'Odoslať ponuku' })); rendered.unmount();
  expect(request.mock.calls[0][1]?.signal?.aborted).toBe(true); await act(async () => pending.resolve(offer)); expect(props.onChanged).not.toHaveBeenCalled(); expect(sessionStorage.length).toBe(1);
});
