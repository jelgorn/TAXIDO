const API_PREFIX = '/api/v1';
type Method = 'GET' | 'HEAD' | 'OPTIONS' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
export type CsrfHeader = { headerName: string; token: string };
export type RequestOptions = {
  method?: Method;
  body?: unknown;
  headers?: HeadersInit;
  signal?: AbortSignal;
  csrf?: CsrfHeader;
  expectedStatus?: number;
  onStatus?: (status: number) => void;
};

export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string) {
    super(message);
    this.name = 'ApiError';
  }
}

export class TransportError extends Error {
  constructor(readonly kind: 'request' | 'csrf' | 'network' | 'aborted' | 'protocol', message: string) {
    super(message);
    this.name = 'TransportError';
  }
}

function apiUrl(path: string): string {
  // Only literal path segments; encoded separators, dot segments, fragments and origins are rejected.
  if (!/^\/[A-Za-z0-9_-]+(?:\/[A-Za-z0-9_-]+)*(?:\?[^#\s\\]*)?$/.test(path)) {
    throw new TransportError('request', 'Očakáva sa relatívna cesta API.');
  }
  return `${API_PREFIX}${path}`;
}

function isApiError(value: unknown): value is { status: number; code: string; message: string } {
  return typeof value === 'object' && value !== null
    && 'status' in value && Number.isInteger(value.status)
    && 'code' in value && typeof value.code === 'string' && value.code.length > 0
    && 'message' in value && typeof value.message === 'string' && value.message.length > 0;
}

async function request<T>(path: string, options: RequestOptions, publicAuth: boolean): Promise<T | undefined> {
  const url = apiUrl(path);
  const pathname = path.split('?')[0];
  const method = options.method ?? 'GET';
  const unsafe = !['GET', 'HEAD', 'OPTIONS'].includes(method);
  if (publicAuth) {
    if (!['/auth/register', '/auth/verify-email', '/auth/verification/resend'].includes(path) || method !== 'POST' || options.csrf) {
      throw new TransportError('request', 'Verejný transport povoľuje iba registráciu a overenie emailu.');
    }
  } else if (pathname === '/auth' || pathname.startsWith('/auth/')) {
    throw new TransportError('request', 'Web používa cookie transport /web/auth.');
  }

  const headers = new Headers(options.headers);
  if (['authorization', 'proxy-authorization', 'cookie', 'x-xsrf-token'].some(name => headers.has(name))) {
    throw new TransportError('request', 'Prihlasovacie a CSRF hlavičky spravuje transport.');
  }
  headers.set('Accept', 'application/json');
  if (options.body !== undefined) {
    if (!unsafe) throw new TransportError('request', 'Čítanie API nesmie obsahovať telo.');
    headers.set('Content-Type', 'application/json');
  }
  if (unsafe && !publicAuth) {
    const csrf = options.csrf;
    if (!csrf?.token.trim() || !/^x-[a-z0-9-]+$/i.test(csrf.headerName)) {
      throw new TransportError('csrf', 'Mutácia vyžaduje aktuálny CSRF token.');
    }
    // I02 supplies metadata.headerName and the value of the named CSRF cookie after each rotation.
    headers.set(csrf.headerName, csrf.token);
  }

  try {
    const response = await fetch(url, {
      method, headers, credentials: publicAuth ? 'omit' : 'same-origin',
      signal: options.signal,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      redirect: 'error',
      cache: 'no-store',
    });
    if (response.ok && options.expectedStatus !== undefined && response.status !== options.expectedStatus) {
      throw new TransportError('protocol', 'API vrátilo neočakávaný stav odpovede.');
    }
    if (response.ok) options.onStatus?.(response.status);
    if (response.ok && (response.status === 204 || method === 'HEAD')) return undefined;
    const text = await response.text();
    let value: unknown;
    try { value = JSON.parse(text); }
    catch {
      if (response.ok) throw new TransportError('protocol', 'API nevrátilo platnú JSON odpoveď.');
    }
    if (!response.ok) {
      throw isApiError(value)
        ? new ApiError(response.status, value.code, value.message)
        : new ApiError(response.status, 'HTTP_ERROR', 'Požiadavku sa nepodarilo dokončiť.');
    }
    // This is a transport type, not runtime DTO validation. Features must validate their own contracts.
    return value as T;
  } catch (error) {
    if (error instanceof ApiError || error instanceof TransportError) throw error;
    if (options.signal?.aborted || (error instanceof Error && error.name === 'AbortError')) {
      throw new TransportError('aborted', 'Požiadavka bola zrušená.');
    }
    throw new TransportError('network', 'Spojenie so službou sa nepodarilo.');
  }
}

export function apiRequest<T = unknown>(path: string, options: RequestOptions = {}): Promise<T | undefined> {
  return request<T>(path, options, false);
}

export function publicAuthRequest<T = unknown>(
  path: '/auth/register' | '/auth/verify-email' | '/auth/verification/resend',
  options: Omit<RequestOptions, 'method' | 'csrf'> = {},
): Promise<T | undefined> {
  return request<T>(path, { ...options, method: 'POST' }, true);
}
