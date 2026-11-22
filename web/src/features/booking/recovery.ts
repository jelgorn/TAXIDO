import { ApiError } from "../../lib/api/client.ts";
import { uuid, instant } from "../../lib/api/bookings.ts";
export const RECOVERY_KEY = "taxido.booking-recovery.v1", RETENTION_MS = 24 * 60 * 60 * 1000;
export type RecoveryRecord = { accountId: string; customerId: string; quoteId: string; idempotencyKey: string; paymentMethod: "CASH" | "CARD"; createdAt: string; state: "pending" | "known"; digest: string; bookingId?: string; intentId?: string; reconcileKey?: string };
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
    try {
      const raw = this.storage().getItem(RECOVERY_KEY); if (raw === null) return [];
      if (raw.length > 8192) throw blocked();
      const d = JSON.parse(raw);
      if (!d || d.version !== 1 || Object.keys(d).sort().join() !== "records,version" || !Array.isArray(d.records) || d.records.length > 4) throw blocked();
      let changed = false;
      const records = d.records.map((r: RecoveryRecord | Expired) => {
        if (!r || !uuid(r.accountId)) throw blocked();
        if (r.state === "expired") { if (Object.keys(r).sort().join() !== "accountId,state") throw blocked(); return r; }
        if (Object.keys(r).some(k => !["accountId","customerId","quoteId","idempotencyKey","paymentMethod","createdAt","state","digest","bookingId","intentId","reconcileKey"].includes(k))
          || !uuid(r.customerId) || !uuid(r.quoteId) || !uuid(r.idempotencyKey) || !["CASH","CARD"].includes(r.paymentMethod) || !instant(r.createdAt)
          || Date.parse(r.createdAt) > this.now() + 5000 || !["pending","known"].includes(r.state) || !/^[0-9a-f]{64}$/.test(r.digest)
          || (r.intentId !== undefined && (r.paymentMethod !== "CARD" || !uuid(r.intentId))) || (r.reconcileKey !== undefined && (!r.intentId || !uuid(r.reconcileKey)))
          || (r.state === "known" ? !uuid(r.bookingId) : r.bookingId !== undefined)) throw blocked();
        if (this.now() - Date.parse(r.createdAt) > RETENTION_MS) { changed = true; return { accountId: r.accountId, state: "expired" as const }; }
        return r;
      });
      if (new Set(records.map((r: RecoveryRecord | Expired) => r.accountId)).size !== records.length) throw blocked();
      if (changed) this.write(records); return records;
    } catch {
      // Keep a non-personal tombstone: corrupt/expired storage never means "no booking" after reload.
      try { this.storage().setItem(RECOVERY_KEY,JSON.stringify({ version: 1, blocked: true })); } catch {}
      throw blocked();
    }
  }
  load(accountId: string) {
    if (!uuid(accountId)) throw blocked();
    return this.read().find(r => r.accountId === accountId) ?? null;
  }
  save(record: RecoveryRecord) {
    const records = this.read(); const existing = records.find(r => r.accountId === record.accountId);
    if (existing && (existing.state === "expired" || existing.idempotencyKey !== record.idempotencyKey || existing.quoteId !== record.quoteId
      || existing.intentId !== record.intentId || existing.paymentMethod !== record.paymentMethod || existing.customerId !== record.customerId || existing.digest !== record.digest || existing.createdAt !== record.createdAt)) throw blocked();
    if (!existing && records.length >= 4) throw blocked();
    this.write([...records.filter(r => r.accountId !== record.accountId),record]);
  }
  finish(accountId: string) { this.write(this.read().filter(r => r.accountId !== accountId)); }
}
