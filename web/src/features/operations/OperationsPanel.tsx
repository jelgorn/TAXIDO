"use client";
import { useCallback, useEffect, useState, type FormEvent, type ReactNode } from "react";
import { ArrowClockwise, ArrowLeft, Car, ClipboardText, CreditCard, SignOut, SquaresFour, Warning } from "@phosphor-icons/react";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { ThemeToggle } from "@/components/layout/ThemeToggle";
import { FeedbackDialog } from "@/components/design/Feedback";
import { ApiError, spring } from "@/lib/api/client";
import { session } from "@/lib/api/session";
import { abortReasons, actionLabel, errors, incidentKind, incidentStatus, paymentFilters, rideStatus } from "./labels";
import styles from "./operations.module.css";

type Row = Record<string, unknown>;
const views = [["overview", "Prehľad", SquaresFour], ["rides", "Jazdy", Car], ["incidents", "Incidenty", Warning], ["payments", "Platby", CreditCard], ["audit", "Audit", ClipboardText]] as const;
type View = typeof views[number][0];

const text = (value: unknown) => value === null || value === undefined || value === "" ? "—" : String(value);
const when = (value: unknown) => typeof value === "string" ? new Date(value).toLocaleString("sk-SK") : "—";
const short = (value: unknown) => typeof value === "string" ? value.slice(0, 8) : "—";
const money = (row: Row) => new Intl.NumberFormat("sk-SK", { style: "currency", currency: text(row.currency) === "—" ? "EUR" : String(row.currency) }).format(Number(row.gross_total));
const message = (error: unknown) => error instanceof ApiError ? errors[error.code] ?? `Operácia zlyhala (${error.code}).` : "Operácia zlyhala.";
const payment = (row: Row) => row.voided_at ? "Uvoľnená" : Number(row.refunded_cents) > 0 ? "Refundovaná" : row.captured_at ? "Stiahnutá" : row.authorized_at ? "Autorizovaná" : text(row.provider_state);

/** Reads through the same HttpOnly session as the rest of the web; one retry after the access token expired. */
async function read(path: string, signal: AbortSignal) {
  try { return await spring.operations(path, signal); }
  catch (error) {
    if (!(error instanceof ApiError) || error.status !== 401) throw error;
    await session.refresh();
    return spring.operations(path, signal);
  }
}
function useOperations(path: string | null, version: number) {
  const [state, setState] = useState<{ path: string | null; data: unknown; error: string }>({ path: null, data: null, error: "" });
  useEffect(() => {
    if (!path) return;
    const controller = new AbortController();
    const load = () => read(path, controller.signal).then(
      data => { if (!controller.signal.aborted) setState({ path, data, error: "" }); },
      error => { if (!controller.signal.aborted) setState(previous => ({ path, data: previous.path === path ? previous.data : null, error: message(error) })); });
    void load();
    const timer = setInterval(() => { if (document.visibilityState === "visible") void load(); }, 30_000);
    return () => { controller.abort(); clearInterval(timer); };
  }, [path, version]);
  return state.path === path ? state : { path, data: null, error: "" };
}

function Table({ columns, rows, empty, open }: { columns: [string, (row: Row) => ReactNode][]; rows: Row[]; empty: string; open?: (row: Row) => void }) {
  if (!rows.length) return <p className={styles.empty}>{empty}</p>;
  return <div className={styles.scroll}><table className={styles.table}>
    <thead><tr>{columns.map(([name]) => <th key={name} scope="col">{name}</th>)}{open && <th scope="col"><span className="sr-only">Detail</span></th>}</tr></thead>
    <tbody>{rows.map((row, index) => <tr key={text(row.id ?? row.booking_id) + index}>{columns.map(([name, cell]) => <td key={name}>{cell(row)}</td>)}
      {open && <td><button className={styles.link} onClick={() => open(row)} aria-label={"Detail jazdy " + text(row.booking_id)}>Detail</button></td>}</tr>)}</tbody>
  </table></div>;
}
const Badge = ({ children, alert = false }: { children: ReactNode; alert?: boolean }) => <span className={alert ? styles.badgeAlert : styles.badge}>{children}</span>;

export function OperationsPanel() {
  const { authSession } = useExperience();
  const [view, setView] = useState<View>("overview");
  const [ride, setRide] = useState<string | null>(null);
  const admin = authSession.status === "authenticated" && !!authSession.identity?.roles.includes("ADMIN");
  if (!admin) return <SignIn />;
  const open = (row: Row) => setRide(String(row.booking_id));
  return <div className={styles.shell}>
    <header className={styles.header}>
      <strong className={styles.brand}><span>TAXIDO</span> Operations</strong>
      <nav aria-label="Moduly">{views.map(([id, label, Icon]) =>
        <button key={id} className={styles.tab} aria-current={view === id && !ride ? "page" : undefined} onClick={() => { setView(id); setRide(null); }}><Icon size={18} aria-hidden="true" />{label}</button>)}</nav>
      <span className={styles.account}>{authSession.identity?.email}</span>
      <ThemeToggle className={styles.icon} />
      <button className={styles.icon} aria-label="Odhlásiť sa" onClick={() => void session.logout().catch(() => undefined)}><SignOut size={20} /></button>
    </header>
    <main id="main-content" className={styles.main}>
      {ride ? <Ride id={ride} back={() => setRide(null)} />
        : view === "overview" ? <Overview go={setView} />
        : view === "rides" ? <Rides open={open} />
        : view === "incidents" ? <Incidents open={open} />
        : view === "payments" ? <Payments open={open} />
        : <Audit open={open} />}
    </main>
  </div>;
}

function SignIn() {
  const { authSession } = useExperience();
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const signedIn = authSession.status === "authenticated";
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    setBusy(true); setError("");
    try { await session.login(String(form.get("email")), String(form.get("password"))); }
    catch (failure) { setError(failure instanceof ApiError && failure.status === 401 ? "Nesprávny e-mail alebo heslo." : message(failure)); }
    finally { setBusy(false); }
  }
  return <main id="main-content" className={styles.signin}>
    <strong className={styles.brand}><span>TAXIDO</span> Operations</strong>
    {["loading", "refreshing", "logging-out"].includes(authSession.status) ? <p role="status">Overujeme prihlásenie…</p>
      : signedIn ? <><p role="alert">Tento účet nemá oprávnenie administrátora.</p><button className={styles.primary} onClick={() => void session.logout().catch(() => undefined)}>Odhlásiť sa</button></>
      : <form onSubmit={submit}>
        <label>E-mail<input name="email" type="email" autoComplete="username" required /></label>
        <label>Heslo<input name="password" type="password" autoComplete="current-password" required /></label>
        {error && <p role="alert">{error}</p>}
        <button className={styles.primary} disabled={busy}>Prihlásiť sa</button>
      </form>}
  </main>;
}

function Heading({ title, reload, children }: { title: string; reload: () => void; children?: ReactNode }) {
  return <div className={styles.heading}><h1>{title}</h1>{children}
    <button className={styles.icon} aria-label="Obnoviť" onClick={reload}><ArrowClockwise size={20} /></button></div>;
}
function useList(path: string) {
  const [version, setVersion] = useState(0);
  const state = useOperations(path, version);
  return { ...state, rows: (Array.isArray(state.data) ? state.data : []) as Row[], loading: state.data === null && !state.error, reload: useCallback(() => setVersion(v => v + 1), []) };
}
function Status({ loading, error }: { loading: boolean; error: string }) {
  return <>{loading && <p role="status" className={styles.empty}>Načítavame…</p>}{error && <p role="alert" className={styles.error}>{error}</p>}</>;
}
function Pager({ page, count, set }: { page: number; count: number; set: (page: number) => void }) {
  if (!page && count < 50) return null;
  return <div className={styles.pager}><button className={styles.secondary} disabled={!page} onClick={() => set(page - 1)}>Predchádzajúce</button>
    <span>Strana {page + 1}</span><button className={styles.secondary} disabled={count < 50} onClick={() => set(page + 1)}>Ďalšie</button></div>;
}

function Overview({ go }: { go: (view: View) => void }) {
  const list = useList("/overview");
  const data = (list.data ?? {}) as Row;
  const tiles: [string, string, View][] = [["activeRides", "Aktívne jazdy", "rides"], ["searching", "Vo vyhľadávaní", "rides"],
    ["openIncidents", "Nevyriešené incidenty", "incidents"], ["ridesForReview", "Jazdy na preverenie", "incidents"], ["unresolvedPayments", "Nevyriešené finančné operácie", "payments"]];
  return <><Heading title="Prehľad" reload={list.reload} /><Status loading={list.loading} error={list.error} />
    <div className={styles.tiles}>{tiles.map(([key, label, view]) => <button key={key} className={styles.tile} data-alert={key !== "activeRides" && key !== "searching" && Number(data[key]) > 0} onClick={() => go(view)}>
      <strong>{text(data[key])}</strong><span>{label}</span></button>)}</div></>;
}

function Rides({ open }: { open: (row: Row) => void }) {
  const [status, setStatus] = useState("ACTIVE");
  const [search, setSearch] = useState("");
  const [page, setPage] = useState(0);
  const query = new URLSearchParams({ page: String(page), ...(status ? { status } : {}), ...(search ? { q: search } : {}) });
  const list = useList("/rides?" + query);
  return <><Heading title="Jazdy" reload={list.reload}>
    <form className={styles.filters} onSubmit={event => { event.preventDefault(); setSearch(String(new FormData(event.currentTarget).get("q") ?? "").trim()); setStatus(""); setPage(0); }}>
      <input name="q" type="search" maxLength={100} placeholder="ID jazdy, zákazníka, vodiča, meno, EČV" aria-label="Hľadať jazdu" />
      <select aria-label="Stav" value={status} onChange={event => { setStatus(event.target.value); setPage(0); }}>
        <option value="">Všetky stavy</option><option value="ACTIVE">Aktívne</option>
        {Object.entries(rideStatus).filter(([key]) => key !== "WAITING_PAYMENT").map(([key, label]) => <option key={key} value={key}>{label}</option>)}
      </select>
      <button className={styles.secondary}>Hľadať</button>
    </form></Heading>
    <Status loading={list.loading} error={list.error} />
    {!list.loading && <Table rows={list.rows} empty="Žiadne jazdy pre tento filter." open={open} columns={[
      ["Jazda", row => <code>{short(row.booking_id)}</code>], ["Vytvorená", row => when(row.created_at)],
      ["Stav", row => <Badge>{rideStatus[String(row.status)] ?? text(row.status)}</Badge>], ["Zákazník", row => text(row.customer_name)],
      ["Vodič", row => text(row.driver_name)], ["Vozidlo", row => text(row.registration_number)], ["Cena", money], ["Platba", payment],
      ["Incidenty", row => Number(row.open_incidents) ? <Badge alert>{text(row.open_incidents)}</Badge> : "—"]]} />}
    <Pager page={page} count={list.rows.length} set={setPage} /></>;
}

function Incidents({ open }: { open: (row: Row) => void }) {
  const [resolved, setResolved] = useState(false);
  const [page, setPage] = useState(0);
  const list = useList(`/incidents?resolved=${resolved}&page=${page}`);
  return <><Heading title="Incidenty" reload={list.reload}>
    <div className={styles.filters}><select aria-label="Stav incidentov" value={resolved ? "1" : "0"} onChange={event => { setResolved(event.target.value === "1"); setPage(0); }}>
      <option value="0">Nevyriešené</option><option value="1">Uzavreté</option></select></div></Heading>
    <Status loading={list.loading} error={list.error} />
    {!list.loading && <Table rows={list.rows} empty="Žiadne incidenty." open={open} columns={[
      ["Zistené", row => when(row.detected_at)], ["Problém", row => <Badge alert={row.status !== "RESOLVED"}>{incidentKind[String(row.kind)] ?? text(row.kind)}</Badge>],
      ["Stav", row => incidentStatus[String(row.status)] ?? text(row.status)], ["Jazda", row => <code>{short(row.booking_id)}</code>],
      ["Stav jazdy", row => rideStatus[String(row.booking_status)] ?? text(row.booking_status)], ["Zdroj", row => text(row.source)], ["Poznámka", row => text(row.detail)]]} />}
    <Pager page={page} count={list.rows.length} set={setPage} /></>;
}

function Payments({ open }: { open: (row: Row) => void }) {
  const [filter, setFilter] = useState("UNRESOLVED");
  const [page, setPage] = useState(0);
  const list = useList(`/payments?filter=${filter}&page=${page}`);
  return <><Heading title="Platby" reload={list.reload}>
    <div className={styles.filters}><select aria-label="Finančný stav" value={filter} onChange={event => { setFilter(event.target.value); setPage(0); }}>
      {Object.entries(paymentFilters).map(([key, label]) => <option key={key} value={key}>{label}</option>)}</select></div></Heading>
    <p className={styles.note}>Iba na čítanie. Nejasné výsledky spracuje existujúce overovanie u poskytovateľa.</p>
    <Status loading={list.loading} error={list.error} />
    {!list.loading && <Table rows={list.rows} empty="Žiadne platby pre tento filter." open={open} columns={[
      ["Jazda", row => <code>{short(row.booking_id)}</code>], ["Stav jazdy", row => rideStatus[String(row.status)] ?? text(row.status)], ["Suma", money],
      ["Platba", payment], ["Poskytovateľ", row => text(row.provider_state)], ["Spracovanie", row => text(row.payment_disposition)],
      ["Čakajúca operácia", row => row.open_payment_operation ? <Badge alert>{text(row.open_payment_operation)}</Badge> : "—"], ["Prostredie", row => text(row.payment_environment)]]} />}
    <Pager page={page} count={list.rows.length} set={setPage} /></>;
}

const auditColumns: [string, (row: Row) => ReactNode][] = [
  ["Čas", row => when(row.occurred_at)], ["Administrátor", row => text(row.actor_email)], ["Operácia", row => actionLabel[String(row.action)] ?? text(row.action)],
  ["Jazda", row => <code>{short(row.booking_id)}</code>], ["Zmena", row => `${text(row.previous_state)} → ${text(row.result_state)}`], ["Dôvod", row => text(row.reason)],
  ["Výsledok", row => row.outcome === "SUCCESS" ? <Badge>Vykonané</Badge> : <Badge alert>Odmietnuté · {text(row.error_code)}</Badge>],
  ["Correlation ID", row => <code className={styles.id}>{text(row.correlation_id)}</code>]];
function Audit({ open }: { open: (row: Row) => void }) {
  const [page, setPage] = useState(0);
  const list = useList("/audit?page=" + page);
  return <><Heading title="Audit" reload={list.reload} /><Status loading={list.loading} error={list.error} />
    {!list.loading && <Table rows={list.rows} empty="Zatiaľ žiadne zásahy." open={open} columns={auditColumns} />}
    <Pager page={page} count={list.rows.length} set={setPage} /></>;
}

type Pending = { action: string; incidentId?: string; key: string };
function Ride({ id, back }: { id: string; back: () => void }) {
  const list = useList("/rides/" + encodeURIComponent(id));
  const [pending, setPending] = useState<Pending | null>(null);
  const [reason, setReason] = useState("");
  const [abortReason, setAbortReason] = useState("DRIVER_UNAVAILABLE");
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<{ ok: boolean; text: string } | null>(null);
  const data = (list.data ?? null) as { ride: Row; timeline: Row[]; incidents: Row[]; audit: Row[] } | null;
  const ride = data?.ride;
  const status = String(ride?.status ?? "");
  const unstarted = status === "ASSIGNED" || status === "ARRIVED";
  const openIncidents = data?.incidents.filter(incident => incident.status !== "RESOLVED") ?? [];
  // Offered actions only mirror the server rules; the server validates each one again.
  const actions = !ride ? [] : [
    ...(status === "SEARCHING" || unstarted ? ["CANCEL"] : []), ...(unstarted ? ["RELEASE_ASSIGNMENT"] : []),
    ...(status === "SEARCHING" && ride.replacement_pending ? ["RESUME_SEARCH"] : []),
    ...(status === "IN_PROGRESS" && openIncidents.length ? ["END_STUCK_RIDE"] : []), "MARK_REVIEW"];
  const ask = (action: string, incidentId?: string) => { setReason(""); setResult(null); setPending({ action, incidentId, key: crypto.randomUUID() }); };
  async function confirm(event: FormEvent) {
    event.preventDefault();
    if (!pending || !reason.trim() || busy) return;
    setBusy(true);
    try {
      await spring.operationsAction(id, { action: pending.action, reason: reason.trim().replace(/\s+/g, " "), expectedStatus: ["SEARCHING", "ASSIGNED", "ARRIVED", "IN_PROGRESS"].includes(status) ? status : null,
        ...(pending.incidentId ? { incidentId: pending.incidentId } : {}), ...(pending.action === "END_STUCK_RIDE" ? { abortReason } : {}) }, pending.key);
      setResult({ ok: true, text: `${actionLabel[pending.action]}: vykonané.` });
    } catch (error) {
      setResult({ ok: false, text: message(error) });
    } finally { setBusy(false); setPending(null); list.reload(); }
  }
  const facts = (title: string, rows: [string, ReactNode][]) => <section className={styles.card}><h2>{title}</h2>
    <dl>{rows.map(([name, value]) => <div key={name}><dt>{name}</dt><dd>{value}</dd></div>)}</dl></section>;
  return <>
    <button className={styles.link} onClick={back}><ArrowLeft size={16} aria-hidden="true" /> Späť</button>
    <Heading title={ride ? `Jazda ${short(ride.booking_id)}` : "Jazda"} reload={list.reload}>{ride && <Badge>{rideStatus[status] ?? status}</Badge>}</Heading>
    <Status loading={list.loading} error={list.error} />
    {result && <p role={result.ok ? "status" : "alert"} className={result.ok ? styles.success : styles.error}>{result.text}</p>}
    {ride && data && <>
      <div className={styles.actions}>{actions.map(action => <button key={action} className={action === "MARK_REVIEW" ? styles.secondary : styles.primary} onClick={() => ask(action)}>{actionLabel[action]}</button>)}</div>
      <div className={styles.cards}>
        {facts("Objednávka", [["ID", <code key="id">{text(ride.booking_id)}</code>], ["Kategória", text(ride.vehicle_category)], ["Cena", money(ride)],
          ["Vytvorená", when(ride.created_at)], ["Priradená", when(ride.assigned_at)], ["Vodič na mieste", when(ride.arrived_at)], ["Začiatok", when(ride.started_at)],
          ["Koniec", when(ride.completed_at ?? ride.aborted_at)], ["Pokus o priradenie", text(ride.assignment_attempt)], ["Čaká na rozhodnutie zákazníka", ride.replacement_pending ? "Áno" : "Nie"]])}
        {facts("Zákazník", [["Meno", text(ride.customer_name)], ["Telefón", text(ride.customer_phone)], ["Stav účtu", text(ride.customer_account_state)], ["ID", <code key="c">{text(ride.customer_id)}</code>]])}
        {facts("Vodič", [["Meno", text(ride.driver_name)], ["Vozidlo", text(ride.registration_number)], ["Schválenie", text(ride.driver_approval)],
          ["Online", ride.driver_id ? ride.driver_online ? "Áno" : "Nie" : "—"], ["Posledný signál", when(ride.driver_seen_at)], ["ID", <code key="d">{text(ride.driver_id)}</code>]])}
        {facts("Platba", [["Stav", payment(ride)], ["Poskytovateľ", text(ride.provider_state)], ["Spracovanie", text(ride.payment_disposition)], ["Čakajúca operácia", text(ride.open_payment_operation)],
          ["Autorizovaná", when(ride.authorized_at)], ["Stiahnutá", when(ride.captured_at)], ["Uvoľnená", when(ride.voided_at)], ["Prostredie", text(ride.payment_environment)]])}
      </div>
      <h2>Incidenty</h2>
      <Table rows={data.incidents} empty="Žiadne incidenty." columns={[
        ["Zistené", row => when(row.detected_at)], ["Problém", row => incidentKind[String(row.kind)] ?? text(row.kind)], ["Stav", row => incidentStatus[String(row.status)] ?? text(row.status)],
        ["Poznámka", row => text(row.detail)], ["Zásah", row => row.status === "RESOLVED" ? "—" : <span className={styles.actions}>
          {row.status === "OPEN" && <button className={styles.link} onClick={() => ask("MARK_REVIEW", String(row.id))}>Preveriť</button>}
          <button className={styles.link} onClick={() => ask("RESOLVE_INCIDENT", String(row.id))}>Uzavrieť</button></span>]]} />
      <h2>História udalostí</h2>
      <Table rows={data.timeline} empty="Bez záznamov." columns={[
        ["Čas", row => when(row.occurred_at)], ["Udalosť", row => text(row.event)], ["Prechod", row => `${text(row.previous_state)} → ${text(row.new_state)}`],
        ["Aktér", row => text(row.actor_type)], ["Dôvod", row => text(row.reason_code)], ["Pokus", row => text(row.attempt)]]} />
      <h2>Zásahy administrátorov</h2>
      <Table rows={data.audit} empty="Žiadne zásahy." columns={auditColumns} />
    </>}
    {pending && <FeedbackDialog className={styles.dialog} label="Potvrdenie zásahu" onCancel={() => { if (!busy) setPending(null); }}>
      <form onSubmit={confirm}>
        <h2>{actionLabel[pending.action]}?</h2>
        <p>Zásah sa zapíše do auditu s vaším účtom. Jazda <code>{short(id)}</code>, stav {rideStatus[status] ?? status}.</p>
        {pending.action === "END_STUCK_RIDE" && <label>Typ problému<select value={abortReason} onChange={event => setAbortReason(event.target.value)}>
          {Object.entries(abortReasons).map(([key, label]) => <option key={key} value={key}>{label}</option>)}</select></label>}
        <label>Dôvod (povinný)<textarea value={reason} maxLength={500} required autoFocus onChange={event => setReason(event.target.value)} /></label>
        <div className={styles.actions}><button type="button" className={styles.secondary} disabled={busy} onClick={() => setPending(null)}>Späť</button>
          <button className={styles.primary} disabled={busy || !reason.trim()}>Potvrdiť</button></div>
      </form>
    </FeedbackDialog>}
  </>;
}
