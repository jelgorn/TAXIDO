import { ApiError, readContractJson } from "../../lib/api/client.ts";
import { customerApi } from "../../lib/api/customer-profile.ts";
import { customerFrames } from "../../lib/api/customer-stream.ts";
import { locationFrom, type DriverLocation } from "../../lib/api/driver-location.ts";
import { session, type WebSession } from "../../lib/api/session.ts";
import { CustomerProjection } from "./customer-projection.ts";

const enabled = process.env.NEXT_PUBLIC_CUSTOMER_SSE_ENABLED === "true";

// All customer screens in this document share one stream and one retry deadline.
export class CustomerRealtime {
  private owner: WebSession;
  private listeners = new Set<() => void>();
  private locationListeners = new Set<() => void>();
  private projection: CustomerProjection | null = null;
  private controller: AbortController | null = null;
  private timer?: ReturnType<typeof setTimeout>;
  private key = "";
  private sessionKey = "";
  private denied = false;
  private flight = false;
  private healthy = false;
  private failures = 0;
  private notBefore = 0;
  private serverRetryAt = 0;
  private needsSnapshot = true;
  private revision = 0;
  private connected = false;
  private selection: {owner: object; id: string; assignment?: string} | null = null;
  private streamBinding = "";
  private switchAfter = 0;
  private switchDelay = 2000;
  private suppressed = "";
  private accountFirst = true;
  private point: DriverLocation | null = null;
  private observedAt = -Infinity;
  private expiry?: ReturnType<typeof setTimeout>;
  private expiresElapsed = 0;
  readonly trackingEnabled: boolean;
  private reads: Promise<void> = Promise.resolve();

  read<T>(operation: () => Promise<T>): Promise<T> {
    const next = this.reads.then(operation);
    this.reads = next.then(() => {}, () => {});
    return next;
  }

  constructor(owner = session, trackingEnabled = process.env.NEXT_PUBLIC_CUSTOMER_TRACKING_SSE_ENABLED === "true") {
    this.owner = owner;
    this.trackingEnabled = trackingEnabled;
  }
  snapshot = () => ({healthy:this.healthy, revision:this.revision, active:this.healthy ? this.projection?.snapshot()?.active : null});
  location(owner: object) {
    const state = this.owner.snapshot();
    return this.selection?.owner === owner && this.point && state.status === "authenticated" &&
      this.key === state.generation + "/" + state.identity?.accountId + "/" + this.owner.accessRevision &&
      document.visibilityState === "visible" && performance.now() < this.expiresElapsed &&
      Date.now() < Date.parse(this.point.expiresAt) ? this.point : null;
  }

  track(owner: object, id: string | null, assignment?: string) {
    if (!this.trackingEnabled || (id === null && this.selection?.owner !== owner) ||
        (this.selection?.owner === owner && this.selection.id === id && this.selection.assignment === assignment)) return;
    this.selection = id ? {owner, id, assignment} : null;
    this.suppressed = "";
    this.clearPoint();
    if (!this.accountFirst && (this.streamBinding || this.binding())) this.closeForSwitch();
  }

  private binding() {
    const assignment = this.projection?.snapshot()?.active.bookings
      .find(row => row.booking.bookingId === this.selection?.id)?.assignment;
    if (!assignment) return "";
    const drivers = assignment.driverId + ":" + assignment.vehicle.vehicleId;
    if (this.selection?.assignment && drivers !== this.selection.assignment) return "";
    const binding = assignment.bookingId + "/" + drivers;
    return binding === this.suppressed ? "" : binding;
  }

  private clearPoint() {
    clearTimeout(this.expiry);
    if (this.point) { this.point = null; this.locationListeners.forEach(fn => fn()); }
  }

  private switchStream() {
    if (this.accountFirst || this.binding() === this.streamBinding) return;
    this.clearPoint();
    this.closeForSwitch();
  }

  private closeForSwitch() {
    // The fleet applies its reconnect limiter even to intentional changes of stream scope.
    this.notBefore = Math.max(this.notBefore, this.switchAfter);
    this.controller?.abort();
  }
  get retryAt() { return this.serverRetryAt; }
  subscribe = (fn: () => void) => { this.listeners.add(fn); return () => { this.listeners.delete(fn); }; };
  subscribeLocation = (fn: () => void) => { this.locationListeners.add(fn); return () => { this.locationListeners.delete(fn); }; };
  private notify() { for (const listener of this.listeners) listener(); }
  observeRest() {
    this.projection?.observeRest();
    if (!this.healthy) this.needsSnapshot = true;
  }

  connect() {
    if (this.connected) throw Error("Customer realtime already connected");
    this.connected = true;
    const sync = () => {
      const state = this.owner.snapshot();
      const identity = state.status === "authenticated" && state.identity?.roles.includes("CUSTOMER")
        ? state.generation + "/" + state.identity.accountId : "";
      if (identity && identity !== this.sessionKey) {
        this.sessionKey = identity;
        this.serverRetryAt = this.notBefore = this.failures = 0;
        this.switchAfter = 0;
        this.switchDelay = 2000;
        this.denied = false;
        this.suppressed = "";
      }
      const key = this.connected && identity && document.visibilityState === "visible" ? identity + "/" + this.owner.accessRevision : "";
      if (key === this.key) return;
      clearTimeout(this.timer);
      this.key = key;
      this.controller?.abort();
      this.accountFirst = true;
      this.clearPoint();
      this.projection?.observeRest();
      this.projection = null;
      this.needsSnapshot = true;
      this.healthy = false;
      this.revision++;
      this.notify();
      // Defer admission so a StrictMode setup/cleanup cycle cannot open a socket.
      if (key) queueMicrotask(() => this.schedule());
    };
    const off = this.owner.subscribe(sync);
    document.addEventListener("visibilitychange", sync);
    sync();
    return () => {
      this.connected = false;
      off();
      document.removeEventListener("visibilitychange", sync);
      sync();
    };
  }

  private schedule() {
    clearTimeout(this.timer);
    if (!this.key || this.flight || this.denied) return;
    const delay = this.notBefore - Date.now();
    if (delay > 0) {
      this.timer = setTimeout(() => this.schedule(), Math.min(delay, 2147483647));
      return;
    }
    void this.run();
  }

  private async run() {
    const account = this.owner.snapshot().identity?.accountId;
    if (!account || !this.key || this.flight) return;
    this.flight = true;
    const controller = new AbortController();
    this.controller = controller;
    const {signal} = controller;
    const check = () => signal.throwIfAborted();
    let binding = "";
    let opened = false;
    try {
      if (!this.projection) {
        const profile = await this.read(() => customerApi.get(this.owner, account, signal));
        check();
        if (!profile) throw new ApiError(404, "CUSTOMER_NOT_FOUND");
        this.projection = new CustomerProjection(profile.customerId);
      }
      const projection = this.projection;
      const bootstrapping = this.needsSnapshot || !projection.snapshot();
      if (bootstrapping) {
        await this.read(() => projection.bootstrap(() => this.owner.get("/api/v1/realtime/customer/active-v2/snapshot", signal, false, account)));
        check();
        this.needsSnapshot = false;
      }
      binding = this.accountFirst ? "" : this.binding();
      this.streamBinding = binding;
      this.observedAt = -Infinity;
      const wall = Date.now(), elapsed = performance.now();
      this.switchAfter = wall + this.switchDelay;
      for await (const frame of customerFrames(projection.snapshot()!.cursor, signal, binding.split("/")[0] || undefined, fetch, () => {
        check();
        if (this.needsSnapshot) throw new ApiError(409, "RESYNC_REQUIRED");
        opened = true;
        this.switchAfter = Date.now() + this.switchDelay;
        if (!this.healthy || bootstrapping) {
          this.healthy = true;
          this.revision++;
          this.notify();
        }
        this.accountFirst = false;
        this.switchStream();
      })) {
        check();
        if (frame.event === "location.latest") {
          if (!binding || this.binding() !== binding || frame.cursor !== null)
            throw new ApiError(502, "INVALID_REALTIME_FRAME");
          const value = await readContractJson(new Response(frame.data));
          check();
          const now = Math.max(Date.now(), wall + performance.now() - elapsed);
          const point = locationFrom(value, now, true);
          const observed = Date.parse(point.observedAt), ttl = Math.min(45000, Date.parse(point.expiresAt) - now);
          if (observed <= this.observedAt || ttl <= 0) continue;
          this.observedAt = observed;
          this.point = point;
          this.expiresElapsed = performance.now() + ttl;
          clearTimeout(this.expiry);
          this.expiry = setTimeout(() => { if (this.point === point) this.clearPoint(); }, ttl);
          this.locationListeners.forEach(fn => fn());
          continue;
        }
        if (frame.event === "resync-required") {
          this.clearPoint();
          this.accountFirst = true;
          this.needsSnapshot = true;
          this.failures = Math.min(5, this.failures + 1);
          const wait = this.failures === 1 ? 0 : Math.min(120000, 10000 * 2 ** (this.failures - 1));
          this.notBefore = Math.max(this.notBefore, this.switchAfter, Date.now() + wait);
          this.healthy = false;
          this.notify();
          return;
        }
        const previous = projection.snapshot();
        await this.read(() => projection.apply(frame, (id, token) => this.owner.get("/api/v1/realtime/customer/active-v2/events/" + id,
          signal, false, account, undefined, token)));
        check();
        this.switchStream();
        if (previous?.historyGeneration !== projection.snapshot()?.historyGeneration) {
          this.failures = 0;
          this.revision++;
          this.notify();
        }
      }
    } catch (error) {
      if (!signal.aborted) {
        this.clearPoint();
        // Backpressure before admission cannot invalidate the account checkpoint.
        this.accountFirst = !binding || opened || !(error instanceof ApiError && [429,503].includes(error.status));
        if (binding && !opened && error instanceof ApiError && (error.status === 404 ||
            error.status === 409 && ["RIDE_TRACKING_INACTIVE", "TRACKING_CAPABILITY_REQUIRED"].includes(error.code))) {
          this.suppressed = binding;
          this.notBefore = Math.max(this.notBefore, this.switchAfter, Date.now() + (error.retryAfterMs ?? 0));
          return;
        }
        this.healthy = false;
        if (!(error instanceof ApiError) || ![0,429,503].includes(error.status)) this.needsSnapshot = true;
        this.failures = Math.min(5, this.failures + 1);
        const backoff = Math.min(120000, 10000 * 2 ** (this.failures - 1));
        this.serverRetryAt = Math.max(this.serverRetryAt, Date.now() + (error instanceof ApiError ? error.retryAfterMs ?? 0 : 0));
        if (error instanceof ApiError && error.status === 429)
          this.switchDelay = Math.max(this.switchDelay, error.retryAfterMs ?? 0);
        this.notBefore = Math.max(this.serverRetryAt, Date.now() + backoff + Math.floor(Math.random() * 1500));
        this.notify();
        if (error instanceof ApiError && error.status === 401) await this.owner.refresh();
        if (!signal.aborted && error instanceof ApiError && (error.status === 403 || !opened && error.status === 404))
          this.denied = true;
      }
    } finally {
      controller.abort();
      this.streamBinding = "";
      this.controller = null;
      this.flight = false;
      this.schedule();
    }
  }
}

export const customerRealtime = enabled ? new CustomerRealtime() : null;
