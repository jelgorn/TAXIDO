import { ApiError } from "../../lib/api/client.ts";
import { uuid, instant } from "../../lib/api/bookings.ts";
export const RECOVERY_KEY = "taxido.booking-recovery.v1", RETENTION_MS = 24 * 60 * 60 * 1000;
export type TerminalIntent = "BOOKING_CREATED" | "REJECTED" | "EXPIRED";
export type RecoveryRecord = { accountId: string; customerId: string; quoteId: string; idempotencyKey: string; paymentMethod: "CASH" | "CARD"; createdAt: string; state: "pending" | "known"; digest: string; bookingId?: string; intentId?: string; reconcileKey?: string; retryAfterUntil?: number; terminalIntent?: TerminalIntent; readAttempt?: string; checkoutResolved?: true; failureReason?: "INCOMPLETE" | "EXPIRED" };
type Expired = { accountId: string; state: "expired" };
type StoragePort = Pick<Storage,"getItem" | "setItem">;
const blocked = () => new ApiError(0,"BOOKING_RECOVERY_BLOCKED");
/** Four account slots per tab; unresolved records are never evicted to admit a new create. */
export class BookingRecovery {
  private storage: () => StoragePort;
  private now: () => number;
  constructor(storage: () => StoragePort = () => sessionStorage, now = Date.now) { this.storage = storage; this.now = now; }
  private write(records: (RecoveryRecord | Expired)[]) {
    const text = JSON.stringify({ version: 1, records });
    try { this.storage().setItem(RECOVERY_KEY,text); if (this.storage().getItem(RECOVERY_KEY) !== text) throw blocked(); }
    catch { throw blocked(); }
  }
  private read(): (RecoveryRecord | Expired)[] {
    let raw: string | null;
    try { raw = this.storage().getItem(RECOVERY_KEY); }
    catch { throw blocked(); }
    if (raw === null) return [];
    let records: (RecoveryRecord | Expired)[];
    let changed = false;
    try {
      if (raw.length > 8192) throw blocked();
      const d = JSON.parse(raw);
      if (!d || d.version !== 1 || Object.keys(d).sort().join() !== "records,version" || !Array.isArray(d.records) || d.records.length > 4) throw blocked();
      records = d.records.map((r: RecoveryRecord | Expired) => {
        if (!r || !uuid(r.accountId)) throw blocked();
        if (r.state === "expired") { if (Object.keys(r).sort().join() !== "accountId,state") throw blocked(); return r; }
        if (Object.keys(r).some(k => !["accountId","customerId","quoteId","idempotencyKey","paymentMethod","createdAt","state","digest","bookingId","intentId","reconcileKey","retryAfterUntil","terminalIntent","readAttempt","checkoutResolved","failureReason"].includes(k))
          || !uuid(r.customerId) || !uuid(r.quoteId) || !uuid(r.idempotencyKey) || !["CASH","CARD"].includes(r.paymentMethod) || !instant(r.createdAt)
          || Date.parse(r.createdAt) > this.now() + 5000 || !["pending","known"].includes(r.state) || !/^[0-9a-f]{64}$/.test(r.digest)
          || (r.intentId !== undefined && (r.paymentMethod !== "CARD" || !uuid(r.intentId))) || (r.reconcileKey !== undefined && (!r.intentId || !uuid(r.reconcileKey)))
          || (r.retryAfterUntil !== undefined && (!r.intentId || !Number.isSafeInteger(r.retryAfterUntil) || r.retryAfterUntil <= 0))
          || (r.readAttempt !== undefined && (!r.intentId || !uuid(r.readAttempt)))
          || (r.checkoutResolved !== undefined && (r.checkoutResolved !== true || !["REJECTED","EXPIRED"].includes(r.terminalIntent!)))
          || (r.failureReason !== undefined && (!["INCOMPLETE","EXPIRED"].includes(r.failureReason) || !r.checkoutResolved || r.terminalIntent !== "REJECTED"))
          || (r.terminalIntent !== undefined && (!r.intentId || !["BOOKING_CREATED","REJECTED","EXPIRED"].includes(r.terminalIntent)
            || (r.terminalIntent === "BOOKING_CREATED") !== (r.state === "known")))
          || (r.state === "known" ? !uuid(r.bookingId) : r.bookingId !== undefined)) throw blocked();
        if (this.now() - Date.parse(r.createdAt) > RETENTION_MS) { changed = true; return { accountId: r.accountId, state: "expired" as const }; }
        return r;
      });
      if (new Set(records.map(r => r.accountId)).size !== records.length) throw blocked();
    } catch {
      // Keep a non-personal tombstone: corrupt/expired storage never means "no booking" after reload.
      try { this.storage().setItem(RECOVERY_KEY,JSON.stringify({ version: 1, blocked: true })); } catch {}
      throw blocked();
    }
    if (changed) this.write(records);
    return records;
  }
  load(accountId: string) {
    if (!uuid(accountId)) throw blocked();
    return this.read().find(r => r.accountId === accountId) ?? null;
  }
  save(record: RecoveryRecord) {
    record = { ...record };
    delete record.readAttempt;
    const records = this.read(); const existing = records.find(r => r.accountId === record.accountId);
    if (existing && (existing.state === "expired" || existing.idempotencyKey !== record.idempotencyKey || existing.quoteId !== record.quoteId
      || existing.intentId !== record.intentId || existing.paymentMethod !== record.paymentMethod || existing.customerId !== record.customerId || existing.digest !== record.digest || existing.createdAt !== record.createdAt)) throw blocked();
    if (!existing && records.length >= 4) throw blocked();
    if (existing) {
      if (existing.bookingId && record.bookingId && existing.bookingId !== record.bookingId
        || existing.terminalIntent && record.terminalIntent && existing.terminalIntent !== record.terminalIntent) throw blocked();
      if (existing.state === "known") record = { ...record, state: "known", bookingId: existing.bookingId };
      if (existing.terminalIntent) record = { ...record, terminalIntent: existing.terminalIntent };
      if (existing.checkoutResolved) record = { ...record, checkoutResolved: true };
      if (existing.failureReason) record = { ...record, failureReason: existing.failureReason };
      if ((existing.retryAfterUntil ?? 0) > (record.retryAfterUntil ?? 0)) record = { ...record, retryAfterUntil: existing.retryAfterUntil };
      if (existing.readAttempt) record = { ...record, readAttempt: existing.readAttempt };
    }
    this.write([...records.filter(r => r.accountId !== record.accountId),record]);
    return record;
  }
  beginRead(record: RecoveryRecord) {
    const records=this.read(), saved=records.find(r=>r.accountId===record.accountId);
    if (!saved || saved.state==="expired" || saved.idempotencyKey!==record.idempotencyKey || saved.intentId!==record.intentId || !saved.intentId) throw blocked();
    if (saved.readAttempt) throw new ApiError(0,"BOOKING_RECOVERY_PAUSED");
    if (this.now() < (saved.retryAfterUntil ?? 0)) throw new ApiError(429,"BOOKING_RECOVERY_COOLDOWN");
    const next={ ...saved, readAttempt:crypto.randomUUID() };
    this.write(records.map(r=>r===saved?next:r));
    return next;
  }
  completeRead(record: RecoveryRecord, retryAfterMs?: number) {
    const records=this.read(), saved=records.find(r=>r.accountId===record.accountId);
    if (!saved || saved.state==="expired" || saved.idempotencyKey!==record.idempotencyKey
      || !record.readAttempt || saved.readAttempt!==record.readAttempt) return;
    const next={ ...saved };
    delete next.readAttempt;
    if (retryAfterMs !== undefined) {
      const deadline=Math.min(Number.MAX_SAFE_INTEGER,Math.ceil(this.now()+retryAfterMs));
      next.retryAfterUntil=Math.max(saved.retryAfterUntil ?? 0,deadline);
    }
    this.write(records.map(r=>r===saved?next:r));
  }
  finish(record: RecoveryRecord) {
    const records=this.read(), existing=records.find(r=>r.accountId===record.accountId);
    if (!existing || existing.state==="expired" || existing.idempotencyKey!==record.idempotencyKey) throw blocked();
    this.write(records.filter(r=>r.accountId!==record.accountId));
  }
}
