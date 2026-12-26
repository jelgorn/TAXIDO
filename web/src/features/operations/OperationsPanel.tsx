"use client";
import { useCallback, useEffect, useState, type FormEvent, type ReactNode } from "react";
import { ArrowClockwise, ArrowLeft, Car, ClipboardText, CreditCard, Hourglass, SignOut, SquaresFour, Warning } from "@phosphor-icons/react";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { ThemeToggle } from "@/components/layout/ThemeToggle";
import { FeedbackDialog } from "@/components/design/Feedback";
import { ApiError, spring } from "@/lib/api/client";
import { session } from "@/lib/api/session";
import { rateLimitedText } from "@/lib/feedback";
import { abortReasons, actionLabel, errors, holdDecision, holdReason, incidentKind, incidentStatus, paymentFilters, rideStatus } from "./labels";
import styles from "./operations.module.css";

type Row = Record<string, unknown>;
const views = [["overview", "Prehľad", SquaresFour], ["rides", "Jazdy", Car], ["incidents", "Incidenty", Warning], ["payments", "Platby", CreditCard], ["holds", "Zadržané", Hourglass], ["audit", "Audit", ClipboardText]] as const;
type View = typeof views[number][0];

const text = (value: unknown) => value === null || value === undefined || value === "" ? "—" : String(value);
const when = (value: unknown) => typeof value === "string" ? new Date(value).toLocaleString("sk-SK") : "—";
const short = (value: unknown) => typeof value === "string" ? value.slice(0, 8) : "—";
const money = (row: Row) => new Intl.NumberFormat("sk-SK", { style: "currency", currency: text(row.currency) === "—" ? "EUR" : String(row.currency) }).format(Number(row.grossTotal));
const meters = (value: unknown) => typeof value === "number" ? `${Math.round(value).toLocaleString("sk-SK")} m` : "nezaznamenané";
/** Time left until the reservation is released without a decision. */
const remaining = (deadline: unknown, now = Date.now()) => {
  const minutes = Math.floor((Date.parse(String(deadline)) - now) / 60_000);
  return !Number.isFinite(minutes) ? "—" : minutes < 0 ? "Lehota uplynula" : `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
};
const evidence = (row: Row) => `Nástup ${meters(row.pickupProximityMeters)} · cieľ ${meters(row.destinationProximityMeters)} · pohyb ${meters(row.movedMeters)}`;
const message = (error: unknown) => error instanceof ApiError ? error.status === 429 ? rateLimitedText(error.retryAfterMs) : errors[error.code] ?? `Operácia zlyhala (${error.code}).` : "Operácia zlyhala.";
const payment = (row: Row) => row.reservationLostAt ? "Rezervácia zanikla u GoPay" : row.voidedAt ? "Uvoľnená" : Number(row.refundedCents) > 0 ? "Refundovaná" : row.capturedAt ? "Stiahnutá" : row.authorizedAt ? "Autorizovaná" : text(row.providerState);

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
    <tbody>{rows.map((row, index) => <tr key={text(row.id ?? row.bookingId) + index}>{columns.map(([name, cell]) => <td key={name}>{cell(row)}</td>)}
      {open && <td><button className={styles.link} onClick={() => open(row)} aria-label={"Detail jazdy " + text(row.bookingId)}>Detail</button></td>}</tr>)}</tbody>
  </table></div>;
}
const Badge = ({ children, alert = false }: { children: ReactNode; alert?: boolean }) => <span className={alert ? styles.badgeAlert : styles.badge}>{children}</span>;

export function OperationsPanel() {
  const { authSession } = useExperience();
  const [view, setView] = useState<View>("overview");
  const [ride, setRide] = useState<string | null>(null);
  const admin = authSession.status === "authenticated" && !!authSession.identity?.roles.includes("ADMIN");
  if (!admin) return <SignIn />;
  const open = (row: Row) => setRide(String(row.bookingId));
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
        : view === "holds" ? <Holds open={open} />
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
    ["openIncidents", "Nevyriešené incidenty", "incidents"], ["ridesForReview", "Jazdy na preverenie", "incidents"], ["unresolvedPayments", "Nevyriešené finančné operácie", "payments"], ["heldPayments", "Zadržané platby na rozhodnutie", "holds"]];
  return <><Heading title="Prehľad" reload={list.reload} /><Status loading={list.loading} error={list.error} />
    {Number(data.stuckHolds) > 0 && <p role="alert" className={styles.error}>Uvoľnenie rezervácie neprebehlo pri {text(data.stuckHolds)} platbách. Skontrolujte, či beží spracovanie platieb GoPay.{" "}
      <button className={styles.link} onClick={() => go("holds")}>Zobraziť</button></p>}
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
      ["Jazda", row => <code>{short(row.bookingId)}</code>], ["Vytvorená", row => when(row.createdAt)],
      ["Stav", row => <Badge>{rideStatus[String(row.status)] ?? text(row.status)}</Badge>], ["Zákazník", row => text(row.customerName)],
      ["Vodič", row => text(row.driverName)], ["Vozidlo", row => text(row.registrationNumber)], ["Cena", money], ["Platba", payment],
      ["Incidenty", row => Number(row.openIncidents) ? <Badge alert>{text(row.openIncidents)}</Badge> : "—"]]} />}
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
      ["Zistené", row => when(row.detectedAt)], ["Problém", row => <Badge alert={row.status !== "RESOLVED"}>{incidentKind[String(row.kind)] ?? text(row.kind)}</Badge>],
      ["Stav", row => incidentStatus[String(row.status)] ?? text(row.status)], ["Jazda", row => <code>{short(row.bookingId)}</code>],
      ["Stav jazdy", row => rideStatus[String(row.bookingStatus)] ?? text(row.bookingStatus)], ["Zdroj", row => text(row.source)], ["Poznámka", row => text(row.detail)]]} />}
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
      ["Jazda", row => <code>{short(row.bookingId)}</code>], ["Stav jazdy", row => rideStatus[String(row.status)] ?? text(row.status)], ["Suma", money],
      ["Platba", payment], ["Poskytovateľ", row => text(row.providerState)], ["Spracovanie", row => text(row.paymentDisposition)],
      ["Čakajúca operácia", row => row.openPaymentOperation ? <Badge alert>{text(row.openPaymentOperation)}</Badge> : "—"], ["Prostredie", row => text(row.paymentEnvironment)]]} />}
    <Pager page={page} count={list.rows.length} set={setPage} /></>;
}

function Holds({ open }: { open: (row: Row) => void }) {
  const [state, setState] = useState("OPEN");
  const [page, setPage] = useState(0);
  const list = useList(`/holds?state=${state}&page=${page}`);
  return <><Heading title="Zadržané platby" reload={list.reload}>
    <div className={styles.filters}><select aria-label="Stav rozhodnutia" value={state} onChange={event => { setState(event.target.value); setPage(0); }}>
      <option value="OPEN">Čakajú na rozhodnutie</option><option value="DECIDED">Rozhodnuté</option><option value="ALL">Všetky</option></select></div></Heading>
    <p className={styles.note}>Bez rozhodnutia sa rezervácia po lehote sama uvoľní a zákazník neplatí. O platbe sa rozhoduje v detaile jazdy.</p>
    <Status loading={list.loading} error={list.error} />
    {!list.loading && <Table rows={list.rows} empty="Žiadne zadržané platby." open={open} columns={[
      ["Jazda", row => <code>{short(row.bookingId)}</code>], ["Dôvod zadržania", row => holdReason[String(row.reason)] ?? text(row.reason)],
      ["Suma", money], ["Platba", payment], ["Dôkazy o jazde", evidence],
      ["Do uvoľnenia", row => row.decision ? "—" : remaining(row.reviewDeadline)],
      ["Rozhodnutie", row => row.decision ? holdDecision[String(row.decision)] ?? text(row.decision) : "—"],
      ["Upozornenie", row => row.stuck ? <Badge alert>Uvoľnenie neprebehlo</Badge> : "—"]]} />}
    <Pager page={page} count={list.rows.length} set={setPage} /></>;
}

const auditColumns: [string, (row: Row) => ReactNode][] = [
  ["Čas", row => when(row.occurredAt)], ["Administrátor", row => text(row.actorEmail)], ["Operácia", row => actionLabel[String(row.action)] ?? text(row.action)],
  ["Jazda", row => <code>{short(row.bookingId)}</code>], ["Zmena", row => `${text(row.previousState)} → ${text(row.resultState)}`], ["Dôvod", row => text(row.reason)],
  ["Výsledok", row => row.outcome === "SUCCESS" ? <Badge>Vykonané</Badge> : <Badge alert>Odmietnuté · {text(row.errorCode)}</Badge>],
  ["Correlation ID", row => <code className={styles.id}>{text(row.correlationId)}</code>]];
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
  const data = (list.data ?? null) as { ride: Row; timeline: Row[]; incidents: Row[]; audit: Row[]; holds?: Row[] } | null;
  const hold = data?.holds?.[0];
  // The server checks all of this again; the button only avoids offering what would be refused.
  const chargeable = !!hold && !hold.voidedAt && !["CANCELED", "TIMEOUTED"].includes(String(hold.providerState)) && hold.withinWindow === true;
  const ride = data?.ride;
  const status = String(ride?.status ?? "");
  const unstarted = status === "ASSIGNED" || status === "ARRIVED";
  const openIncidents = data?.incidents.filter(incident => incident.status !== "RESOLVED") ?? [];
  // Offered actions only mirror the server rules; the server validates each one again.
  const actions = !ride ? [] : [
    ...(status === "SEARCHING" || unstarted ? ["CANCEL"] : []), ...(unstarted ? ["RELEASE_ASSIGNMENT"] : []),
    ...(status === "SEARCHING" && ride.replacementPending ? ["RESUME_SEARCH"] : []),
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
    <Heading title={ride ? `Jazda ${short(ride.bookingId)}` : "Jazda"} reload={list.reload}>{ride && <Badge>{rideStatus[status] ?? status}</Badge>}</Heading>
    <Status loading={list.loading} error={list.error} />
    {result && <p role={result.ok ? "status" : "alert"} className={result.ok ? styles.success : styles.error}>{result.text}</p>}
    {ride && data && <>
      <div className={styles.actions}>{actions.map(action => <button key={action} className={action === "MARK_REVIEW" ? styles.secondary : styles.primary} onClick={() => ask(action)}>{actionLabel[action]}</button>)}</div>
      {hold && <section className={`${styles.card} ${styles.hold}`} aria-label="Zadržaná platba">
        <h2>Zadržaná platba</h2>
        <dl>{([["Dôvod", holdReason[String(hold.reason)] ?? text(hold.reason)], ["Rezervovaná suma", money(hold)], ["Stav platby", payment(hold)],
          ["Do automatického uvoľnenia", hold.decision ? "—" : remaining(hold.reviewDeadline)],
          ["Príchod k nástupu", hold.standardArrival ? "Potvrdený polohou" : "Ručne, bez potvrdenia polohou"],
          ["Najbližšie k nástupu", meters(hold.pickupProximityMeters)], ["Najbližšie k cieľu po začiatku", meters(hold.destinationProximityMeters)],
          ["Najväčší pohyb od nástupu", meters(hold.movedMeters)], ["Posledná poloha počas jazdy", when(hold.observedAfterStartAt)],
          ["Žiadosť zákazníka o ukončenie", hold.endRequested ? "Áno" : "Nie"],
          ...(hold.decision ? [["Rozhodnutie", holdDecision[String(hold.decision)] ?? text(hold.decision)], ["Rozhodol", text(hold.decidedBy ?? "Automaticky po lehote")],
            ["Kedy", when(hold.decidedAt)], ["Dôvod rozhodnutia", text(hold.note)]] : [])] as [string, string][])
          .map(([name, value]) => <div key={name}><dt>{name}</dt><dd>{value}</dd></div>)}</dl>
        {hold.stuck ? <p role="alert" className={styles.error}>Uvoľnenie rezervácie neprebehlo. Skontrolujte spracovanie platieb GoPay.</p> : null}
        {!hold.decision && <>
          <p className={styles.note}>Údaje o polohe môžu byť neúplné a samy nedokazujú, že zákazník má platiť. Ak si nie ste istí, sumu nestrhávajte: bez rozhodnutia sa rezervácia uvoľní.</p>
          <div className={styles.actions}><button className={styles.secondary} onClick={() => ask("RELEASE_HELD")}>{actionLabel.RELEASE_HELD}</button>
            <button className={styles.secondary} disabled={!chargeable} onClick={() => ask("CAPTURE_HELD")}>{actionLabel.CAPTURE_HELD}</button></div>
        </>}
      </section>}
      <div className={styles.cards}>
        {facts("Objednávka", [["ID", <code key="id">{text(ride.bookingId)}</code>], ["Kategória", text(ride.vehicleCategory)], ["Cena", money(ride)],
          ["Vytvorená", when(ride.createdAt)], ["Priradená", when(ride.assignedAt)], ["Vodič na mieste", when(ride.arrivedAt)], ["Začiatok", when(ride.startedAt)],
          ["Koniec", when(ride.completedAt ?? ride.abortedAt)], ["Pokus o priradenie", text(ride.assignmentAttempt)], ["Čaká na rozhodnutie zákazníka", ride.replacementPending ? "Áno" : "Nie"]])}
        {facts("Zákazník", [["Meno", text(ride.customerName)], ["Telefón", text(ride.customerPhone)], ["Stav účtu", text(ride.customerAccountState)], ["ID", <code key="c">{text(ride.customerId)}</code>]])}
        {facts("Vodič", [["Meno", text(ride.driverName)], ["Vozidlo", text(ride.registrationNumber)], ["Schválenie", text(ride.driverApproval)],
          ["Online", ride.driverId ? ride.driverOnline ? "Áno" : "Nie" : "—"], ["Posledný signál", when(ride.driverSeenAt)], ["ID", <code key="d">{text(ride.driverId)}</code>]])}
        {facts("Platba", [["Stav", payment(ride)], ["Poskytovateľ", text(ride.providerState)], ["Spracovanie", text(ride.paymentDisposition)], ["Čakajúca operácia", text(ride.openPaymentOperation)],
          ["Autorizovaná", when(ride.authorizedAt)], ["Stiahnutá", when(ride.capturedAt)], ["Uvoľnená", when(ride.voidedAt)], ["Prostredie", text(ride.paymentEnvironment)]])}
      </div>
      <h2>Incidenty</h2>
      <Table rows={data.incidents} empty="Žiadne incidenty." columns={[
        ["Zistené", row => when(row.detectedAt)], ["Problém", row => incidentKind[String(row.kind)] ?? text(row.kind)], ["Stav", row => incidentStatus[String(row.status)] ?? text(row.status)],
        ["Poznámka", row => text(row.detail)], ["Zásah", row => row.status === "RESOLVED" ? "—" : <span className={styles.actions}>
          {row.status === "OPEN" && <button className={styles.link} onClick={() => ask("MARK_REVIEW", String(row.id))}>Preveriť</button>}
          <button className={styles.link} onClick={() => ask("RESOLVE_INCIDENT", String(row.id))}>Uzavrieť</button></span>]]} />
      <h2>História udalostí</h2>
      <Table rows={data.timeline} empty="Bez záznamov." columns={[
        ["Čas", row => when(row.occurredAt)], ["Udalosť", row => text(row.event)], ["Prechod", row => `${text(row.previousState)} → ${text(row.newState)}`],
        ["Aktér", row => text(row.actorType)], ["Dôvod", row => text(row.reasonCode)], ["Pokus", row => text(row.attempt)]]} />
      <h2>Zásahy administrátorov</h2>
      <Table rows={data.audit} empty="Žiadne zásahy." columns={auditColumns} />
    </>}
    {pending && <FeedbackDialog className={styles.dialog} label="Potvrdenie zásahu" onCancel={() => { if (!busy) setPending(null); }}>
      <form onSubmit={confirm}>
        <h2>{actionLabel[pending.action]}?</h2>
        <p>Zásah sa zapíše do auditu s vaším účtom. Jazda <code>{short(id)}</code>, stav {rideStatus[status] ?? status}.</p>
        {pending.action === "CAPTURE_HELD" && hold && <p>Z karty zákazníka sa strhne celá rezervovaná suma {money(hold)}. Rozhodnutie sa nedá vrátiť.</p>}
        {pending.action === "RELEASE_HELD" && <p>Zákazník za jazdu nezaplatí a vodič za ňu nedostane zárobok. Rozhodnutie sa nedá vrátiť.</p>}
        {pending.action === "END_STUCK_RIDE" && <label>Typ problému<select value={abortReason} onChange={event => setAbortReason(event.target.value)}>
          {Object.entries(abortReasons).map(([key, label]) => <option key={key} value={key}>{label}</option>)}</select></label>}
        <label>Dôvod (povinný)<textarea value={reason} maxLength={500} required autoFocus onChange={event => setReason(event.target.value)} /></label>
        <div className={styles.actions}><button type="button" className={styles.secondary} disabled={busy} onClick={() => setPending(null)}>Späť</button>
          <button className={styles.primary} disabled={busy || !reason.trim()}>Potvrdiť</button></div>
      </form>
    </FeedbackDialog>}
  </>;
}
