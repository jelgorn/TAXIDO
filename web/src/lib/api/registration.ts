/** Which secrets finish a registration. They belong to this tab only and are useless without the mailbox. */
export type RegistrationProof = { registrationToken: string; completionToken: string };
export type PendingRegistration = { email: string; registrationToken: string; expiresAt: string; completionToken?: string };

const key = "taxido.registration.v1";
const token = (value: unknown): value is string => typeof value === "string" && /^[A-Za-z0-9_-]{43}$/.test(value);

let memory: string | null = null, parsedFrom: string | null = null, parsed: PendingRegistration | null = null;
const listeners = new Set<() => void>();

function parse(raw: string | null): PendingRegistration | null {
  try {
    const value = JSON.parse(raw ?? "null");
    if (value && typeof value.email === "string" && token(value.registrationToken) && Date.parse(value.expiresAt) > Date.now())
      return { email: value.email, registrationToken: value.registrationToken, expiresAt: value.expiresAt,
        ...(token(value.completionToken) ? { completionToken: value.completionToken } : {}) };
  } catch {}
  return null;
}
/** Survives a reload, so that opening the mailbox in the same tab does not start the registration again. */
export const pendingRegistration = {
  subscribe(listener: () => void) {
    listeners.add(listener);
    return () => { listeners.delete(listener); };
  },
  snapshot(): PendingRegistration | null {
    let raw = memory;
    try { raw = window.sessionStorage.getItem(key); } catch {}
    if (raw !== parsedFrom) { parsedFrom = raw; parsed = parse(raw); }
    return parsed;
  },
  save(value: PendingRegistration | null) {
    memory = value && JSON.stringify(value);
    try {
      if (memory) window.sessionStorage.setItem(key, memory);
      else window.sessionStorage.removeItem(key);
    } catch {}
    listeners.forEach((listener) => listener());
  },
};
