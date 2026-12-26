import type { PendingRegistration, RegistrationProof } from "./registration";
import { feedback, rateLimitedText } from "../feedback.ts";
/** Contracts: WebIdentityController, IdentityController, PasswordResetController.
 * No bearer credentials, cookie rewriting, or automatic mutation replay. */
export type Identity = {
  accountId: string;
  email: string;
  roles: ("CUSTOMER" | "DRIVER" | "ADMIN")[];
};
export class ApiError extends Error {
  status: number;
  code: string;
  retryAfterMs?: number;
  refreshRevision?: string | null;
  correlationId?: string;
  static fromResponse(response: Response, code: string) {
    const error = new ApiError(response.status, code);
    const id = response.headers.get("X-Correlation-ID") ?? response.headers.get("X-Request-ID");
    if (id && /^(?:[a-f0-9]{16,64}|[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})$/i.test(id)) {
      error.correlationId = id;
      if (response.status >= 500) console.warn("TAXIDO API response", { status: response.status, correlationId: id });
    }
    return error;
  }
  constructor(status: number, code: string) {
    super(code);
    this.name = "ApiError";
    this.status = status;
    this.code = code;
  }
}
export async function readContractJson(response: Response): Promise<unknown> {
  const body = await response.text();
  const value: unknown = JSON.parse(body);
  const pending = [value];
  let decodedMembers = 0;
  while (pending.length) {
    const member = pending.pop();
    if (!member || typeof member !== "object") continue;
    const children = Object.values(member);
    if (!Array.isArray(member)) decodedMembers += children.length;
    for (const child of children) pending.push(child);
  }
  let wireMembers = 0;
  // Match complete strings so that escaped quotes inside values cannot look like keys.
  for (const match of body.matchAll(/"(?:[^"\\]|\\.)*"(\s*:)?/g))
    if (match[1]) wireMembers++;
  if (wireMembers !== decodedMembers) throw new ApiError(502, "INVALID_RESPONSE");
  return value;
}
export class ReadOwnerError extends ApiError {
  constructor(error: unknown) {
    super(error instanceof ApiError ? error.status : 502, error instanceof ApiError ? error.code : "INVALID_IDENTITY");
    if (error instanceof ApiError) {
      this.retryAfterMs = error.retryAfterMs;
      this.correlationId = error.correlationId;
    }
  }
}
export type ResourceReadGuard = <T>(read: () => Promise<T>) => Promise<T>;
type ReadOwner = { accountId: string; current: () => boolean; onRead: () => void; guard?: ResourceReadGuard; eventCursor?: string };
const refreshRevisionKey = "taxido.web-refresh-revision.v1";
function sharedRefreshRevision(): string | null | undefined {
  if (typeof window === "undefined" || !navigator.locks) return undefined;
  try {
    const value = window.localStorage.getItem(refreshRevisionKey);
    return value === null || /^[\da-f-]{36}$/.test(value) ? value : undefined;
  } catch {
    return undefined;
  }
}
function recordSharedRefresh() {
  if (typeof window === "undefined" || !navigator.locks) return;
  // This is a coordination hint only. Spring still verifies the cookie and owner.
  try { window.localStorage.setItem(refreshRevisionKey, crypto.randomUUID()); } catch {}
}
const refreshAttemptKey = "taxido.web-refresh-attempt.v1";
let refreshAttempt: string | null = null;
/** Secret of the rotation in progress. The refresh cookie is single-use, so when its response is lost only the
 * same secret lets this browser repeat it; a stolen cookie alone still ends the session. It signs nobody in. */
function currentRefreshAttempt(): string {
  try {
    const stored = window.localStorage.getItem(refreshAttemptKey);
    if (stored && /^[A-Za-z0-9_-]{43}$/.test(stored)) return stored;
  } catch {}
  refreshAttempt ??= btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(32))))
    .replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
  try { window.localStorage.setItem(refreshAttemptKey, refreshAttempt); } catch {}
  return refreshAttempt;
}
function finishRefreshAttempt() {
  refreshAttempt = null;
  try { window.localStorage.removeItem(refreshAttemptKey); } catch {}
}
export function identityFrom(value: unknown): Identity {
  if (!value || typeof value !== "object")
    throw new ApiError(502, "INVALID_IDENTITY");
  const data = value as Record<string, unknown>;
  if (
    typeof data.accountId !== "string" ||
    !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(
      data.accountId,
    ) ||
    typeof data.email !== "string" ||
    !data.email.includes("@") ||
    !Array.isArray(data.roles) ||
    data.roles.length === 0 ||
    new Set(data.roles).size !== data.roles.length ||
    !data.roles.every((role) => role === "CUSTOMER" || role === "DRIVER" || role === "ADMIN")
  )
    throw new ApiError(502, "INVALID_IDENTITY");
  return { accountId: data.accountId, email: data.email, roles: [...data.roles] };
}
type Transport = { fetch: typeof fetch; cookie: () => string };
export class SpringClient {
  private transport: Transport;
  private queue: Promise<unknown> = Promise.resolve();
  private refreshing: Promise<Identity> | null = null;
  constructor(
    transport: Transport = {
      fetch: (...args) => fetch(...args),
      cookie: () => document.cookie,
    },
  ) {
    this.transport = transport;
  }
  private async response(
    path: string,
    init: RequestInit = {},
    expected: number | readonly number[] = 200,
  ) {
    if (!path.startsWith("/api/v1/")) throw new ApiError(0, "INVALID_API_PATH");
    let response: Response;
    try {
      response = await this.transport.fetch(path, {
        ...init,
        signal: init.signal ? AbortSignal.any([init.signal, AbortSignal.timeout(15_000)]) : AbortSignal.timeout(15_000),
        credentials: "same-origin",
        cache: "no-store",
        redirect: "error",
        headers: { Accept: "application/json", ...init.headers },
      });
    } catch {
      throw new ApiError(0, "NETWORK_UNAVAILABLE");
    }
    if (
      typeof expected === "number"
        ? response.status !== expected
        : !expected.includes(response.status)
    ) {
      let code = "UNEXPECTED_RESPONSE";
      try {
        const data: unknown = await response.json();
        if (
          data &&
          typeof data === "object" &&
          "code" in data &&
          typeof data.code === "string" &&
          /^[A-Z0-9_]+$/.test(data.code)
        )
          code = data.code;
      } catch {}
      const error = ApiError.fromResponse(response, code);
      const retry = response.headers.get("Retry-After");
      if (retry) {
        const delay = /^\d+$/.test(retry) ? Number(retry) * 1000 : Date.parse(retry) - Date.now();
        if (Number.isFinite(delay) && delay >= 0) error.retryAfterMs = delay;
      }
      throw error;
    }
    return response;
  }
  private async csrf() {
    const data: unknown = await (
      await this.response("/api/v1/web/auth/csrf")
    ).json();
    if (
      !data ||
      typeof data !== "object" ||
      !("headerName" in data) ||
      !("cookieName" in data) ||
      data.headerName !== "X-XSRF-TOKEN" ||
      typeof data.cookieName !== "string" ||
      !/^[A-Za-z0-9_-]+$/.test(data.cookieName)
    )
      throw new ApiError(502, "INVALID_CSRF_METADATA");
    const cookies = this.transport
      .cookie()
      .split(";")
      .map((item) => item.trim())
      .filter((item) => item.startsWith(data.cookieName + "="));
    if (cookies.length !== 1) throw new ApiError(0, "CSRF_COOKIE_UNAVAILABLE");
    let token: string;
    try {
      token = decodeURIComponent(cookies[0].slice(data.cookieName.length + 1));
    } catch {
      throw new ApiError(0, "INVALID_CSRF_COOKIE");
    }
    if (!token || /[\r\n\s]/.test(token))
      throw new ApiError(0, "INVALID_CSRF_COOKIE");
    return { [data.headerName]: token };
  }
  private serial<T>(action: () => Promise<T>): Promise<T> {
    const run = async (): Promise<T> => {
      if (typeof navigator !== "undefined" && navigator.locks)
        return await navigator.locks.request(
          "taxido:web-session",
          async () => await action(),
        );
      return await action();
    };
    const result = this.queue.then(run, run);
    this.queue = result.catch(() => undefined);
    return result;
  }
  private async read<T>(action: () => Promise<T>, signal?: AbortSignal): Promise<T> {
    if (typeof navigator !== "undefined" && navigator.locks)
      return await navigator.locks.request("taxido:web-session", { mode: "shared", signal }, action);
    return this.serial(action);
  }
  async mutate(
    path: string,
    body: unknown,
    expected: number | readonly number[],
    method: "POST" | "PATCH" = "POST",
    options: { current?: () => boolean; signal?: AbortSignal; idempotencyKey?: string; refreshAttempt?: string; beforeSend?: () => void } = {},
  ) {
    if (options.idempotencyKey !== undefined && (path !== "/api/v1/payment-intents" && !/^\/api\/v1\/admin\/operations\/rides\/[0-9a-fA-F-]{36}\/actions$/.test(path) && !/^\/api\/v1\/payment-intents\/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\/reconcile$/.test(path) || method !== "POST" || !/^[A-Za-z0-9_-]{16,128}$/.test(options.idempotencyKey)))
      throw new ApiError(0, "INVALID_IDEMPOTENCY_KEY");
    const headers = await this.csrf();
    if (options.current && !options.current()) throw new ApiError(0, "SESSION_CHANGED");
    const payload = body === undefined ? undefined : JSON.stringify(body);
    if (options.beforeSend) {
      options.beforeSend();
      if (options.current && !options.current()) throw new ApiError(0, "SESSION_CHANGED");
    }
    return this.response(
      path,
      {
        method,
        signal: options.signal,
        headers: { ...headers, "Content-Type": "application/json", ...(options.idempotencyKey === undefined ? {} : { "Idempotency-Key": options.idempotencyKey }),
          ...(options.refreshAttempt === undefined ? {} : { "X-Refresh-Attempt": options.refreshAttempt }) },
        ...(payload === undefined ? {} : { body: payload }),
      },
      expected,
    );
  }
  ownedMutation(path: string, body: unknown, expected: number | readonly number[], method: "POST" | "PATCH", accountId: string, current: () => boolean, signal: AbortSignal, idempotencyKey?: string, beforeSend?: () => void) {
    return this.serial(async () => {
      if (!current()) throw new ApiError(0, "SESSION_CHANGED");
      // Check the cookie's actual owner inside the same lock used by login/logout/refresh.
      const identity = await this.me();
      if (!current() || identity.accountId !== accountId || !identity.roles.includes("CUSTOMER"))
        throw new ApiError(0, "SESSION_CHANGED");
      const response = await this.mutate(path, body, expected, method, { current, signal, idempotencyKey, beforeSend });
      if (!current()) throw new ApiError(0, "SESSION_CHANGED");
      return response;
    });
  }
  /** Server-side RBAC decides; the browser only carries the session cookie. */
  async operations(path: string, signal?: AbortSignal): Promise<unknown> {
    return readContractJson(await this.response(`/api/v1/admin/operations${path}`, { signal }));
  }
  operationsAction(bookingId: string, body: unknown, idempotencyKey: string) {
    return this.serial(async () => readContractJson(await this.mutate(
      `/api/v1/admin/operations/rides/${encodeURIComponent(bookingId)}/actions`, body, 200, "POST", { idempotencyKey })));
  }
  async me(signal?: AbortSignal) {
    return identityFrom(
      await readContractJson(await this.response("/api/v1/web/auth/me", { signal })),
    );
  }
  /** With a proof this is the end of a registration: the server creates the account and signs it in like a login. */
  login(email: string, password: string, current: () => boolean = () => true, proof?: RegistrationProof) {
    return this.serial(async () => {
      await this.mutate(proof ? "/api/v1/web/auth/registration/complete" : "/api/v1/web/auth/login",
        { ...proof, email, password }, 204, "POST", { current });
      await this.csrf();
      return this.me();
    });
  }
  logout() {
    return this.serial(async () => {
      await this.mutate("/api/v1/web/auth/logout", undefined, 204);
    });
  }
  refresh(current: () => boolean = () => true, recheck = false, failedRevision?: string | null) {
    if (this.refreshing) return this.refreshing;
    this.refreshing = this.serial(async () => {
      if (!current()) throw new ApiError(0, "SESSION_CHANGED");
      const revision = sharedRefreshRevision();
      if (recheck || typeof revision === "string" && failedRevision !== undefined && failedRevision !== revision) {
        try {
          return await this.me();
        } catch (error) {
          if (!(error instanceof ApiError) || error.status !== 401) throw error;
        }
      }
      try {
        await this.mutate("/api/v1/web/auth/refresh", undefined, 204, "POST", { current, refreshAttempt: currentRefreshAttempt() });
      } catch (error) {
        if (error instanceof ApiError && error.status === 401) finishRefreshAttempt();
        throw error;
      }
      finishRefreshAttempt();
      recordSharedRefresh();
      if (!current()) throw new ApiError(0, "SESSION_CHANGED");
      await this.csrf();
      if (!current()) throw new ApiError(0, "SESSION_CHANGED");
      return this.me();
    }).finally(() => {
      this.refreshing = null;
    });
    return this.refreshing;
  }
  async restore(current: () => boolean = () => true, recover = () => this.refresh(current, true)) {
    try {
      return await this.read(() => this.me());
    } catch (error) {
      if (!(error instanceof ApiError) || error.status !== 401) throw error;
      try {
        return await recover();
      } catch (refreshError) {
        if (refreshError instanceof ApiError && refreshError.status === 401)
          return null;
        throw refreshError;
      }
    }
  }
  async startRegistration(email: string): Promise<PendingRegistration> {
    const started = await readContractJson(await this.mutate("/api/v1/auth/registration", { email }, 202)) as Partial<PendingRegistration>;
    if (!started || !secret(started.registrationToken) || Number.isNaN(Date.parse(String(started.expiresAt))))
      throw new ApiError(502, "INVALID_RESPONSE");
    return { email, registrationToken: started.registrationToken, expiresAt: String(started.expiresAt) };
  }
  async resendCode({ registrationToken, email }: PendingRegistration) {
    await this.mutate("/api/v1/auth/registration/resend", { registrationToken, email }, 202);
  }
  async verifyEmail({ registrationToken, email }: PendingRegistration, code: string): Promise<string> {
    const verified = await readContractJson(await this.mutate("/api/v1/auth/registration/verify",
      { registrationToken, email, code }, 200)) as { completionToken?: unknown };
    if (!verified || !secret(verified.completionToken)) throw new ApiError(502, "INVALID_RESPONSE");
    return verified.completionToken;
  }
  async requestPasswordReset(email: string) {
    await this.mutate(
      "/api/v1/web/auth/password-reset/request",
      { email },
      202,
    );
  }
  confirmPasswordReset(token: string, newPassword: string) {
    if (!/^[A-Za-z0-9_-]{43}$/.test(token))
      return Promise.reject(new ApiError(0, "RESET_TOKEN_REQUIRED"));
    return this.serial(async () => {
      await this.mutate(
        "/api/v1/web/auth/password-reset/confirm",
        { token, newPassword },
        204,
      );
    });
  }
  async beginGoogle() {
    const capability: unknown = await (
      await this.response("/api/v1/web/auth/google")
    ).json();
    if (
      !capability ||
      typeof capability !== "object" ||
      !("enabled" in capability) ||
      capability.enabled !== true
    )
      throw new ApiError(503, "GOOGLE_UNAVAILABLE");
    const data: unknown = await (
      await this.mutate(
        "/api/v1/web/auth/google/login",
        { returnTo: "/prihlasenie" },
        200,
      )
    ).json();
    if (
      !data ||
      typeof data !== "object" ||
      !("authorizationUrl" in data) ||
      typeof data.authorizationUrl !== "string" ||
      !/^\/api\/v1\/web\/auth\/google\/authorize\?ticket=[A-Za-z0-9_-]{43}$/.test(
        data.authorizationUrl,
      )
    )
      throw new ApiError(502, "INVALID_AUTHORIZATION_URL");
    return data.authorizationUrl;
  }
  async get(path: string, signal?: AbortSignal, noContent = false, owner?: ReadOwner) {
    if (!owner) return this.readResource(path, signal, noContent);
    return this.read(async () => {
      const current = () => {
        signal?.throwIfAborted();
        if (!owner.current()) throw new ApiError(0, "STALE_SESSION");
      };
      current();
      owner.onRead();
      const revision = sharedRefreshRevision();
      let identity: Identity;
      try {
        identity = await this.me(signal);
      } catch (error) {
        throw new ReadOwnerError(error);
      }
      current();
      if (identity.accountId !== owner.accountId || !identity.roles.includes("CUSTOMER"))
        throw new ReadOwnerError(new ApiError(0, "SESSION_CHANGED"));
      try {
        const read = () => this.readResource(path, signal, noContent, owner.eventCursor);
        return await (owner.guard ? owner.guard(read) : read());
      } catch (error) {
        if (error instanceof ApiError && error.status === 401) error.refreshRevision = revision;
        throw error;
      }
    }, signal);
  }
  private async readResource(path: string, signal?: AbortSignal, noContent = false, eventCursor?: string) {
    if (eventCursor !== undefined && (!/^[A-Za-z0-9_-]{66}$/.test(eventCursor) ||
        !/^\/api\/v1\/realtime\/customer\/active-v2\/events\/[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(path)))
      throw new ApiError(400, "INVALID_REQUEST");
    if(noContent && !/^\/api\/v1\/bookings\/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\/driver-location$/.test(path)) throw new ApiError(0,"INVALID_API_PATH");
    const response=await this.response(path, { signal, headers:eventCursor ? {"X-Realtime-Cursor":eventCursor} : undefined },noContent?[200,204]:200);
    if(response.status===204)return null;
    const value=await readContractJson(response);
    if(noContent && value===null)throw new ApiError(502,"INVALID_RESPONSE");
    return value;
  }
}
const secret = (value: unknown): value is string => typeof value === "string" && /^[A-Za-z0-9_-]{43}$/.test(value);
export const spring = new SpringClient();
export function apiMessage(error: unknown) {
  if (!(error instanceof ApiError))
    return "Požiadavku sa nepodarilo dokončiť. Skúste to znova.";
  if (error.code === "RESET_TOKEN_REQUIRED")
    return "Otvorte odkaz na obnovu hesla z emailu. Platný token zatiaľ chýba.";
  if (error.code === "GOOGLE_UNAVAILABLE")
    return "Prihlásenie cez Google zatiaľ nie je na serveri nakonfigurované.";
  if (error.code === "INVALID_VERIFICATION")
    return feedback.codeRejected.text;
  if (error.code === "INVALID_REGISTRATION")
    return feedback.registrationRejected.text;
  if (error.code === "EMAIL_ALREADY_REGISTERED")
    return feedback.alreadyRegistered.text;
  if (error.code === "INVALID_RESET")
    return feedback.resetRejected.text;
  if (error.code === "UNAUTHENTICATED" || error.code === "INVALID_REFRESH")
    return feedback.sessionExpired.text;
  if (error.status === 401)
    return feedback.loginRejected.text;
  if (error.status === 403)
    return feedback.forbidden.text;
  if (error.status === 429)
    return rateLimitedText(error.retryAfterMs);
  if (error.status === 0 && typeof navigator !== "undefined" && navigator.onLine === false)
    return feedback.offline.text;
  if (error.status >= 500 || error.status === 0)
    return feedback.unavailable.text;
  return "Požiadavku sa nepodarilo dokončiť. Skontrolujte údaje a skúste to znova.";
}
