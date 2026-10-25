import type { AuthSession } from '../auth/session';
import { ApiError, TransportError } from '../../shared/api/http';

export type ProfileFields = { firstName: string; lastName: string; phoneNumber: string; preferredLanguage: string };
export type CustomerProfile = ProfileFields & { customerId: string; accountId: string; createdAt: string; updatedAt: string };
export const emptyProfile: ProfileFields = { firstName: '', lastName: '', phoneNumber: '', preferredLanguage: 'sk' };
export const profileKeys = ['firstName', 'lastName', 'phoneNumber', 'preferredLanguage'] as const;

export function validateProfile(fields: ProfileFields): Partial<Record<keyof ProfileFields, string>> {
  const errors: Partial<Record<keyof ProfileFields, string>> = {};
  for (const key of ['firstName', 'lastName'] as const) {
    if (!fields[key].trim()) errors[key] = key === 'firstName' ? 'Zadajte meno.' : 'Zadajte priezvisko.';
    else if (fields[key].trim().length > 100 || /\p{Cc}/u.test(fields[key])) errors[key] = 'Použite najviac 100 znakov bez riadiacich znakov.';
  }
  // Match the API's E.164 syntax; this does not verify a number or parse national formats.
  if (!/^\+[1-9][0-9]{6,14}$/.test(fields.phoneNumber.trim())) errors.phoneNumber = 'Zadajte medzinárodné číslo, napríklad +421905123456, bez medzier.';
  if (!['sk', 'en'].includes(fields.preferredLanguage)) errors.preferredLanguage = 'Vyberte slovenčinu alebo angličtinu.';
  return errors;
}

export function profileBody(fields: ProfileFields, previous: CustomerProfile | null): Partial<ProfileFields> {
  const body: Partial<ProfileFields> = {};
  for (const key of profileKeys) {
    const value = key === 'preferredLanguage' ? fields[key] : fields[key].trim();
    if (!previous || value !== previous[key]) body[key] = value;
  }
  return body;
}

function parseProfile(value: unknown, accountId: string): CustomerProfile {
  const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
  if (typeof value !== 'object' || value === null || !('accountId' in value) || value.accountId !== accountId
    || !('customerId' in value) || typeof value.customerId !== 'string' || !uuid.test(value.customerId)
    || !('firstName' in value) || typeof value.firstName !== 'string'
    || !('lastName' in value) || typeof value.lastName !== 'string'
    || !('phoneNumber' in value) || typeof value.phoneNumber !== 'string'
    || !('preferredLanguage' in value) || typeof value.preferredLanguage !== 'string'
    || !('createdAt' in value) || typeof value.createdAt !== 'string' || !Number.isFinite(Date.parse(value.createdAt))
    || !('updatedAt' in value) || typeof value.updatedAt !== 'string' || !Number.isFinite(Date.parse(value.updatedAt))
    || Object.keys(validateProfile(value as ProfileFields)).length) {
    throw new TransportError('protocol', 'Služba nevrátila platný zákaznícky profil.');
  }
  return { customerId: value.customerId, accountId, firstName: value.firstName, lastName: value.lastName,
    phoneNumber: value.phoneNumber, preferredLanguage: value.preferredLanguage, createdAt: value.createdAt, updatedAt: value.updatedAt };
}

// Non-personal recovery marker survives a same-account refresh that unmounts the protected page.
// No draft, contact data or credentials are retained here or in browser storage.
const reviews = new WeakMap<AuthSession, { accountId: string; generation: number }>();
export function needsProfileReview(session: AuthSession): boolean {
  const marker = reviews.get(session);
  const state = session.getSnapshot();
  return marker?.accountId === state.identity?.accountId && marker?.generation === state.generation;
}

function requestSignal(signal: AbortSignal) { return AbortSignal.any([signal, AbortSignal.timeout(15_000)]); }

// Share only an in-flight read across a temporary guard unmount, never a cached profile.
const reads = new WeakMap<AuthSession, { accountId: string; generation: number; promise: Promise<CustomerProfile | null> }>();
export async function getProfile(session: AuthSession, accountId: string, signal: AbortSignal): Promise<CustomerProfile | null> {
  if (signal.aborted) throw new TransportError('aborted', 'Požiadavka bola zrušená.');
  const generation = session.getSnapshot().generation;
  const pending = reads.get(session);
  if (pending?.accountId === accountId && pending.generation === generation) return pending.promise;
  // A same-account refresh temporarily unmounts RequireRole. Let the session finish its one
  // authorized read retry (including a terminal 401); account/logout invalidation still aborts it.
  // The page ignores results after its own unmount and this read is bounded by the deadline.
  const promise = session.request('/customers/me', { signal: AbortSignal.timeout(15_000), expectedStatus: 200 })
    .then(value => parseProfile(value, accountId)).catch(error => {
      if (error instanceof ApiError && error.status === 404 && error.code === 'CUSTOMER_NOT_FOUND') return null;
      throw error;
    });
  const flight = { accountId, generation, promise };
  reads.set(session, flight);
  try { return await promise; }
  finally { if (reads.get(session) === flight) reads.delete(session); }
}

export async function saveProfile(session: AuthSession, accountId: string, fields: ProfileFields, previous: CustomerProfile | null, signal: AbortSignal): Promise<CustomerProfile> {
  if (Object.keys(validateProfile(fields)).length) throw new TransportError('request', 'Skontrolujte údaje profilu.');
  reviews.set(session, { accountId, generation: session.getSnapshot().generation });
  const result = await session.request('/customers/me', { method: previous ? 'PATCH' : 'POST',
    body: profileBody(fields, previous), signal: requestSignal(signal), ...(previous ? { expectedStatus: 200 } : {}) });
  const profile = parseProfile(result, accountId);
  reviews.delete(session);
  return profile;
}

export function profileMessage(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 401) return 'Platnosť prihlásenia sa zmenila. Overte svoj účet a skontrolujte aktuálny profil.';
    if (error.code === 'CSRF_INVALID') return 'Bezpečnostné overenie sa zmenilo. Uloženie sme nezopakovali.';
    if (error.status === 403) return 'Na zákaznícky profil nemáte oprávnenie.';
    if (error.status === 400) return 'Služba údaje odmietla. Skontrolujte meno, priezvisko, telefón a jazyk.';
    if (error.status === 404 && error.code === 'CUSTOMER_NOT_FOUND') return 'Profil už nie je dostupný. Načítajte jeho aktuálny stav.';
    if (error.status === 404) return 'Služba profilu nebola nájdená.';
    if (error.status === 409) return 'Profil sa nepodarilo uložiť pre konflikt. Skontrolujte aktuálne údaje zo servera.';
  }
  return 'Služba profilu nie je dostupná alebo sa spojenie prerušilo. Skúste načítať aktuálny stav.';
}
