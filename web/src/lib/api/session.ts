import { ApiError, spring, type Identity } from "./client.ts";

export type SessionStatus = "loading" | "anonymous" | "authenticated" | "refreshing" | "expired" | "unavailable" | "logging-out";
export type SessionState = { status: SessionStatus; identity: Identity | null; generation: number };
type Transport = Pick<typeof spring, "restore" | "login" | "logout" | "refresh" | "get">;
export const initialSession: SessionState = { status: "loading", identity: null, generation: 0 };

/** One browser session owner. Credentials remain in Spring's HttpOnly cookies. */
export class WebSession {
  private state = initialSession;
  private listeners = new Set<() => void>();
  private flight: Promise<void> | null = null;
  private blocked = false;
  private api: Transport;
  private announce: (kind: "changed" | "logout") => void;
  constructor(api: Transport = spring, announce: (kind: "changed" | "logout") => void = () => {}) {
    this.api = api;
    this.announce = announce;
  }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };
  private publish(status: SessionStatus, identity: Identity | null = null, generation = this.state.generation) {
    this.state = { status, identity, generation };
    this.listeners.forEach((listener) => listener());
  }
  private begin(status: SessionStatus) {
    this.flight = null;
    this.publish(status, null, this.state.generation + 1);
    return this.state.generation;
  }
  private failure(error: unknown, generation: number) {
    if (generation !== this.state.generation) return;
    this.publish(error instanceof ApiError && error.status === 401 ? "expired" : "unavailable");
  }
  restore = () => {
    if (this.blocked) return Promise.resolve();
    if (this.flight) return this.flight;
    if (this.state.status === "authenticated") return this.refresh();
    const generation = this.begin("loading");
    const task = this.api.restore(() => generation === this.state.generation && !this.blocked).then((identity) => {
      if (generation === this.state.generation) this.publish(identity ? "authenticated" : "anonymous", identity);
    }).catch((error) => this.failure(error, generation));
    this.flight = task;
    void task.finally(() => { if (this.flight === task) this.flight = null; });
    return task;
  };
  async login(email: string, password: string) {
    this.blocked = false;
    const generation = this.begin("loading");
    try {
      const identity = await this.api.login(email, password);
      if (generation !== this.state.generation) throw new ApiError(0, "SESSION_CHANGED");
      this.publish("authenticated", identity);
      this.announce("changed");
    } catch (error) {
      this.failure(error, generation);
      throw error;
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
  refresh = () => {
    if (this.blocked) return Promise.resolve();
    if (this.flight) return this.flight;
    const generation = this.begin("refreshing");
    const task = this.api.refresh(() => generation === this.state.generation && !this.blocked).then((identity) => {
      if (generation === this.state.generation) this.publish("authenticated", identity);
    }).catch((error) => this.failure(error, generation));
    this.flight = task;
    void task.finally(() => { if (this.flight === task) this.flight = null; });
    return task;
  };
  async get(path: string, signal?: AbortSignal, noContent = false) {
    const generation = this.state.generation;
    const accountId = this.state.identity?.accountId;
    try {
      const result = await this.api.get(path, signal, noContent);
      if (generation !== this.state.generation) throw new ApiError(0, "SESSION_CHANGED");
      return result;
    } catch (error) {
      if (generation !== this.state.generation) throw new ApiError(0, "SESSION_CHANGED");
      if (!(error instanceof ApiError) || error.status !== 401) throw error;
      await this.refresh();
      if (this.state.status !== "authenticated" || this.state.identity?.accountId !== accountId) throw error;
      const refreshed = this.state.generation;
      let result: unknown;
      try { result = await this.api.get(path, signal, noContent); } // At most one safe GET retry.
      catch (retryError) {
        if (retryError instanceof ApiError && retryError.status === 401) this.failure(retryError, refreshed);
        throw retryError;
      }
      if (refreshed !== this.state.generation) throw new ApiError(0, "SESSION_CHANGED");
      return result;
    }
  }
  external(kind: unknown) {
    if (kind !== "logout" && kind !== "changed") return;
    this.blocked = kind === "logout";
    this.begin("anonymous");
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
  }
  return () => {
    if (--connections === 0) {
      channel?.close();
      channel = undefined;
      window.removeEventListener("focus", session.restore);
    }
  };
}

export const sessionMessages: Record<SessionStatus, string> = {
  loading: "Overujeme prihlásenie…", anonymous: "Prihláste sa do svojho účtu.",
  authenticated: "", refreshing: "Obnovujeme prihlásenie…", expired: "Platnosť prihlásenia vypršala.",
  unavailable: "Server nie je dostupný. Skúste to znova.", "logging-out": "Odhlasujeme…",
};
