import type { RegistrationProof } from "./registration";
import { ApiError, ReadOwnerError, spring, type Identity, type ResourceReadGuard } from "./client.ts";

export type SessionStatus = "loading" | "anonymous" | "authenticated" | "refreshing" | "expired" | "unavailable" | "logging-out";
export type SessionState = { status: SessionStatus; identity: Identity | null; generation: number };
type Transport = Pick<typeof spring, "restore" | "login" | "logout" | "refresh" | "get">;
export const initialSession: SessionState = { status: "loading", identity: null, generation: 0 };

/** One browser session owner. Credentials remain in Spring's HttpOnly cookies. */
export class WebSession {
  private state = initialSession;
  private principal: Identity | null = null;
  private listeners = new Set<() => void>();
  private flight: Promise<void> | null = null;
  private requestFollowup: (() => void) | null = null;
  private loginGeneration: number | null = null;
  private credentialRevision = 0;
  private availabilityRevision = 0;
  private blocked = false;
  private retryAfter = 0;
  private api: Transport;
  private announce: (kind: "changed" | "logout") => void;
  constructor(api: Transport = spring, announce: (kind: "changed" | "logout") => void = () => {}) {
    this.api = api;
    this.announce = announce;
  }
  snapshot = () => this.state;
  get accessRevision() { return this.credentialRevision; }
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };
  private publish(status: SessionStatus, identity: Identity | null = null, generation = this.state.generation) {
    if (status === this.state.status && identity === this.state.identity && generation === this.state.generation) return;
    this.state = { status, identity, generation };
    this.listeners.forEach((listener) => listener());
  }
  private begin(status: SessionStatus) {
    this.flight = null;
    this.requestFollowup = null;
    this.loginGeneration = null;
    this.principal = null;
    this.retryAfter = 0;
    const generation = this.state.generation + 1;
    this.publish(status, null, generation);
    return generation;
  }
  private confirm(identity: Identity | null) {
    const previous = this.principal;
    const changed = previous?.accountId !== identity?.accountId ||
      previous?.roles.slice().sort().join() !== identity?.roles.slice().sort().join();
    const status = identity ? "authenticated" : previous || this.state.status === "expired" ? "expired" : "anonymous";
    const sameIdentity = !changed && previous?.email === identity?.email;
    this.principal = sameIdentity ? previous : identity;
    this.publish(status, this.principal, this.state.generation + Number(changed));
  }
  private failure(error: unknown, generation: number) {
    if (generation !== this.state.generation) return;
    if (error instanceof ApiError && error.status === 401) {
      this.begin("expired");
    } else {
      this.availabilityRevision++;
      if (error instanceof ApiError && error.retryAfterMs !== undefined)
        this.retryAfter = Math.max(this.retryAfter, Date.now() + error.retryAfterMs);
      this.publish("unavailable");
    }
  }
  private check(verify: boolean, recheck = false, failedRevision?: string | null, followup = false): Promise<void> {
    if (this.blocked || this.loginGeneration !== null || this.state.status === "expired") return Promise.resolve();
    if (this.flight) {
      if (verify) this.requestFollowup?.();
      return this.flight;
    }
    if (Date.now() < this.retryAfter) return Promise.resolve();
    const generation = this.state.generation;
    const availability = this.availabilityRevision;
    const current = () => generation === this.state.generation && availability === this.availabilityRevision && !this.blocked;
    const rotate = async (recheckOwner: boolean, failed?: string | null) => {
      const identity = await this.api.refresh(current, recheckOwner, failed);
      if (current()) {
        this.credentialRevision++;
        // Realtime cursors belong to the access session even when the account stays the same.
        this.listeners.forEach(listener => listener());
      }
      return identity;
    };
    let requested = false;
    let transportFailed = false;
    this.requestFollowup = followup ? null : () => { requested = true; };
    const task = Promise.resolve().then(async () => {
      if (!current()) return;
      const identity = verify ? await this.api.restore(current, () => rotate(true)) : await rotate(recheck, failedRevision);
      if (current()) this.confirm(identity);
    }).catch((error) => {
      if (!current()) return;
      transportFailed = error instanceof ApiError && error.status === 0 && error.code === "NETWORK_UNAVAILABLE";
      this.failure(error, generation);
    }).finally(() => {
      if (this.flight !== task) return;
      this.flight = null;
      this.requestFollowup = null;
      if (requested && transportFailed && this.state.status === "unavailable")
        return this.check(true, false, undefined, true);
    });
    this.flight = task;
    // Keep an established owner while cookies are rechecked. Owner-checked reads and
    // writes still require fresh server authorization under the cookie lock.
    if (!verify && !this.principal) this.publish("refreshing");
    return task;
  }
  restore = () => this.check(true);
  refresh = () => this.check(false);
  retryUnavailable = () => this.flight || this.state.status === "unavailable" ? this.restore() : Promise.resolve();
  canRetryLogout = () => this.blocked && this.state.status === "unavailable";
  async login(email: string, password: string, proof?: RegistrationProof) {
    this.blocked = false;
    const generation = this.begin("loading");
    this.loginGeneration = generation;
    try {
      const identity = await this.api.login(email, password, () => generation === this.state.generation, proof);
      if (generation !== this.state.generation) throw new ApiError(0, "SESSION_CHANGED");
      this.principal = identity;
      this.publish("authenticated", identity);
      this.announce("changed");
    } catch (error) {
      this.failure(error, generation);
      throw error;
    } finally {
      if (this.loginGeneration === generation) this.loginGeneration = null;
    }
  }
  async logout() {
    this.blocked = true;
    const generation = this.begin("logging-out");
    this.announce("logout");
    try {
      await this.api.logout();
      if (generation === this.state.generation) this.publish("anonymous");
    } catch (error) {
      // An uncertain logout never silently restores the old account. Explicit retry is required.
      this.failure(error, generation);
      throw error;
    }
  }
  async get(path: string, signal?: AbortSignal, noContent = false, accountId = this.state.identity?.accountId, guard?: ResourceReadGuard, eventCursor?: string) {
    const { generation, identity, status } = this.state;
    const availability = this.availabilityRevision;
    if (status !== "authenticated" || !identity?.roles.includes("CUSTOMER"))
      throw new ApiError(403, "CUSTOMER_REQUIRED");
    if (identity.accountId !== accountId) throw new ApiError(0, "STALE_SESSION");
    const current = () => generation === this.state.generation && availability === this.availabilityRevision &&
      this.state.status === "authenticated" && this.state.identity?.accountId === identity.accountId;
    const assertCurrent = () => {
      signal?.throwIfAborted();
      if (!current()) throw new ApiError(0, this.state.status === "unavailable" ? "SESSION_UNAVAILABLE" : "STALE_SESSION");
    };
    const read = async (retry: boolean) => {
      assertCurrent();
      let revision = this.credentialRevision;
      const onRead = () => { revision = this.credentialRevision; };
      try {
        const result = await this.api.get(path, signal, noContent, { accountId: identity.accountId, current, onRead, guard, eventCursor });
        assertCurrent();
        return result;
      } catch (error) {
        assertCurrent();
        if (error instanceof ReadOwnerError && error.code === "SESSION_CHANGED") {
          this.external("changed");
          throw new ApiError(0, "STALE_SESSION");
        }
        if (error instanceof ApiError && error.status === 401) {
          if (!retry) {
            if (this.flight) await this.flight;
            assertCurrent();
            if (revision === this.credentialRevision) await this.check(false, error instanceof ReadOwnerError, error.refreshRevision);
            assertCurrent();
            return read(true);
          }
          if (revision === this.credentialRevision) this.failure(error, generation);
        } else if (error instanceof ReadOwnerError) {
          this.failure(error, generation);
        }
        throw error;
      }
    };
    return read(false);
  }
  external(kind: unknown) {
    if (kind !== "logout" && kind !== "changed") return;
    this.blocked = kind === "logout";
    this.begin(this.blocked ? "anonymous" : "loading");
    if (!this.blocked) void this.restore();
  }
}

let channel: BroadcastChannel | undefined;
export const session = new WebSession(spring, (kind) => channel?.postMessage(kind));
let connections = 0;
export function connectSession() {
  connections++;
  if (connections === 1) {
    if (typeof BroadcastChannel !== "undefined") {
      channel = new BroadcastChannel("taxido-web-session");
      channel.onmessage = (event) => session.external(event.data);
    }
    void session.restore();
    window.addEventListener("focus", session.restore);
    window.addEventListener("online", session.retryUnavailable);
  }
  return () => {
    if (--connections === 0) {
      channel?.close();
      channel = undefined;
      window.removeEventListener("focus", session.restore);
      window.removeEventListener("online", session.retryUnavailable);
    }
  };
}

export const sessionMessages: Record<SessionStatus, string> = {
  loading: "Overujeme prihlásenie…", anonymous: "Prihláste sa do svojho účtu.",
  authenticated: "", refreshing: "Obnovujeme prihlásenie…", expired: "Platnosť prihlásenia vypršala.",
  unavailable: "Server nie je dostupný. Skúste to znova.", "logging-out": "Odhlasujeme…",
};
