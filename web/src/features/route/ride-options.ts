import { requestRideOptions, type RideCategory, type RideOptions, type RideOptionsRequest } from "../../lib/api/ride-options.ts";

export type EstimateState = { scope: string; status: "idle" | "loading" | "ready" | "expired" | "error"; result: RideOptions | null; selected: RideCategory | null; error: unknown; validUntil: number };
export const initialEstimate: EstimateState = { scope: "", status: "idle", result: null, selected: null, error: null, validUntil: 0 };
/** In-memory lifecycle owned by ExperienceProvider, following the existing session-store convention. */
export class RideEstimates {
  private state = initialEstimate;
  private listeners = new Set<() => void>();
  private controller: AbortController | null = null;
  private generation = 0;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private request: typeof requestRideOptions;
  private now: () => number;
  constructor(request = requestRideOptions, now = Date.now) { this.request = request; this.now = now; }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private publish(state: EstimateState) { this.state = state; this.listeners.forEach(listener => listener()); }
  invalidate = (scope: string) => {
    this.controller?.abort(); this.controller = null; this.generation++; clearTimeout(this.timer);
    this.publish({ ...initialEstimate, scope });
  };
  async load(scope: string, request: RideOptionsRequest) {
    this.invalidate(scope);
    const generation = this.generation, controller = new AbortController(); this.controller = controller;
    this.publish({ ...initialEstimate, scope, status: "loading" });
    try {
      const result = await this.request(request, controller.signal);
      if (generation !== this.generation || controller.signal.aborted) return;
      const now = this.now();
      const validUntil = Math.min(Date.parse(result.expiresAt), now + Date.parse(result.expiresAt) - Date.parse(result.calculatedAt));
      if (validUntil <= now) { this.markExpired(); return; }
      this.publish({ scope, status: "ready", result, selected: null, error: null, validUntil });
      this.timer = setTimeout(() => { if (generation === this.generation) this.markExpired(); }, validUntil - now);
    } catch (error) {
      if (generation === this.generation && !controller.signal.aborted) this.publish({ ...initialEstimate, scope, status: "error", error });
    }
  }
  expire = () => {
    if (this.state.status === "ready" && this.now() >= this.state.validUntil) this.markExpired();
  };
  private markExpired() { clearTimeout(this.timer); this.publish({ ...initialEstimate, scope: this.state.scope, status: "expired" }); }
  select(scope: string, category: RideCategory) {
    this.expire();
    if (this.state.scope !== scope || this.state.status !== "ready" || !this.state.result?.categories.some(option => option.category === category && option.grossTotal !== null)) return;
    this.publish({ ...this.state, selected: category });
  }
  selected(scope: string) {
    this.expire();
    return this.state.scope === scope && this.state.status === "ready" && this.state.selected
      ? this.state.result?.categories.find(option => option.category === this.state.selected && option.grossTotal !== null) ?? null : null;
  }
}
