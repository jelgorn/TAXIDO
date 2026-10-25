import { apiRequest, ApiError, TransportError, type CsrfHeader, type RequestOptions } from '../../shared/api/http';

export type Role = 'CUSTOMER' | 'DRIVER' | 'ADMIN';
export type Identity = { accountId: string; email: string; roles: Role[] };
export type SessionState = {
  status: 'loading' | 'anonymous' | 'authenticated' | 'error' | 'logging-out';
  identity: Identity | null;
  issue: string | null;
  generation: number;
  logoutPending: boolean;
};

export function authMessage(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 401) return 'Email alebo heslo nie sú správne, prípadne účet nie je dostupný.';
    if (error.code === 'CSRF_INVALID') return 'Bezpečnostné overenie sa zmenilo. Skúste požiadavku znovu.';
    if (error.status === 403) return 'Na túto operáciu nemáte oprávnenie.';
    if (error.status === 429) return 'Príliš veľa pokusov. Počkajte a skúste to neskôr.';
    if (error.status === 400) return 'Skontrolujte email a heslo.';
  }
  if (error instanceof TransportError && error.kind === 'network') return 'Spojenie so službou sa nepodarilo. Skontrolujte pripojenie a skúste to znovu.';
  return 'Prihlásenie sa nepodarilo bezpečne overiť. Skúste to znovu.';
}

function unauthenticated(error: unknown) { return error instanceof ApiError && error.status === 401; }
function stale() { return new TransportError('aborted', 'Kontext účtu sa zmenil.'); }

function identity(value: unknown): Identity {
  if (typeof value !== 'object' || value === null || !('accountId' in value) || !('email' in value) || !('roles' in value)
    || typeof value.accountId !== 'string' || !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value.accountId)
    || typeof value.email !== 'string' || !value.email.includes('@') || value.email.length > 254
    || !Array.isArray(value.roles) || !value.roles.every(role => ['CUSTOMER', 'DRIVER', 'ADMIN'].includes(role))) {
    throw new TransportError('protocol', 'API nevrátilo platnú identitu.');
  }
  return { accountId: value.accountId, email: value.email, roles: [...new Set(value.roles)] as Role[] };
}

// Only this JS-readable cookie is read. Session/refresh credentials stay HttpOnly.
async function csrf(): Promise<CsrfHeader> {
  const metadata = await apiRequest('/web/auth/csrf');
  if (typeof metadata !== 'object' || metadata === null || !('headerName' in metadata) || !('cookieName' in metadata)
    || typeof metadata.headerName !== 'string' || !/^x-[a-z0-9-]+$/i.test(metadata.headerName)
    || typeof metadata.cookieName !== 'string' || !/^[A-Za-z0-9_-]+$/.test(metadata.cookieName)) {
    throw new TransportError('protocol', 'API nevrátilo platné CSRF metadata.');
  }
  const values = document.cookie.split(';').map(part => part.trim()).filter(part => part.startsWith(`${metadata.cookieName}=`));
  const token = values.length === 1 ? values[0].slice(metadata.cookieName.length + 1) : '';
  if (!token || !/^[A-Za-z0-9_-]+$/.test(token)) throw new TransportError('csrf', 'CSRF cookie nie je dostupná.');
  return { headerName: metadata.headerName, token };
}

export class AuthSession {
  private state: SessionState = { status: 'loading', identity: null, issue: null, generation: 0, logoutPending: false };
  private listeners = new Set<() => void>();
  private queue: Promise<unknown> = Promise.resolve();
  private bootstrapFlight?: Promise<void>;
  private refreshFlight?: Promise<void>;
  private controller = new AbortController();
  private version = 0;
  private channel?: BroadcastChannel;

  connect() {
    if (typeof BroadcastChannel !== 'undefined') {
      this.channel = new BroadcastChannel('taxido-auth');
      this.channel.onmessage = event => {
        if (event.data === 'changing') this.invalidate('loading');
        if (event.data === 'changed') void this.bootstrap();
      };
    }
    const revalidate = () => { if (!document.hidden) void this.bootstrap(); };
    const restored = (event: PageTransitionEvent) => { if (event.persisted) revalidate(); };
    window.addEventListener('focus', revalidate);
    window.addEventListener('pageshow', restored);
    return () => { this.channel?.close(); this.channel = undefined; window.removeEventListener('focus', revalidate); window.removeEventListener('pageshow', restored); };
  }

  getSnapshot = () => this.state;
  notifyIdentityChanged = () => { this.channel?.postMessage('changed'); };
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };

  private publish(patch: Partial<SessionState>) {
    this.state = { ...this.state, ...patch };
    this.listeners.forEach(listener => listener());
  }

  private invalidate(status: SessionState['status']) {
    this.bootstrapFlight = undefined;
    this.controller.abort();
    this.controller = new AbortController();
    this.publish({ status, identity: null, issue: null, generation: this.state.generation + 1 });
    return this.state.generation;
  }

  private assertCurrent(generation: number) { if (generation !== this.state.generation) throw stale(); }

  // Serialize cookie-writing operations; an older refresh must finish before logout/login writes cookies.
  private enqueue(task: () => Promise<void>) {
    const result = this.queue.catch(() => {}).then(() => navigator.locks
      ? navigator.locks.request('taxido-cookie-session', task) : task());
    this.queue = result;
    return result;
  }

  private async readIdentity() { return identity(await apiRequest('/web/auth/me')); }

  private async rotate() {
    await apiRequest('/web/auth/refresh', { method: 'POST', csrf: await csrf(), expectedStatus: 204 });
    await csrf();
    const verified = await this.readIdentity();
    this.version++;
    return verified;
  }

  bootstrap = (): Promise<void> => {
    if (this.bootstrapFlight) return this.bootstrapFlight;
    if (this.state.logoutPending) return this.logout();
    const hadIdentity = this.state.identity !== null;
    const generation = this.invalidate('loading');
    const flight = this.enqueue(async () => {
      try {
        this.assertCurrent(generation);
        await csrf();
        let verified: Identity;
        try { verified = await this.readIdentity(); }
        catch (error) { if (!unauthenticated(error)) throw error; verified = await this.rotate(); }
        this.assertCurrent(generation);
        this.publish({ status: 'authenticated', identity: verified });
      } catch (error) {
        if (generation !== this.state.generation) return;
        this.publish({ status: unauthenticated(error) ? 'anonymous' : 'error', identity: null,
          issue: unauthenticated(error) ? (hadIdentity ? 'Platnosť prihlásenia vypršala. Prihláste sa znovu.' : null) : authMessage(error) });
      }
    });
    this.bootstrapFlight = flight;
    void flight.finally(() => { if (this.bootstrapFlight === flight) this.bootstrapFlight = undefined; });
    return flight;
  };

  login = (email: string, password: string): Promise<void> => {
    if (this.state.logoutPending) return Promise.reject(new TransportError('request', 'Najprv dokončite odhlásenie.'));
    const generation = this.invalidate('loading');
    this.channel?.postMessage('changing');
    return this.enqueue(async () => {
      try {
        this.assertCurrent(generation);
        await apiRequest('/web/auth/login', { method: 'POST', body: { email, password }, csrf: await csrf(), expectedStatus: 204 });
        await csrf();
        const verified = await this.readIdentity();
        this.assertCurrent(generation);
        this.version++;
        this.publish({ status: 'authenticated', identity: verified });
      } catch (error) {
        if (generation === this.state.generation) this.publish({ status: 'anonymous', identity: null, issue: authMessage(error) });
        throw error;
      } finally {
        this.channel?.postMessage('changed');
      }
    });
  };

  logout = (): Promise<void> => {
    const generation = this.invalidate('logging-out');
    this.publish({ logoutPending: true });
    this.channel?.postMessage('changing');
    return this.enqueue(async () => {
      try {
        this.assertCurrent(generation);
        try { await apiRequest('/web/auth/logout', { method: 'POST', csrf: await csrf(), expectedStatus: 204 }); }
        catch (error) { if (!unauthenticated(error)) throw error; }
        this.assertCurrent(generation);
        this.publish({ status: 'anonymous', identity: null, logoutPending: false });
      } catch (error) {
        if (generation === this.state.generation) this.publish({ status: 'error', identity: null, issue: `Odhlásenie sa nepotvrdilo. ${authMessage(error)}` });
      } finally {
        this.channel?.postMessage('changed');
      }
    });
  };

  startGoogle = (intent: 'login' | 'link', password?: string, returnTo = '/prihlasenie'): Promise<void> => {
    const generation = this.state.generation;
    return this.enqueue(async () => {
      this.assertCurrent(generation);
      const result = await apiRequest(`/web/auth/google/${intent}`, { method: 'POST', csrf: await csrf(),
        body: intent === 'link' ? { password } : { returnTo } });
      this.assertCurrent(generation);
      if (typeof result !== 'object' || result === null || !('authorizationUrl' in result)
        || typeof result.authorizationUrl !== 'string' || !/^\/api\/v1\/web\/auth\/google\/authorize\?ticket=[A-Za-z0-9_-]{43}$/.test(result.authorizationUrl)) {
        throw new TransportError('protocol', 'Autorizačná cesta nie je platná.');
      }
      this.invalidate('loading');
      this.channel?.postMessage('changing');
      window.location.assign(result.authorizationUrl);
    });
  };

  unlinkGoogle = (password: string): Promise<void> => {
    const generation = this.state.generation;
    return this.enqueue(async () => {
      this.assertCurrent(generation);
      await apiRequest('/web/auth/google/unlink', { method: 'POST', csrf: await csrf(), body: { password }, expectedStatus: 204 });
      this.assertCurrent(generation);
      this.invalidate('loading');
      this.channel?.postMessage('changing');
    }).then(async () => { await this.bootstrap(); this.notifyIdentityChanged(); });
  };

  private refresh(generation: number, version: number): Promise<void> {
    this.assertCurrent(generation);
    if (version !== this.version) return Promise.resolve();
    if (this.refreshFlight) return this.refreshFlight;
    if (this.state.status !== 'authenticated') return Promise.reject(new ApiError(401, 'UNAUTHENTICATED', 'Prihláste sa.'));
    const previous = this.state.identity;
    this.publish({ status: 'loading', identity: null, issue: null });
    const flight = this.enqueue(async () => {
      try {
        this.assertCurrent(generation);
        // A different tab may have rotated while this operation waited for the browser lock.
        let verified: Identity;
        try { verified = await this.readIdentity(); this.version++; }
        catch (error) { if (!unauthenticated(error)) throw error; verified = await this.rotate(); }
        this.assertCurrent(generation);
        if (previous && (previous.accountId !== verified.accountId || previous.email !== verified.email
          || [...previous.roles].sort().join() !== [...verified.roles].sort().join())) this.invalidate('loading');
        this.publish({ status: 'authenticated', identity: verified });
      } catch (error) {
        if (generation === this.state.generation) this.publish({ status: unauthenticated(error) ? 'anonymous' : 'error', identity: null,
          issue: unauthenticated(error) ? 'Platnosť prihlásenia vypršala. Prihláste sa znovu.' : authMessage(error) });
        throw error;
      }
    });
    this.refreshFlight = flight;
    void flight.then(() => { if (this.refreshFlight === flight) this.refreshFlight = undefined; }, () => { if (this.refreshFlight === flight) this.refreshFlight = undefined; });
    return flight;
  }

  // Authenticated feature requests use this wrapper; raw auth endpoints never recurse through refresh.
  // Only GET/HEAD may be replayed, once, and only for the same server-confirmed account.
  request = async <T = unknown>(path: string, options: Omit<RequestOptions, 'csrf'> = {}): Promise<T | undefined> => {
    if (path.startsWith('/web/auth') && path !== '/web/auth/methods') throw new TransportError('request', 'Autentifikáciu spravuje session.');
    const account = this.state.identity;
    if (this.state.status !== 'authenticated' || !account) throw new ApiError(401, 'UNAUTHENTICATED', 'Prihláste sa.');
    const generation = this.state.generation;
    const version = this.version;
    const safe = ['GET', 'HEAD'].includes(options.method ?? 'GET');
    const signal = AbortSignal.any([this.controller.signal, ...(options.signal ? [options.signal] : [])]);
    const send = async () => {
      const header = safe ? undefined : await csrf();
      this.assertCurrent(generation);
      return apiRequest<T>(path, { ...options, signal, csrf: header });
    };
    let result: T | undefined;
    try { result = await send(); }
    catch (error) {
      if (unauthenticated(error)) {
        await this.refresh(generation, version);
        this.assertCurrent(generation);
        if (!safe) throw error;
        if (this.state.identity?.accountId !== account.accountId) throw stale();
        try { result = await send(); }
        catch (retryError) {
          this.assertCurrent(generation);
          if (unauthenticated(retryError)) {
            this.invalidate('anonymous');
            this.publish({ issue: 'Platnosť prihlásenia vypršala. Prihláste sa znovu.' });
          }
          throw retryError;
        }
      } else {
        // Never replay a CSRF-rejected business command. The next explicit attempt gets fresh metadata.
        throw error;
      }
    }
    this.assertCurrent(generation);
    if (this.state.status !== 'authenticated' || this.state.identity?.accountId !== account.accountId) throw stale();
    return result;
  };
}
