import { ApiError } from "../../lib/api/client.ts";
import { customerApi } from "../../lib/api/customer-profile.ts";
import { customerFrames } from "../../lib/api/customer-stream.ts";
import { session, type WebSession } from "../../lib/api/session.ts";
import { CustomerProjection } from "./customer-projection.ts";

const enabled = process.env.NEXT_PUBLIC_CUSTOMER_SSE_ENABLED === "true";

// All customer screens in this document share one stream and one retry deadline.
export class CustomerRealtime {
  private owner: WebSession;
  private listeners = new Set<() => void>();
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
  private reads: Promise<void> = Promise.resolve();

  read<T>(operation: () => Promise<T>): Promise<T> {
    const next = this.reads.then(operation);
    this.reads = next.then(() => {}, () => {});
    return next;
  }

  constructor(owner = session) { this.owner = owner; }
  snapshot = () => ({healthy:this.healthy, revision:this.revision, active:this.healthy ? this.projection?.snapshot()?.active : null});
  get retryAt() { return this.serverRetryAt; }
  subscribe = (fn: () => void) => { this.listeners.add(fn); return () => { this.listeners.delete(fn); }; };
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
        this.denied = false;
      }
      const key = this.connected && identity && document.visibilityState === "visible" ? identity + "/" + this.owner.accessRevision : "";
      if (key === this.key) return;
      clearTimeout(this.timer);
      this.key = key;
      this.controller?.abort();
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
    try {
      if (!this.projection) {
        const profile = await this.read(() => customerApi.get(this.owner, account, signal));
        check();
        if (!profile) throw new ApiError(404, "CUSTOMER_NOT_FOUND");
        this.projection = new CustomerProjection(profile.customerId);
      }
      const projection = this.projection;
      if (this.needsSnapshot || !projection.snapshot()) {
        await this.read(() => projection.bootstrap(() => this.owner.get("/api/v1/realtime/customer/active-v2/snapshot", signal, false, account)));
        check();
        this.needsSnapshot = false;
      }
      for await (const frame of customerFrames(projection.snapshot()!.cursor, signal, undefined, fetch, () => {
        check();
        if (this.needsSnapshot) throw new ApiError(409, "RESYNC_REQUIRED");
        this.healthy = true;
        this.revision++;
        this.notify();
      })) {
        check();
        const previous = projection.snapshot();
        await this.read(() => projection.apply(frame, (id, token) => this.owner.get("/api/v1/realtime/customer/active-v2/events/" + id,
          signal, false, account, undefined, token)));
        check();
        if (previous?.historyGeneration !== projection.snapshot()?.historyGeneration) {
          this.failures = 0;
          this.revision++;
          this.notify();
        }
      }
    } catch (error) {
      if (!signal.aborted) {
        this.healthy = false;
        if (!(error instanceof ApiError) || ![0,429,503].includes(error.status)) this.needsSnapshot = true;
        this.failures = Math.min(5, this.failures + 1);
        const backoff = Math.min(120000, 10000 * 2 ** (this.failures - 1));
        this.serverRetryAt = Math.max(this.serverRetryAt, Date.now() + (error instanceof ApiError ? error.retryAfterMs ?? 0 : 0));
        this.notBefore = Math.max(this.serverRetryAt, Date.now() + backoff + Math.floor(Math.random() * 1500));
        this.notify();
        if (error instanceof ApiError && error.status === 401) await this.owner.refresh();
        if (!signal.aborted && error instanceof ApiError && [403,404].includes(error.status)) this.denied = true;
      }
    } finally {
      controller.abort();
      this.controller = null;
      this.flight = false;
      this.schedule();
    }
  }
}

export const customerRealtime = enabled ? new CustomerRealtime() : null;
