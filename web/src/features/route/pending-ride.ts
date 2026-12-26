import type { RegistrationProof } from "../../lib/api/registration";
import { ApiError } from "../../lib/api/client.ts";
import type { QuoteRequest } from "../../lib/api/contracts.ts";
import { session, type WebSession } from "../../lib/api/session.ts";
import { requestQuote, type PriceQuote } from "../../lib/api/quotes.ts";
import { rideOptionsRequest, type RideOption, type RideOptions, type RoutePoints } from "../../lib/api/ride-options.ts";

export type PendingRideIntent = { id: string; revision: number; request: QuoteRequest; operationalRequest?: RoutePoints; route?: RideOptions["route"]; anonymous: { grossTotal: number; verified?: true }; accountId: string | null; generation: number };
type State = { intent: PendingRideIntent | null; status: "empty" | "login" | "ready" | "loading" | "quoted" | "error" | "accepted"; quote: PriceQuote | null; error: unknown; received?: { at: number; validUntil: number } };
/** A quote this close to its end is renewed first, so that it cannot lapse on the way to the server. */
const renewalMargin = 5_000;
export const emptyCheckout: State = { intent: null, status: "empty", quote: null, error: null };
/** One in-memory handoff capability. Every unexpected session transition destroys it. */
export class PendingRide {
  private state = emptyCheckout;
  private listeners = new Set<() => void>();
  private controller: AbortController | null = null;
  private loginGeneration: number | null = null;
  private owner: WebSession;
  private api: typeof requestQuote;
  private now: () => number;
  constructor(owner = session, api = requestQuote, now = Date.now) { this.owner = owner; this.api = api; this.now = now; }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private publish(state: State) { this.state = state; this.listeners.forEach(listener => listener()); }
  clear = () => { this.controller?.abort(); this.controller = null; this.loginGeneration = null; this.publish(emptyCheckout); };
  start(request: QuoteRequest, revision: number, option: RideOption, estimate: RideOptions) {
    this.clear(); const s = this.owner.snapshot();
    if (option.grossTotal === null || option.category !== request.vehicleCategory
      || !["anonymous", "authenticated"].includes(s.status) || (s.identity && !s.identity.roles.includes("CUSTOMER"))) throw new ApiError(403, "CUSTOMER_REQUIRED");
    const intent: PendingRideIntent = { id: crypto.randomUUID(), revision, request: { ...rideOptionsRequest(request), serviceType: "TAXI", vehicleCategory: request.vehicleCategory, ...(request.labels ? {labels: structuredClone(request.labels)} : {}),
        ...(estimate.offerToken ? {offerToken: estimate.offerToken} : {}) },
      route: estimate.route,
      operationalRequest: estimate.route.operationalRequest,
      anonymous: { grossTotal: option.grossTotal }, accountId: s.identity?.accountId ?? null, generation: s.generation };
    this.publish({ intent, status: intent.accountId ? "ready" : "login", quote: null, error: null });
  }
  observeSession = () => {
    const intent = this.state.intent; if (!intent) return false;
    const s = this.owner.snapshot();
    const expectedLogin = this.loginGeneration === s.generation && (s.status === "loading"
      || (s.status === "authenticated" && !!s.identity?.roles.includes("CUSTOMER")));
    if (s.generation === intent.generation && s.status === "unavailable") {
      if (this.state.status === "loading") {
        this.controller?.abort();
        this.publish({ ...this.state, status: "ready" });
      }
      return true;
    }
    if (expectedLogin || (s.generation === intent.generation && (intent.accountId
      ? s.status === "authenticated" && s.identity?.accountId === intent.accountId && s.identity.roles.includes("CUSTOMER")
      : s.status === "anonymous"))) return true;
    this.clear(); return false;
  };
  async login(email: string, password: string, proof?: RegistrationProof) {
    const intent = this.state.intent;
    if (!intent || intent.accountId || this.loginGeneration !== null) throw new ApiError(0, "RIDE_INTENT_REQUIRED");
    this.loginGeneration = this.owner.snapshot().generation + 1;
    const generation = this.loginGeneration;
    try {
      await this.owner.login(email, password, proof); const s = this.owner.snapshot();
      if (this.state.intent !== intent || s.generation !== generation || s.status !== "authenticated" || !s.identity?.roles.includes("CUSTOMER")) throw new ApiError(403, "CUSTOMER_REQUIRED");
      this.loginGeneration = null;
      this.publish({ intent: { ...intent, accountId: s.identity.accountId, generation }, status: "ready", quote: null, error: null });
    } catch (error) { if (this.state.intent === intent) this.clear(); throw error; }
  }
  navigate(path: string) {
    if (!this.state.intent) return;
    if (this.state.intent.accountId ? path === "/jazda/potvrdenie" : ["/prihlasenie", "/registracia", "/overenie-emailu", "/obnova-hesla", "/nove-heslo"].includes(path)) return;
    this.clear();
  }
  /** Bounded by the server lifetime on the local clock; a clock that moved back never extends it. */
  private validity(quote: PriceQuote) {
    const at = this.now();
    return { at, validUntil: Math.min(Date.parse(quote.expiresAt), at + Date.parse(quote.expiresAt) - Date.parse(quote.createdAt)) };
  }
  private usable(quote: PriceQuote, received: { at: number; validUntil: number }) {
    return received.validUntil > received.at && Date.parse(quote.createdAt) <= received.at + 5000;
  }
  private lapsed() {
    const received = this.state.received, now = this.now();
    return !received || now < received.at || now >= received.validUntil - renewalMargin;
  }
  /** `consented` is a lapsed quote the customer agreed to: the agreement survives only an unchanged price. */
  async calculate(consented?: PriceQuote) {
    if (this.owner.snapshot().status !== "authenticated" || this.state.status === "loading" || (this.state.quote && this.state.quote !== consented) || !this.observeSession()) return;
    const intent = consented ? { ...this.state.intent!, anonymous: { grossTotal: consented.breakdown.grossTotal, verified: true as const } } : this.state.intent!;
    if (!intent.accountId) return;
    this.controller?.abort(); const controller = new AbortController(); this.controller = controller;
    const current = () => this.state.intent === intent && !controller.signal.aborted && this.owner.snapshot().generation === intent.generation
      && this.owner.snapshot().status === "authenticated" && this.owner.snapshot().identity?.accountId === intent.accountId;
    this.publish({ intent, status: "loading", quote: null, error: null });
    try {
      const quote = await this.api(intent.request, intent.accountId, current, controller.signal);
      if (!current()) return;
      const received = this.validity(quote);
      if (!this.usable(quote, received)) throw new ApiError(502, "INVALID_QUOTE");
      const agreed = consented?.breakdown.grossTotal === quote.breakdown.grossTotal;
      this.publish({ intent, status: agreed ? "accepted" : "quoted", quote, error: null, received });
    } catch (error) {
      if (!current()) return;
      if (error instanceof ApiError && error.code === "SESSION_CHANGED") { this.clear(); this.owner.external("changed"); return; }
      this.publish({ intent, status: "error", quote: null, error });
    }
  }
  async accept() {
    if (this.owner.snapshot().status !== "authenticated" || !this.observeSession() || this.state.status !== "quoted") return;
    if (this.lapsed()) await this.calculate(this.state.quote!);
    else this.publish({ ...this.state, status: "accepted" });
  }
  /** The agreed quote to order now, renewed first when it lapsed. Null when the new price needs a new agreement. */
  async orderable() {
    if (this.state.status === "accepted" && this.lapsed()) await this.calculate(this.state.quote!);
    return this.state.status === "accepted" ? this.state.quote : null;
  }
  restoreQuote(quote: PriceQuote, revision: number) {
    const {identity,generation,status} = this.owner.snapshot();
    if (status !== "authenticated" || identity?.accountId !== quote.ownerAccountId || !identity.roles.includes("CUSTOMER")) return false;
    const previous = this.state.intent;
    const sameRoute = previous?.accountId === identity.accountId && previous.generation === generation && previous.revision === revision
      && previous.request.vehicleCategory === quote.tariff.vehicleCategory
      && JSON.stringify(previous.request.labels?.flatMap((label, index) => label.source === "PLACES" ? [index] : []) ?? [])
        === JSON.stringify(quote.placesPositions ?? [])
      && [quote.route.request, quote.route.operationalRequest].some(points =>
        JSON.stringify(rideOptionsRequest(previous.request)) === JSON.stringify(points));
    const intent = sameRoute ? previous : {
      id: crypto.randomUUID(), revision: revision + 1, request: {...(quote.route.operationalRequest ?? quote.route.request), serviceType: "TAXI" as const, vehicleCategory: quote.tariff.vehicleCategory,
        ...(quote.placesPositions?.length ? { labels: Array.from({length: 2}, (_, i) =>
          ({ name: null, formattedAddress: null, placeId: null, source: quote.placesPositions!.includes(i) ? "PLACES" : "UNKNOWN" })) } : {})},
      accountId: identity.accountId, generation, anonymous: {grossTotal: quote.breakdown.grossTotal, verified:true as const},
    };
    const received = this.validity(quote);
    this.controller?.abort();
    if (this.usable(quote, received)) this.publish({ intent, status:"quoted", quote, error:null, received });
    else this.publish({ intent, status:"ready", quote:null, error:null });
    return sameRoute ? "retained" : "restored";
  }
}
