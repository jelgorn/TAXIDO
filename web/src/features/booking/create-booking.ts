import { ApiError } from "../../lib/api/client.ts";
import { session, type WebSession } from "../../lib/api/session.ts";
import { bookingApi, priceDigest, quotePrice, type Booking } from "../../lib/api/bookings.ts";
import { customerApi } from "../../lib/api/customer-profile.ts";
import type { PriceQuote } from "../../lib/api/quotes.ts";
import { BookingRecovery, type RecoveryRecord } from "./recovery.ts";
import { intentApi, type PaymentIntent } from "../../lib/api/payment-intents.ts";

type State = { status: "idle" | "creating" | "checking" | "profile" | "recovery" | "uncertain" | "confirmed" | "blocked" | "rejected" | "expired" | "verifying" | "authorized"; intent?: PaymentIntent; record: RecoveryRecord | null; booking: Booking | null; message: string };
export const initialBooking: State = { status: "idle", record: null, booking: null, message: "" };
export class BookingCreation {
  private state = initialBooking;
  private listeners = new Set<() => void>();
  private controller: AbortController | null = null;
  private generation = -1;
  private accountId: string | null = null;
  private owner: WebSession;
  private journal: BookingRecovery;
  private api: typeof bookingApi;
  private profiles: typeof customerApi;
  private now: () => number;
  private intents: typeof intentApi;
  constructor(owner = session, journal = new BookingRecovery(), api = bookingApi, profiles = customerApi, now = Date.now, intents = intentApi) {
    this.owner = owner; this.journal = journal; this.api = api; this.profiles = profiles; this.now = now; this.intents = intents;
  }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private publish(state: State) { this.state = state; this.listeners.forEach(l => l()); }
  private clear() { this.controller?.abort(); this.controller = null; this.accountId = null; this.publish(initialBooking); }
  connect = () => {
    const sync = () => {
      const s = this.owner.snapshot();
      if (s.generation === this.generation && s.status === "authenticated" && s.identity?.accountId === this.accountId && s.identity.roles.includes("CUSTOMER")) return;
      this.clear(); this.generation = s.generation;
      if (s.status !== "authenticated" || !s.identity?.roles.includes("CUSTOMER")) return;
      this.accountId = s.identity.accountId;
      try {
        const r = this.journal.load(s.identity.accountId);
        if (r?.state === "expired") this.publish({ ...initialBooking, status: "blocked", message: "Recovery údaje vypršali. Výsledok objednávky zostáva neistý. Overte ho so zákazníckou podporou; nový create v tejto karte je zablokovaný." });
        else if (r) this.publish({ ...initialBooking, record: r, status: "recovery", message: "Predchádzajúci pokus môže byť dokončený. Najprv overte aktuálny stav objednávky." });
      } catch { this.publish({ ...initialBooking, status: "blocked", message: "Recovery úložisko nie je bezpečne dostupné alebo má neplatné údaje. Objednávku nemožno odoslať; prípadný starší výsledok nie je známy." }); }
    };
    const off = this.owner.subscribe(sync); sync();
    return () => { off(); this.clear(); this.generation = -1; };
  };
  private binding() {
    const s = this.owner.snapshot();
    if (s.status !== "authenticated" || !s.identity?.roles.includes("CUSTOMER")) throw new ApiError(403,"CUSTOMER_REQUIRED");
    this.controller?.abort(); const controller = new AbortController(); this.controller = controller;
    const current = () => !controller.signal.aborted && this.owner.snapshot().status === "authenticated"
      && this.owner.snapshot().generation === s.generation && this.owner.snapshot().identity?.accountId === s.identity?.accountId;
    return { accountId: s.identity.accountId, signal: controller.signal, current };
  }
  async create(quote: PriceQuote, accepted: () => boolean, paymentMethod: "CASH" | "CARD" = "CASH") {
    if (!["idle","profile"].includes(this.state.status) || !accepted() || Date.parse(quote.expiresAt) <= this.now()) return;
    const b = this.binding(); if (quote.ownerAccountId !== b.accountId) return;
    this.publish({ ...initialBooking, status: "creating", message: "Overujeme profil a vytvárame objednávku…" });
    try {
      const existing = this.journal.load(b.accountId);
      if (existing) { this.publish({ ...initialBooking, status: existing.state === "expired" ? "blocked" : "recovery", record: existing.state === "expired" ? null : existing, message: "Najprv overte výsledok pôvodnej objednávky. Nový kľúč nevznikol." }); return; }
      const profile = await this.profiles.get(this.owner,b.accountId,b.signal);
      if (!b.current()) return;
      if (!profile) { this.publish({ ...initialBooking, status: "profile", message: "Najprv doplňte platný zákaznícky profil v účte. Potom znovu vyberte trasu a overte aktuálnu cenu; bez profilu objednávka nevznikne." }); return; }
      const digest = await priceDigest(quote.quoteId,quotePrice(quote));
      if (!b.current() || !accepted() || Date.parse(quote.expiresAt) <= this.now()) { this.publish({ ...initialBooking, message: "Ponuka už nie je odsúhlasená alebo platná. Vyžiadajte a odsúhlaste novú cenu." }); return; }
      const record: RecoveryRecord = { accountId: b.accountId, customerId: profile.customerId, quoteId: quote.quoteId, idempotencyKey: crypto.randomUUID(), paymentMethod, ...(paymentMethod === "CARD" ? { intentId: crypto.randomUUID() } : {}), createdAt: new Date(this.now()).toISOString(), state: "pending", digest };
      this.journal.save(record); // Must be durable in this tab before the first network mutation.
      this.publish({ ...this.state, record });
      await this.send(record,b,() => accepted() && Date.parse(quote.expiresAt) > this.now());
    } catch (error) {
      if (!b.current()) return;
      if (this.state.record) await this.discover(this.state.record,b);
      else this.publish({ ...initialBooking, status: "blocked", message: error instanceof ApiError && error.code === "BOOKING_RECOVERY_BLOCKED" ? "Kľúč sa nepodarilo bezpečne uložiť. POST objednávky sa neodoslal." : "Profil alebo účet sa nepodarilo overiť. Objednávka sa neodoslala." });
    }
  }
  private async validate(booking: Booking, record: RecoveryRecord) {
    if (booking.paymentMethod !== record.paymentMethod || booking.quoteId !== record.quoteId || booking.customerId !== record.customerId || record.bookingId && record.bookingId !== booking.bookingId || await priceDigest(booking.quoteId,booking.price) !== record.digest) throw new ApiError(502,"BOOKING_MISMATCH");
  }
  private async send(record: RecoveryRecord, b: ReturnType<BookingCreation["binding"]>, accepted?: () => boolean) {
    if (!this.retained(record)) return;
    try {
      if (record.intentId) {
        const intent = await this.intents.create(record.intentId,record.quoteId,record.idempotencyKey,b.accountId,() => b.current() && (!accepted || accepted()),b.signal);
        if (b.current()) await this.acceptIntent(intent,record,b);
        return;
      }
      const receipt = await this.api.create(record.quoteId,record.idempotencyKey,b.accountId,() => b.current() && (!accepted || accepted()),b.signal,record.paymentMethod);
      await this.validate(receipt,record); if (!b.current()) return;
      const known: RecoveryRecord = { ...record, state: "known", bookingId: receipt.bookingId };
      this.journal.save(known); this.publish({ ...this.state, record: known, booking: null, status: "checking", message: "Server potvrdil receipt. Overujeme aktuálny stav…" });
      await this.discover(known,b);
    } catch {
      if (b.current()) await this.discover(record,b);
    }
  }
  private retained(record: RecoveryRecord) {
    try {
      const saved = this.journal.load(record.accountId);
      if (!saved || saved.state === "expired" || saved.idempotencyKey !== record.idempotencyKey || saved.quoteId !== record.quoteId || saved.intentId !== record.intentId || saved.paymentMethod !== record.paymentMethod || saved.digest !== record.digest) throw new Error();
      return true;
    } catch {
      this.publish({ ...initialBooking, status: "blocked", message: "Recovery údaje sú neplatné, nedostupné alebo vypršali. Pôvodný výsledok zostáva neistý; nový POST je zablokovaný." }); return false;
    }
  }
  private async discover(record: RecoveryRecord, b: ReturnType<BookingCreation["binding"]>) {
    try {
      if (record.intentId) {
        const intent = await this.intents.read(this.owner,record.intentId,record.quoteId,b.accountId,b.current,b.signal);
        if (b.current()) await this.acceptIntent(intent,record,b);
        return;
      }
      let id = record.bookingId;
      if (!id) {
        for (const scope of ["ACTIVE","HISTORY"] as const) {
          let cursor: string | null = null; const seen = new Set<string>();
          for (let page = 0; page < 3; page++) {
            const result = await this.api.list(this.owner,scope,cursor,b.accountId,b.current,b.signal); if (!b.current()) return;
            id = result.items.find(i => i.quoteId === record.quoteId)?.bookingId; if (id) break;
            if (!result.nextCursor) break;
            if (seen.has(result.nextCursor)) throw new ApiError(502,"INVALID_BOOKING_LIST");
            seen.add(result.nextCursor); cursor = result.nextCursor;
          }
          if (id) break;
        }
      }
      if (!id) throw new ApiError(0,"BOOKING_NOT_CONFIRMED");
      const booking = await this.api.detail(this.owner,id,b.accountId,b.current,b.signal);
      await this.validate(booking,record); if (!b.current()) return;
      const known: RecoveryRecord = { ...record, state: "known", bookingId: booking.bookingId }; this.journal.save(known);
      this.publish({ status: "confirmed", record: known, booking, message: "Objednávka bola overená GET detailom. Zobrazený stav nie je priebežne obnovovaný." });
    } catch (error) {
      if (!b.current()) return;
      if (error instanceof ApiError && error.code === "SESSION_CHANGED") { this.owner.external("changed"); return; }
      this.publish({ ...initialBooking, status: "uncertain", record, message: "Výsledok objednávky zostáva neistý. Ohraničené GET overenie ju nepotvrdilo; to neznamená, že nevznikla. Nezakladajte náhradnú objednávku." });
    }
  }
  private async acceptIntent(intent: PaymentIntent, record: RecoveryRecord, b: ReturnType<BookingCreation["binding"]>) {
    if (intent.intentId !== record.intentId || intent.quoteId !== record.quoteId || record.bookingId && intent.bookingId !== record.bookingId) throw new ApiError(502,"BOOKING_MISMATCH");
    if (intent.status === "BOOKING_CREATED" && intent.bookingId) {
      const booking = await this.api.detail(this.owner,intent.bookingId,b.accountId,b.current,b.signal);
      await this.validate(booking,record); if (!b.current()) return;
      if (booking.price.grossTotal !== intent.amount || booking.price.currency !== intent.currency) throw new ApiError(502,"BOOKING_MISMATCH");
      const known: RecoveryRecord = { ...record,state:"known",bookingId:booking.bookingId };this.journal.save(known);
      this.publish({status:"confirmed",record:known,booking,intent,message:"Objednávka bola overená GET detailom."});return;
    }
    const status = intent.status === "REJECTED" ? "rejected" : intent.status === "EXPIRED" ? "expired" : intent.status === "AUTHORIZED" ? "authorized" : "verifying";
    const message = {rejected:"Demo autorizácia bola zamietnutá. Objednávka nevznikla.",expired:"Platobný zámer vypršal. Objednávka nevznikla. Vyberte a potvrďte novú cenu.",authorized:"Demo autorizácia je uložená. Objednávka ešte nevznikla; môžete zopakovať iba jej vytvorenie.",verifying:"Overujeme výsledok demo autorizácie. Objednávka zatiaľ nevznikla; vodiča nehľadáme."}[status];
    if (intent.status === "UNKNOWN" && record.reconcileKey) {record={...record};delete record.reconcileKey;this.journal.save(record);}
    this.publish({status,record,booking:null,intent,message});
  }
  async reconcile() {
    if (this.state.status !== "verifying" || !this.state.record?.intentId) return;
    const b=this.binding(), record={...this.state.record,reconcileKey:this.state.record.reconcileKey ?? crypto.randomUUID()};
    if (!this.retained(record)) return;
    try {
      this.journal.save(record);this.publish({...this.state,record,status:"checking",message:"Overujeme výsledok u demo adaptéra…"});
      const intent=await this.intents.reconcile(record.intentId!,record.quoteId,record.reconcileKey,b.accountId,b.current,b.signal);
      if(b.current()) await this.acceptIntent(intent,record,b);
    } catch {if(b.current())await this.discover(record,b);}
  }
  async recover() {
    if (!["recovery","uncertain","confirmed","verifying","authorized","rejected","expired"].includes(this.state.status) || !this.state.record) return;
    const b = this.binding(), record = this.state.record;
    if (!this.retained(record)) return;
    this.publish({ ...this.state, status: "checking", booking: null, message: "Overujeme výsledok čítaním zo servera…" }); await this.discover(record,b);
  }
  async replay() {
    if ((!["recovery","uncertain","authorized"].includes(this.state.status) && !(this.state.status === "verifying" && this.state.intent?.status === "PENDING_AUTHORIZATION")) || !this.state.record) return;
    const b = this.binding(), record = this.state.record;
    this.publish({ ...this.state, status: "creating", booking: null, message: "Explicitne odosielame pôvodný request s pôvodným kľúčom…" }); await this.send(record,b);
  }
  finish() {
    if (!["confirmed","rejected","expired"].includes(this.state.status) || !this.state.record) return false;
    try { this.journal.finish(this.state.record.accountId); this.clear(); return true; }
    catch { this.publish({ ...this.state, message: "Recovery záznam sa nepodarilo odstrániť. Nový zámer sa nezačal." }); return false; }
  }
}
