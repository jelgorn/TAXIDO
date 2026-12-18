import { ApiError } from "../../lib/api/client.ts";
import type { QuoteRequest } from "../../lib/api/contracts.ts";
import { session, type WebSession } from "../../lib/api/session.ts";
import { requestQuote, type PriceQuote } from "../../lib/api/quotes.ts";
import { rideOptionsRequest, type RideOption, type RideOptions, type RoutePoints } from "../../lib/api/ride-options.ts";

export type PendingRideIntent = { id: string; revision: number; request: QuoteRequest; operationalRequest?: RoutePoints; anonymous: { grossTotal: number; expiresAt: string; verified?: true }; accountId: string | null; generation: number };
type State = { intent: PendingRideIntent | null; status: "empty" | "login" | "ready" | "loading" | "quoted" | "expired" | "error" | "accepted"; quote: PriceQuote | null; error: unknown; validUntil?: number };
export const emptyCheckout: State = { intent: null, status: "empty", quote: null, error: null };
/** One in-memory handoff capability. Every unexpected session transition destroys it. */
export class PendingRide {
  private state = emptyCheckout;
  private listeners = new Set<() => void>();
  private controller: AbortController | null = null;
  private loginGeneration: number | null = null;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private owner: WebSession;
  private api: typeof requestQuote;
  private now: () => number;
  constructor(owner = session, api = requestQuote, now = Date.now) { this.owner = owner; this.api = api; this.now = now; }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private publish(state: State) { this.state = state; this.listeners.forEach(listener => listener()); }
  clear = () => { this.controller?.abort(); this.controller = null; clearTimeout(this.timer); this.loginGeneration = null; this.publish(emptyCheckout); };
  start(request: QuoteRequest, revision: number, option: RideOption, estimate: RideOptions) {
    this.clear(); const s = this.owner.snapshot();
    if (option.grossTotal === null || option.category !== request.vehicleCategory || Date.parse(estimate.expiresAt) <= this.now()
      || !["anonymous", "authenticated"].includes(s.status) || (s.identity && !s.identity.roles.includes("CUSTOMER"))) throw new ApiError(403, "CUSTOMER_REQUIRED");
    const intent: PendingRideIntent = { id: crypto.randomUUID(), revision, request: { ...rideOptionsRequest(request), serviceType: "TAXI", vehicleCategory: request.vehicleCategory, ...(request.labels ? {labels: structuredClone(request.labels)} : {}) },
      operationalRequest: estimate.route.operationalRequest,
      anonymous: { grossTotal: option.grossTotal, expiresAt: estimate.expiresAt }, accountId: s.identity?.accountId ?? null, generation: s.generation };
    this.publish({ intent, status: intent.accountId ? "ready" : "login", quote: null, error: null });
  }
  observeSession = () => {
    const intent = this.state.intent; if (!intent) return false;
    const s = this.owner.snapshot();
    const expectedLogin = this.loginGeneration === s.generation && (s.status === "loading"
      || (s.status === "authenticated" && !!s.identity?.roles.includes("CUSTOMER")));
    if (s.generation === intent.generation && s.status === "unavailable") {
      this.expire();
      if (this.state.status === "loading") {
        this.controller?.abort();
        this.publish({ ...this.state, status: "ready" });
      }
      return true;
    }
    if (expectedLogin || (s.generation === intent.generation && (intent.accountId
      ? s.status === "authenticated" && s.identity?.accountId === intent.accountId && s.identity.roles.includes("CUSTOMER")
      : s.status === "anonymous"))) {
      this.expire();
      return true;
    }
    this.clear(); return false;
  };
  async login(email: string, password: string) {
    const intent = this.state.intent;
    if (!intent || intent.accountId || this.loginGeneration !== null) throw new ApiError(0, "RIDE_INTENT_REQUIRED");
    this.loginGeneration = this.owner.snapshot().generation + 1;
    const generation = this.loginGeneration;
    try {
      await this.owner.login(email, password); const s = this.owner.snapshot();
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
  expire = () => {
    if (this.state.validUntil !== undefined && this.now() >= this.state.validUntil) this.markExpired();
  };
  private markExpired() { clearTimeout(this.timer); this.publish({ ...this.state, status: "expired", quote: null, validUntil: undefined }); }
  async calculate() {
    if (this.owner.snapshot().status !== "authenticated" || this.state.status === "loading" || this.state.quote || !this.observeSession()) return;
    const intent = this.state.intent!; if (!intent.accountId) return;
    this.controller?.abort(); clearTimeout(this.timer); const controller = new AbortController(); this.controller = controller;
    const current = () => this.state.intent === intent && !controller.signal.aborted && this.owner.snapshot().generation === intent.generation
      && this.owner.snapshot().status === "authenticated" && this.owner.snapshot().identity?.accountId === intent.accountId;
    this.publish({ intent, status: "loading", quote: null, error: null });
    try {
      const quote = await this.api(intent.request, intent.accountId, current, controller.signal);
      if (!current()) return;
      const now = this.now();
      const validUntil = Math.min(Date.parse(quote.expiresAt), now + Date.parse(quote.expiresAt) - Date.parse(quote.createdAt));
      if (validUntil <= now || Date.parse(quote.createdAt) > now + 5000) { this.publish({ intent, status: "expired", quote: null, error: null }); return; }
      this.publish({ intent, status: "quoted", quote, error: null, validUntil });
      this.timer = setTimeout(() => this.markExpired(), validUntil - now);
    } catch (error) {
      if (!current()) return;
      if (error instanceof ApiError && error.code === "SESSION_CHANGED") { this.clear(); this.owner.external("changed"); return; }
      this.publish({ intent, status: "error", quote: null, error });
    }
  }
  accept() {
    this.expire();
    if (this.owner.snapshot().status === "authenticated" && this.observeSession() && this.state.status === "quoted")
      this.publish({ ...this.state, status: "accepted" });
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
        ...(quote.placesPositions?.length ? { labels: Array.from({length: (quote.route.request.stops?.length ?? 0) + 2}, (_, i) =>
          ({ name: null, formattedAddress: null, placeId: null, source: quote.placesPositions!.includes(i) ? "PLACES" : "UNKNOWN" })) } : {})},
      accountId: identity.accountId, generation, anonymous: {grossTotal: quote.breakdown.grossTotal, expiresAt: quote.expiresAt, verified:true as const},
    };
    const now = this.now();
    const validUntil = Math.min(Date.parse(quote.expiresAt), now + Date.parse(quote.expiresAt) - Date.parse(quote.createdAt));
    this.controller?.abort();
    clearTimeout(this.timer);
    if (validUntil <= now || Date.parse(quote.createdAt) > now + 5000) this.publish({ intent, status:"expired", quote:null, error:null });
    else {
      this.publish({ intent, status:"quoted", quote, error:null, validUntil });
      this.timer = setTimeout(() => this.markExpired(), validUntil - now);
    }
    return sameRoute ? "retained" : "restored";
  }
}
