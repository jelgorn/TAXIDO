import { requestRideOptions, type RideCategory, type RideOptions, type RideOptionsRequest } from "../../lib/api/ride-options.ts";

export type EstimateState = { scope: string; status: "idle" | "loading" | "ready" | "error"; result: RideOptions | null; selected: RideCategory | null; error: unknown };
export const initialEstimate: EstimateState = { scope: "", status: "idle", result: null, selected: null, error: null };
/** In-memory lifecycle owned by ExperienceProvider. An estimate stays until its route changes; the server verifies the price of every order. */
export class RideEstimates {
  private state = initialEstimate;
  private listeners = new Set<() => void>();
  private controller: AbortController | null = null;
  private generation = 0;
  private request: typeof requestRideOptions;
  constructor(request = requestRideOptions) { this.request = request; }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private publish(state: EstimateState) { this.state = state; this.listeners.forEach(listener => listener()); }
  invalidate = (scope: string) => {
    this.controller?.abort(); this.controller = null; this.generation++;
    this.publish({ ...initialEstimate, scope });
  };
  async load(scope: string, request: RideOptionsRequest) {
    this.invalidate(scope);
    const generation = this.generation, controller = new AbortController(); this.controller = controller;
    this.publish({ ...initialEstimate, scope, status: "loading" });
    try {
      const result = await this.request(request, controller.signal);
      if (generation !== this.generation || controller.signal.aborted) return;
      this.publish({ scope, status: "ready", result, selected: null, error: null });
    } catch (error) {
      if (generation === this.generation && !controller.signal.aborted) this.publish({ ...initialEstimate, scope, status: "error", error });
    }
  }
  select(scope: string, category: RideCategory) {
    if (this.state.scope !== scope || this.state.status !== "ready" || !this.state.result?.categories.some(option => option.category === category && option.grossTotal !== null)) return;
    this.publish({ ...this.state, selected: category });
  }
  selected(scope: string) {
    return this.state.scope === scope && this.state.status === "ready" && this.state.selected
      ? this.state.result?.categories.find(option => option.category === this.state.selected && option.grossTotal !== null) ?? null : null;
  }
}
