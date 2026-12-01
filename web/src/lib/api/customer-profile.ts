import { ApiError, spring } from "./client.ts";
import { session, type WebSession } from "./session.ts";
import type { CustomerCreate, CustomerPatch, CustomerProfile } from "./contracts.ts";

const path = "/api/v1/customers/me";
const fields = ["firstName", "lastName", "phoneNumber", "preferredLanguage"] as const;
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const phone = /^\+[1-9][0-9]{6,14}$/;
// Java String.strip / Character.isWhitespace, including Unicode names.
const strip = (value: string) => value.replace(/^[\u0009-\u000d\u001c-\u0020\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]+|[\u0009-\u000d\u001c-\u0020\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]+$/g, "");
const name = (value: unknown): value is string => typeof value === "string" && strip(value).length > 0 && value.length <= 100 && !/\p{Cc}/u.test(value);
function instant(value: unknown): value is string {
  return typeof value === "string" && /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(value) &&
    Number.isFinite(Date.parse(value)) && new Date(value).toISOString().slice(0, 19) === value.slice(0, 19);
}
export function profileFrom(value: unknown, accountId: string): CustomerProfile {
  if (!value || typeof value !== "object") throw new ApiError(502, "INVALID_PROFILE");
  const d = value as Record<string, unknown>;
  if (typeof d.customerId !== "string" || !uuid.test(d.customerId) || typeof d.accountId !== "string" || !uuid.test(d.accountId) ||
    d.accountId !== accountId || !name(d.firstName) || !name(d.lastName) || typeof d.phoneNumber !== "string" || !phone.test(d.phoneNumber) ||
    !["sk", "en"].includes(d.preferredLanguage as string) || !instant(d.createdAt) || !instant(d.updatedAt))
    throw new ApiError(502, "INVALID_PROFILE");
  return { customerId: d.customerId, accountId: d.accountId, firstName: d.firstName, lastName: d.lastName,
    phoneNumber: d.phoneNumber, preferredLanguage: d.preferredLanguage as "sk" | "en", createdAt: d.createdAt, updatedAt: d.updatedAt };
}
export function profileInput(draft: CustomerCreate): CustomerCreate {
  const firstName = strip(draft.firstName), lastName = strip(draft.lastName), phoneNumber = strip(draft.phoneNumber);
  if (!name(firstName) || !name(lastName)) throw new ApiError(400, "PROFILE_NAME");
  if (!phone.test(phoneNumber)) throw new ApiError(400, "PROFILE_PHONE");
  if (draft.preferredLanguage !== "sk" && draft.preferredLanguage !== "en") throw new ApiError(400, "PROFILE_LANGUAGE");
  return { firstName, lastName, phoneNumber, preferredLanguage: draft.preferredLanguage };
}
export function profileChanges(profile: CustomerProfile, input: CustomerCreate): CustomerPatch {
  const changes: CustomerPatch = {};
  for (const field of fields) if (profile[field] !== input[field]) Object.assign(changes, { [field]: input[field] });
  return changes;
}
export const customerApi = {
  get: async (owner: WebSession, accountId: string, signal: AbortSignal) => {
    try { return profileFrom(await owner.get(path, signal, false, accountId), accountId); }
    catch (error) {
      if (error instanceof ApiError && error.status === 404 && error.code === "CUSTOMER_NOT_FOUND") return null;
      throw error;
    }
  },
  save: async (body: CustomerCreate | CustomerPatch, create: boolean, accountId: string, current: () => boolean, signal: AbortSignal) => {
    const response = await spring.ownedMutation(path, body, create ? [200, 201] : 200, create ? "POST" : "PATCH", accountId, current, signal);
    const profile = profileFrom(await response.json(), accountId);
    if (!current()) throw new ApiError(0, "SESSION_CHANGED");
    return profile;
  },
};
type Status = "loading" | "missing" | "ready" | "saving" | "saved" | "invalid" | "error" | "uncertain" | "forbidden";
type ProfileState = { status: Status; profile: CustomerProfile | null; draft: CustomerCreate; message: string };
const blank = (): CustomerCreate => ({ firstName: "", lastName: "", phoneNumber: "", preferredLanguage: "sk" });
export const initialProfile: ProfileState = { status: "loading", profile: null, draft: blank(), message: "Načítavame profil…" };
export function profileMessage(error: unknown) {
  if (error instanceof ApiError) {
    if (error.code === "PROFILE_NAME") return "Vyplňte meno a priezvisko (najviac 100 znakov, bez riadiacich znakov).";
    if (error.code === "PROFILE_PHONE") return "Vyplňte telefón vo formáte E.164, napríklad +421900123456.";
    if (error.code === "PROFILE_LANGUAGE") return "Vyberte slovenčinu alebo angličtinu.";
    if (error.status === 401) return "Platnosť prihlásenia vypršala. Prihláste sa znova.";
    if (error.status === 403) return "Prístup k profilu alebo bezpečnostné overenie CSRF bolo zamietnuté. Obnovte stránku.";
    if (error.status === 404) return "Profil nebol nájdený. Znova načítajte údaje.";
    if (error.code === "INVALID_PROFILE") return "Server vrátil neplatný profil. Údaje sa nezobrazili.";
  }
  return "Profil sa nepodarilo overiť. Server nie je dostupný. Skúste načítanie znova.";
}
/** Screen-owned memory only. A generation change erases both confirmed data and draft. */
export class CustomerProfileStore {
  private state = initialProfile;
  private listeners = new Set<() => void>();
  private controller: AbortController | null = null;
  private generation = -1;
  private owner: WebSession;
  private api: typeof customerApi;
  constructor(owner: WebSession = session, api: typeof customerApi = customerApi) { this.owner = owner; this.api = api; }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private publish(state: ProfileState) { this.state = state; this.listeners.forEach((listener) => listener()); }
  connect = () => {
    const sync = () => {
      const s = this.owner.snapshot();
      if (s.generation !== this.generation) {
        this.controller?.abort(); this.generation = s.generation; this.publish(initialProfile);
      } else if (s.status === "unavailable") {
        this.controller?.abort();
        if (this.state.status === "loading") this.publish(initialProfile);
        if (this.state.status === "saving")
          this.publish({ ...this.state, status: "uncertain", message: "Výsledok uloženia sa nepodarilo overiť. Pred ďalším uložením znova načítajte profil." });
      }
      if (s.status === "authenticated" && this.state === initialProfile) void this.load();
    };
    const unsubscribe = this.owner.subscribe(sync); sync();
    return () => { unsubscribe(); this.controller?.abort(); this.generation = -1; this.publish(initialProfile); };
  };
  private binding() {
    const s = this.owner.snapshot();
    const controller = this.controller;
    if (s.status !== "authenticated" || !s.identity?.roles.includes("CUSTOMER")) throw new ApiError(403, "CUSTOMER_REQUIRED");
    const current = () => {
      const now = this.owner.snapshot();
      return now.status === "authenticated" && now.generation === s.generation && now.identity?.accountId === s.identity?.accountId && !controller?.signal.aborted;
    };
    return { accountId: s.identity.accountId, current };
  }
  load = async () => {
    this.controller?.abort(); this.controller = new AbortController();
    const controller = this.controller;
    this.publish({ ...initialProfile, draft: blank() });
    try {
      const { accountId, current } = this.binding();
      const profile = await this.api.get(this.owner, accountId, controller.signal);
      if (!current() || controller.signal.aborted) return;
      this.publish({ status: profile ? "ready" : "missing", profile, draft: profile ? profileInput(profile) : blank(), message: profile ? "" : "Profil ešte nemáte. Vyplňte osobné aj kontaktné údaje a vytvorte ho tlačidlom Uložiť zmeny." });
    } catch (error) {
      if (controller.signal.aborted) return;
      this.publish({ ...initialProfile, status: error instanceof ApiError && error.status === 403 ? "forbidden" : "error", message: profileMessage(error) });
    }
  };
  edit = (field: keyof CustomerCreate, value: string) => {
    if (this.owner.snapshot().status !== "authenticated" || !["ready", "missing", "saved", "invalid"].includes(this.state.status)) return;
    this.publish({ ...this.state, status: this.state.profile ? "ready" : "missing", draft: { ...this.state.draft, [field]: value }, message: "" });
  };
  save = async () => {
    if (this.owner.snapshot().status !== "authenticated" || !["ready", "missing", "saved", "invalid"].includes(this.state.status)) return;
    let input: CustomerCreate;
    try { input = profileInput(this.state.draft); }
    catch (error) { this.publish({ ...this.state, status: "invalid", message: profileMessage(error) }); return; }
    const body = this.state.profile ? profileChanges(this.state.profile, input) : input;
    if (!Object.keys(body).length) { this.publish({ ...this.state, message: "Žiadne zmeny na uloženie." }); return; }
    this.controller = new AbortController();
    const controller = this.controller;
    const { accountId, current } = this.binding();
    const create = !this.state.profile;
    this.publish({ ...this.state, status: "saving", message: "Ukladáme profil…" });
    try {
      const profile = await this.api.save(body, create, accountId, current, controller.signal);
      if (!current() || controller.signal.aborted) return;
      this.publish({ status: "saved", profile, draft: profileInput(profile), message: "Profil bol potvrdený serverom." });
    } catch (error) {
      if (!current() || controller.signal.aborted) return;
      if (error instanceof ApiError && error.code === "SESSION_CHANGED") { this.owner.external("changed"); return; }
      if (!(error instanceof ApiError) || error.status === 0 || error.status >= 500) {
        // The write may have committed. Never replay it; reconcile against a safe read.
        this.publish({ ...this.state, status: "uncertain", message: "Výsledok uloženia je neistý. Overujeme údaje na serveri…" });
        try {
          const profile = await this.api.get(this.owner, accountId, controller.signal);
          if (!current() || controller.signal.aborted) return;
          const confirmed = profile && Object.entries(body).every(([key, value]) => profile[key as keyof CustomerCreate] === value);
          this.publish({ status: profile ? (confirmed ? "saved" : "ready") : "missing", profile, draft: profile ? profileInput(profile) : input,
            message: confirmed ? "Uloženie bolo overené novým načítaním zo servera." : "Uloženie sa nepotvrdilo. Zobrazené sú aktuálne údaje; skontrolujte ich pred ďalším uložením." });
        } catch {
          if (current() && !controller.signal.aborted) this.publish({ ...this.state, status: "uncertain", message: "Výsledok uloženia sa nepodarilo overiť. Pred ďalším uložením znova načítajte profil." });
        }
      } else this.publish({ ...this.state, status: error.status === 403 ? "forbidden" : "error", message: profileMessage(error) });
    }
  };
}
