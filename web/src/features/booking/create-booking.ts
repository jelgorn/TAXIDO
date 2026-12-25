import { ApiError, type ResourceReadGuard } from "../../lib/api/client.ts";
import { session, type WebSession } from "../../lib/api/session.ts";
import { bookingApi, priceDigest, quotePrice, type Booking } from "../../lib/api/bookings.ts";
import { customerApi } from "../../lib/api/customer-profile.ts";
import type { PriceQuote } from "../../lib/api/quotes.ts";
import { BookingRecovery, type RecoveryRecord, type TerminalIntent } from "./recovery.ts";
import { intentApi, type PaymentIntent } from "../../lib/api/payment-intents.ts";

type State = { status: "idle" | "creating" | "checking" | "profile" | "recovery" | "uncertain" | "confirmed" | "blocked" | "rejected" | "expired" | "verifying" | "authorized"; intent?: PaymentIntent; record: RecoveryRecord | null; booking: Booking | null; message: string; checking?: boolean; readError?: string };
export const initialBooking: State = { status: "idle", record: null, booking: null, message: "" };
const recoveryInterval = 3_000, recoveryBackoffMax = 60_000, recoveryWindow = 15 * 60_000;
const neverReceived = 2 * 60_000; // longer than every client and proxy timeout of a payment request together
// The server refused before storing anything, so this attempt has no payment to recover.
const notCreated = ["PAYMENT_RECOVERY_REQUIRED","GOPAY_ADMISSION_DENIED"];
const automaticStatuses: readonly State["status"][] = ["recovery","uncertain","verifying","authorized"];
const terminalStatuses: readonly State["status"][] = ["confirmed","rejected","expired"];
const terminalIntentState = {
  BOOKING_CREATED: {status:"confirmed",message:""},
  REJECTED: {status:"rejected",message:"Platba zamietnutá."},
  EXPIRED: {status:"expired",message:"Platnosť platby vypršala."},
} as const;
const failureResolved = (record: RecoveryRecord) => record.checkoutResolved === true;
const terminalMessage = (record: RecoveryRecord, status: TerminalIntent) =>
  record.failureReason === "INCOMPLETE" ? "Platba nebola dokončená."
    : terminalIntentState[record.failureReason === "EXPIRED" ? "EXPIRED" : status].message;
const unavailableRecord = "Údaje objednávky sa nedajú bezpečne uložiť alebo obnoviť. Pred ďalším pokusom kontaktujte podporu.";
const pausedRecovery = "Prehliadač nedokázal uložiť stav objednávky. Obnovte stránku, overenie bude pokračovať. Platbu neopakujte.";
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
  private readTiming: { key: string; nextCheckAt: number; retryAfterUntil: number; failures: number } | null = null;
  private recoveryMounted = false;
  private recoveryTimer: ReturnType<typeof setTimeout> | undefined;
  private readFlight: AbortController | null = null;
  private automaticRead: AbortController | null = null;
  constructor(owner = session, journal = new BookingRecovery(), api = bookingApi, profiles = customerApi, now = Date.now, intents = intentApi) {
    this.owner = owner; this.journal = journal; this.api = api; this.profiles = profiles; this.now = now; this.intents = intents;
  }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private publish(state: State) { this.state = state; this.listeners.forEach(l => l()); this.scheduleRecovery(); }
  private clear() { this.controller?.abort(); this.controller = null; this.accountId = null; this.publish(initialBooking); }
  connect = () => {
    const sync = () => {
      const s = this.owner.snapshot();
      if (s.generation === this.generation && s.status === "authenticated" && s.identity?.accountId === this.accountId && s.identity.roles.includes("CUSTOMER")) return;
      if (s.generation !== this.generation) this.readTiming = null;
      this.clear(); this.generation = s.generation;
      if (s.status !== "authenticated" || !s.identity?.roles.includes("CUSTOMER")) return;
      this.accountId = s.identity.accountId;
      try {
        const r = this.journal.load(s.identity.accountId);
        if (r?.state === "expired") this.publish({ ...initialBooking, status: "blocked", message: "Výsledok staršej objednávky nevieme overiť. Pred novou objednávkou kontaktujte podporu." });
        else if (r) this.resume(r);
      } catch { this.publish({ ...initialBooking, status: "blocked", message: "Údaje objednávky sa nepodarilo obnoviť. Pred ďalším pokusom kontaktujte podporu." }); }
    };
    const off = this.owner.subscribe(sync); sync();
    return () => { off(); this.clear(); this.generation = -1; this.readTiming = null; };
  };
  private resume(record: RecoveryRecord) {
    if (record.terminalIntent && (record.terminalIntent === "BOOKING_CREATED" || failureResolved(record))) {
      this.publish({ ...initialBooking, ...terminalIntentState[record.terminalIntent], record, message: terminalMessage(record, record.terminalIntent) });
      return;
    }
    // The lost answer may have been a server cooldown, so the first automatic read waits a little.
    if (record.readAttempt) this.noteRead(record,true);
    this.publish({ ...initialBooking, record, status:"recovery", message:"Predchádzajúci pokus môže byť dokončený. Najprv overte aktuálny stav objednávky." });
  }
  private pauseRecovery(record: RecoveryRecord, previous?: State) {
    const terminal = previous && terminalStatuses.includes(previous.status) ? previous
      : record.terminalIntent && record.checkoutResolved ? { ...initialBooking, ...terminalIntentState[record.terminalIntent] } : null;
    this.publish(terminal ? { ...terminal, record, checking:false, readError:pausedRecovery }
      : { ...initialBooking, status:"blocked", message:pausedRecovery });
  }
  watchRecovery = () => {
    this.recoveryMounted = true;
    window.addEventListener("focus", this.scheduleRecovery);
    window.addEventListener("online", this.scheduleRecovery);
    document.addEventListener("visibilitychange", this.scheduleRecovery);
    this.scheduleRecovery();
    return () => {
      this.recoveryMounted = false;
      window.removeEventListener("focus", this.scheduleRecovery);
      window.removeEventListener("online", this.scheduleRecovery);
      document.removeEventListener("visibilitychange", this.scheduleRecovery);
      this.scheduleRecovery();
    };
  };
  private timing(record: RecoveryRecord) {
    const key = record.accountId+":"+record.idempotencyKey;
    if (this.readTiming?.key !== key)
      this.readTiming = { key, nextCheckAt: 0, retryAfterUntil: 0, failures: 0 };
    this.readTiming.retryAfterUntil = Math.max(this.readTiming.retryAfterUntil,record.retryAfterUntil ?? 0);
    return this.readTiming;
  }
  private scheduleRecovery = () => {
    clearTimeout(this.recoveryTimer);
    if (!this.recoveryMounted || document.visibilityState !== "visible") {
      this.automaticRead?.abort();
      return;
    }
    if (window.navigator?.onLine === false) return;
    const { record } = this.state;
    if (this.readFlight || !record || !this.canRecoverAutomatically(this.state)) return;
    const timing = this.timing(record);
    const due = Math.max(this.now(), timing.nextCheckAt, timing.retryAfterUntil);
    this.recoveryTimer = setTimeout(() => { void this.recover(true); }, due - this.now());
  };
  private canRecoverAutomatically(state: State) {
    return automaticStatuses.includes(state.status) || state.status === "confirmed" && !state.booking && !state.checking;
  }
  private noteRead(record: RecoveryRecord, failed = false) {
    const timing = this.timing(record), now = this.now();
    if (!failed) {
      timing.failures = 0;
      timing.nextCheckAt = now + (now < Date.parse(record.createdAt) + recoveryWindow ? recoveryInterval : recoveryBackoffMax);
      return;
    }
    timing.failures = Math.min(timing.failures + 1, 6);
    const fallback = Math.min(recoveryBackoffMax, recoveryInterval * 2 ** timing.failures);
    timing.nextCheckAt = Math.max(now + fallback, timing.retryAfterUntil);
  }
  private guardRead(record: RecoveryRecord, b: ReturnType<BookingCreation["binding"]>): ResourceReadGuard {
    return async read => {
      if (!b.current()) throw new ApiError(0,"STALE_SESSION");
      const active=this.journal.beginRead(record);
      let result;
      try { result=await read(); }
      catch(error) {
        this.journal.completeRead(active,error instanceof ApiError ? error.retryAfterMs : undefined);
        throw error;
      }
      this.journal.completeRead(active);
      return result;
    };
  }
  private binding() {
    const s = this.owner.snapshot();
    if (s.status !== "authenticated" || !s.identity?.roles.includes("CUSTOMER")) throw new ApiError(403,"CUSTOMER_REQUIRED");
    this.controller?.abort(); const controller = new AbortController(); this.controller = controller;
    const current = () => !controller.signal.aborted && this.owner.snapshot().status === "authenticated"
      && this.owner.snapshot().generation === s.generation && this.owner.snapshot().identity?.accountId === s.identity?.accountId;
    return { accountId: s.identity.accountId, controller, signal: controller.signal, current };
  }
  async create(quote: PriceQuote, accepted: () => boolean) {
    if (!["idle","profile"].includes(this.state.status) || !accepted() || Date.parse(quote.expiresAt) <= this.now()) return;
    const b = this.binding(); if (quote.ownerAccountId !== b.accountId) return;
    this.publish({ ...initialBooking, status: "creating", message: "Pripravujeme platbu a overujeme profil…" });
    try {
      const existing = this.journal.load(b.accountId);
      if (existing) {
        if (existing.state === "expired") this.publish({ ...initialBooking, status:"blocked", message:"Najprv skontrolujte predchádzajúcu objednávku." });
        else this.resume(existing);
        return;
      }
      const profile = await this.profiles.get(this.owner,b.accountId,b.signal);
      if (!b.current()) return;
      if (!profile) { this.publish({ ...initialBooking, status: "profile", message: "Doplňte svoje údaje v účte a potom znova overte cenu jazdy." }); return; }
      const digest = await priceDigest(quote.quoteId,quotePrice(quote));
      if (!b.current()) return;
      if (!accepted() || Date.parse(quote.expiresAt) <= this.now()) { this.publish({ ...initialBooking, message: "Ponuka už nie je odsúhlasená alebo platná. Vyžiadajte a odsúhlaste novú cenu." }); return; }
      const record: RecoveryRecord = { accountId: b.accountId, customerId: profile.customerId, quoteId: quote.quoteId, idempotencyKey: crypto.randomUUID(), intentId: crypto.randomUUID(), createdAt: new Date(this.now()).toISOString(), state: "pending", digest };
      await this.send(record,b,() => accepted() && Date.parse(quote.expiresAt) > this.now());
    } catch (error) {
      if (!b.current()) return;
      this.publish({ ...initialBooking, status: "blocked", message: error instanceof ApiError && error.code === "BOOKING_RECOVERY_BLOCKED" ? "Objednávku sa nepodarilo bezpečne uložiť. Nebola odoslaná." : "Profil alebo účet sa nepodarilo overiť. Objednávka sa neodoslala." });
    }
  }
  private async validate(booking: Booking, record: RecoveryRecord) {
    if (booking.quoteId !== record.quoteId || booking.customerId !== record.customerId || record.bookingId && record.bookingId !== booking.bookingId || await priceDigest(booking.quoteId,booking.price) !== record.digest) throw new ApiError(502,"BOOKING_MISMATCH");
  }
  private async send(record: RecoveryRecord, b: ReturnType<BookingCreation["binding"]>, accepted?: () => boolean) {
    if (!accepted && !this.retained(record)) return;
    let delivery: "NOT_SENT" | "POSSIBLY_SENT" = accepted ? "NOT_SENT" : "POSSIBLY_SENT";
    const persistBeforeSend = accepted && (() => {
      // Another tab can inherit this key once it is durable, including when the final guard prevents this tab from sending.
      this.journal.save(record);
      delivery = "POSSIBLY_SENT";
    });
    try {
      const intent = await this.intents.create(record.intentId,record.quoteId,record.idempotencyKey,b.accountId,() => b.current() && (!accepted || accepted()),b.signal,persistBeforeSend);
      if (b.current()) {
        // Give the browser the handoff before a protected status read can write an in-flight marker.
        if (intent.status === "PENDING_AUTHORIZATION" && intent.gwUrl) this.noteRead(record);
        await this.acceptIntent(intent,record,b);
      }
    } catch (error) {
      if (!b.current()) return;
      if (error instanceof ApiError && error.status === 409 && notCreated.includes(error.code)) {
        this.journal.finish(record);
        this.publish({ ...initialBooking, message: error.code === "PAYMENT_RECOVERY_REQUIRED"
          ? "Predchádzajúcu platbu ešte overujeme. Objednať môžete hneď, ako ju uzavrieme alebo uvoľníme rezerváciu."
          : "Platba kartou teraz nie je dostupná. Objednávka sa nevytvorila a suma nebola rezervovaná." });
        return;
      }
      if (delivery === "POSSIBLY_SENT") await this.discover(record,b);
      else if (error instanceof ApiError && error.code === "BOOKING_RECOVERY_BLOCKED") throw error;
      else if (error instanceof ApiError && error.code === "SESSION_CHANGED" && accepted?.()) this.owner.external("changed");
      else this.publish({ ...initialBooking, message: "Objednávka sa neodoslala. Skontrolujte platnosť ponuky a skúste znova." });
    }
  }
  private retained(record: RecoveryRecord) {
    try {
      const saved = this.journal.load(record.accountId);
      if (!saved || saved.state === "expired" || saved.idempotencyKey !== record.idempotencyKey || saved.quoteId !== record.quoteId || saved.intentId !== record.intentId || saved.digest !== record.digest) throw new Error();
      return saved;
    } catch {
      this.publish({ ...initialBooking, status: "blocked", message: "Údaje objednávky sa nedajú obnoviť. Pred ďalším pokusom kontaktujte podporu." }); return null;
    }
  }
  private async discover(record: RecoveryRecord, b: ReturnType<BookingCreation["binding"]>, previous?: State) {
    try {
      const intent = await this.intents.read(this.owner,record.intentId,record.quoteId,b.accountId,b.current,b.signal,this.guardRead(record,b));
      if (b.current()) await this.acceptIntent(intent,record,b);
      if (b.current()) this.noteRead(record);
    } catch (error) {
      if (!b.current()) return;
      const apiError = error instanceof ApiError ? error : undefined;
      if (apiError?.code === "SESSION_CHANGED") { this.owner.external("changed"); return; }
      const saved=this.retained(record);
      if (!saved) return;
      record=saved;
      if (apiError?.code === "BOOKING_RECOVERY_BLOCKED") {
        this.pauseRecovery(record,previous);
        return;
      }
      if (apiError?.status === 404 && apiError.code === "INTENT_NOT_FOUND" && !record.terminalIntent && !record.bookingId
        && this.now() >= Date.parse(record.createdAt) + neverReceived) {
        this.journal.finish(record);
        this.publish({ ...initialBooking, message:"Platba sa nezačala. Objednávka nevznikla a suma nebola rezervovaná." });
        return;
      }
      const denied = apiError?.status === 401 || apiError?.status === 403;
      const terminal = !denied && previous && terminalStatuses.includes(previous.status) ? previous : null;
      this.noteRead(record,true);
      if (denied) {
        this.publish({ ...initialBooking, status:"blocked", message:"Stav objednávky nie je pre tento účet dostupný." });
      } else if (terminal) {
        this.publish({ ...terminal, record, readError:"Aktuálny stav sa nepodarilo overiť." });
      } else {
        this.publish({ ...initialBooking, status:"uncertain", record, intent:previous?.intent, message:"Výsledok platby sa zatiaľ overuje. Nevytvárajte ďalšiu objednávku." });
      }
    } finally { this.scheduleRecovery(); }
  }
  private async acceptIntent(intent: PaymentIntent, record: RecoveryRecord, b: ReturnType<BookingCreation["binding"]>) {
    if (intent.intentId !== record.intentId || intent.quoteId !== record.quoteId || record.bookingId && intent.bookingId !== record.bookingId) throw new ApiError(502,"BOOKING_MISMATCH");
    // The payment-intent contract makes these statuses final. A stale response cannot reopen them.
    if (record.terminalIntent && record.terminalIntent !== intent.status) throw new ApiError(502,"BOOKING_MISMATCH");
    if (intent.status === "BOOKING_CREATED" && intent.bookingId) {
      record = { ...record, state: "known", bookingId: intent.bookingId };
      this.journal.save(record);
      const booking = await this.api.detail(this.owner,intent.bookingId,b.accountId,b.current,b.signal,this.guardRead(record,b));
      await this.validate(booking,record); if (!b.current()) return;
      if (booking.price.grossTotal !== intent.amount || booking.price.currency !== intent.currency) throw new ApiError(502,"BOOKING_MISMATCH");
      this.publishTerminal("BOOKING_CREATED",record,intent,booking);
      return;
    }
    if ((intent.status === "REJECTED" || intent.status === "EXPIRED") && intent.checkoutResolved === true) {
      this.publishTerminal(intent.status,record,intent,null);
      return;
    }
    const status = intent.status === "AUTHORIZED" ? "authorized" : "verifying";
    const message = {authorized:intent.mode === "DEMO" ? "Ukážková autorizácia bez skutočnej úhrady. Čakáme na potvrdenie objednávky." : "Suma rezervovaná. Čakáme na potvrdenie objednávky.",verifying:"Overujeme rezerváciu platby. Objednávka zatiaľ nie je potvrdená."}[status];
    if (intent.status === "UNKNOWN" && record.reconcileKey) {record={...record};delete record.reconcileKey;this.journal.save(record);}
    this.publish({status,record,booking:null,intent,message});
  }
  private publishTerminal(status: TerminalIntent, record: RecoveryRecord, intent: PaymentIntent, booking: Booking | null) {
    let readError: string | undefined;
    record = { ...record, terminalIntent:status, ...(intent.checkoutResolved ? {checkoutResolved:true as const} : {}),
      ...(status === "REJECTED" && intent.providerState === "CANCELED" ? {failureReason:"INCOMPLETE" as const} : {}),
      ...(status === "REJECTED" && intent.providerState === "TIMEOUTED" ? {failureReason:"EXPIRED" as const} : {}) };
    try { record = this.journal.save(record); }
    catch { readError = unavailableRecord; }
    const terminal = terminalIntentState[status];
    this.publish({ ...terminal, record, booking, intent, message:terminalMessage(record,status), readError });
  }
  async reconcile() {
    if (this.state.status !== "verifying" || !this.state.record) return;
    const saved=this.retained(this.state.record);
    if (!saved || saved.terminalIntent || this.now() < this.timing(saved).retryAfterUntil) return;
    const b=this.binding(), record={...saved,reconcileKey:saved.reconcileKey ?? crypto.randomUUID()};
    try {
      this.journal.save(record);this.publish({...this.state,record,status:"checking",message:"Overujeme platbu…"});
      const intent=await this.intents.reconcile(record.intentId,record.quoteId,record.reconcileKey,b.accountId,b.current,b.signal);
      if(b.current()) await this.acceptIntent(intent,record,b);
    } catch {if(b.current())await this.discover(record,b);}
  }
  async recover(automatic = false) {
    const previous = this.state, stored = previous.record;
    if (this.readFlight || !stored || ![...automaticStatuses,...terminalStatuses].includes(previous.status)) return;
    const saved = this.retained(stored);
    if (!saved) return;
    const record = stored.terminalIntent && !saved.terminalIntent ? { ...saved, terminalIntent:stored.terminalIntent } : saved;
    const timing = this.timing(record), now = this.now();
    if (now < timing.retryAfterUntil || automatic && (!this.recoveryMounted || document.visibilityState !== "visible"
      || !this.canRecoverAutomatically(previous) || now < timing.nextCheckAt)) {
      if (automatic) this.scheduleRecovery();
      return;
    }
    const b = this.binding();
    this.readFlight = b.controller;
    if (automatic) this.automaticRead = b.controller;
    const checking: State = terminalStatuses.includes(previous.status)
      ? { ...previous, checking:true, readError:undefined }
      : { ...previous, status:"checking", booking:null, message:"Overujeme aktuálny stav…" };
    this.publish(checking);
    try { await this.discover(record,b,previous); }
    finally {
      this.readFlight = null;
      this.automaticRead = null;
      if (this.state === checking && b.signal.aborted) {
        const retained=this.retained(record);
        if (retained) { this.noteRead(retained); this.publish({ ...previous, record:retained }); }
      }
      else this.scheduleRecovery();
    }
  }
  async replay() {
    if ((!["recovery","uncertain","authorized"].includes(this.state.status) && !(this.state.status === "verifying" && this.state.intent?.status === "PENDING_AUTHORIZATION")) || !this.state.record) return;
    const record = this.retained(this.state.record);
    if (!record || record.terminalIntent || this.now() < this.timing(record).retryAfterUntil) return;
    const b = this.binding();
    this.publish({ ...this.state, status: "creating", booking: null, message: "Opakujeme pôvodný pokus…" }); await this.send(record,b);
  }
  finish(message = "") {
    const {status,record,booking} = this.state;
    if (!record || (status === "confirmed" ? !booking : !terminalStatuses.includes(status) || !failureResolved(record))) return false;
    try { this.journal.finish(record); this.clear(); if (message) this.publish({...initialBooking,message}); return true; }
    catch { this.publish({ ...this.state, message: "Predchádzajúcu objednávku sa nepodarilo uzavrieť. Nový výber sa nezačal." }); return false; }
  }
}
