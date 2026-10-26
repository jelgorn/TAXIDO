import type { AuthSession } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { bookingMessage, createBooking, uuid } from './api';

export const recoveryKey = 'taxido-pending-booking-v1';
export type PendingBooking = { accountId: string; quoteId: string; key: string; createdAt: string; bookingId?: string };
type State = { pending: PendingBooking | null; sending: boolean; message: string };
export function parsePending(value: string | null): PendingBooking | null {
  try {
    const p = JSON.parse(value ?? 'null');
    return p && Object.keys(p).every(key => ['accountId', 'quoteId', 'key', 'createdAt', 'bookingId'].includes(key))
      && uuid(p.accountId) && uuid(p.quoteId) && uuid(p.key) && typeof p.createdAt === 'string' && Number.isFinite(Date.parse(p.createdAt))
      && (p.bookingId === undefined || uuid(p.bookingId)) ? p as PendingBooking : null;
  } catch { return null; }
}

// A single technical command receipt, not a booking cache or business state machine.
export class BookingRecovery {
  private state: State = { pending: null, sending: false, message: '' };
  private listeners = new Set<() => void>();
  private controller?: AbortController;
  private sequence = 0;
  private uncertain = false;
  constructor(private session: AuthSession, private storage: Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>) {}
  getSnapshot = () => this.state;
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private publish(patch: Partial<State>) { this.state = { ...this.state, ...patch }; this.listeners.forEach(fn => fn()); }
  private remove() { try { this.storage.removeItem(recoveryKey); } catch { /* In-memory state still clears. */ } }
  connect() {
    const sync = () => {
      const auth = this.session.getSnapshot();
      if (auth.status !== 'authenticated') {
        this.pause();
        if (auth.status === 'anonymous' || auth.status === 'logging-out' || auth.logoutPending) { this.remove(); this.publish({ pending: null, message: '' }); }
        return;
      }
      let saved: PendingBooking | null = null;
      try { saved = parsePending(this.storage.getItem(recoveryKey)); } catch { /* Create will require working storage. */ }
      if (saved && saved.accountId === auth.identity?.accountId && auth.identity.roles.includes('CUSTOMER')) {
        if (!this.state.pending) { this.uncertain = true; this.publish({ pending: saved, message: 'Výsledok objednávky sa nepodarilo potvrdiť.' }); }
      } else if (saved || this.state.pending) { this.remove(); this.publish({ pending: null, message: '' }); }
    };
    const disconnect = this.session.subscribe(sync); sync();
    return () => { disconnect(); this.pause(); };
  }
  pause = () => {
    if (!this.state.sending) return;
    ++this.sequence; this.controller?.abort();
    this.uncertain = true;
    this.publish({ sending: false, message: 'Výsledok objednávky sa nepodarilo potvrdiť.' });
  };
  start = (quoteId: string) => {
    const auth = this.session.getSnapshot();
    if (this.state.pending || this.state.sending || !uuid(quoteId) || auth.status !== 'authenticated' || !auth.identity?.roles.includes('CUSTOMER')) return;
    const pending: PendingBooking = { accountId: auth.identity.accountId, quoteId, key: crypto.randomUUID(), createdAt: new Date().toISOString() };
    try { this.storage.setItem(recoveryKey, JSON.stringify(pending)); }
    catch { this.publish({ message: 'Objednávku sme neodoslali: pre obnovu výsledku povoľte úložisko tejto karty.' }); return; }
    this.uncertain = false; this.publish({ pending, message: '' }); void this.recover();
  };
  recover = async () => {
    const pending = this.state.pending, auth = this.session.getSnapshot();
    if (!pending || pending.bookingId || this.state.sending || auth.status !== 'authenticated' || auth.identity?.accountId !== pending.accountId || !auth.identity.roles.includes('CUSTOMER')) return;
    this.publish({ sending: true, message: '' }); // Synchronous guard before the first await.
    const sequence = ++this.sequence, controller = new AbortController(); this.controller = controller;
    const current = () => sequence === this.sequence && this.session.getSnapshot().generation === auth.generation
      && this.session.getSnapshot().identity?.accountId === pending.accountId && this.session.getSnapshot().status === 'authenticated';
    try {
      const bookingId = await createBooking(this.session, pending.quoteId, pending.key, controller.signal);
      if (!current()) return;
      const received = { ...pending, bookingId };
      try { this.storage.setItem(recoveryKey, JSON.stringify(received)); } catch { /* Original key remains sufficient for a reload replay. */ }
      this.publish({ pending: received, sending: false, message: '' });
    } catch (error) {
      if (!current()) return;
      // A later rejection (e.g. CSRF) cannot disprove an earlier committed attempt.
      const definitive = !this.uncertain && error instanceof ApiError && [400, 403, 404, 409, 415, 422].includes(error.status) && error.code !== 'IDEMPOTENCY_CONFLICT';
      if (definitive) this.remove();
      else this.uncertain = true;
      this.publish({ pending: definitive ? null : pending, sending: false,
        message: definitive ? bookingMessage(error) : `Výsledok objednávky sa nepodarilo potvrdiť. ${error instanceof ApiError ? bookingMessage(error) : 'Požiadavku sme automaticky nezopakovali.'}` });
    }
  };
  reconciled = (bookingId: string, quoteId: string) => {
    const p = this.state.pending;
    if (p?.quoteId === quoteId && (!p.bookingId || p.bookingId === bookingId)) { this.remove(); this.publish({ pending: null, message: '' }); }
  };
}
