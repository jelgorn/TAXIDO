import { useState } from "react";
import { Feedback, FeedbackDialog } from "@/components/design/Feedback";
import { problemCategories, type Booking, type ProblemCategory } from "@/lib/api/bookings";
import { supportMail } from "@/lib/support";
import { cancellable, type BookingDetail } from "./booking-detail";

const releaseReasons: Record<string, string> = {
  CUSTOMER_NO_SHOW: "Vodič uviedol, že sa s vami na mieste nástupu nestretol.",
  VEHICLE_BREAKDOWN: "Vodič má technický problém s vozidlom.",
  PICKUP_UNREACHABLE: "Vodič sa nevie dostať k miestu vyzdvihnutia.",
  SAFETY_INCIDENT: "Vodič zrušil jazdu z bezpečnostného dôvodu.",
  DRIVER_UNAVAILABLE: "Vodič jazdu zrušil.",
  OTHER: "Vodič jazdu zrušil.",
  DRIVER_CONNECTION_LOST: "Stratili sme spojenie s vodičom.",
  DRIVER_SUSPENDED: "Priradenie vodiča ukončila prevádzka.",
  OPERATOR_RELEASED: "Priradenie vodiča ukončila prevádzka.",
};
const time = (value: string) => new Date(value).toLocaleTimeString("sk-SK", { hour: "2-digit", minute: "2-digit" });

/** Every unfinished ride offers a way out from here: cancel, replacement, early end, problem report or support. */
export function RideRecovery({ booking, state, flow }: { booking: Booking; state: ReturnType<BookingDetail["snapshot"]>; flow: BookingDetail }) {
  const [asking, setAsking] = useState<"end" | "problem" | null>(null);
  const [category, setCategory] = useState<ProblemCategory>("ROUTE");
  const [note, setNote] = useState("");
  const { status, recovery, bookingId } = booking;
  const pending = !!recovery?.replacementPending;
  const riding = status === "IN_PROGRESS";
  if (!cancellable(status) && !riding) return null;
  const disabled = state.busy || !flow.actionable;
  const reason = recovery?.releaseReason && releaseReasons[recovery.releaseReason];
  const send = (action: "replacement" | "end-request" | "problem") => {
    setAsking(null);
    void flow.command(action, action === "problem" ? { category, ...(note.trim() ? { note: note.trim().replace(/\s+/g, " ") } : {}) } : {});
  };
  return <section className="ride-recovery" aria-label="Možnosti jazdy">
    {pending && <>
      <Feedback tone="warning">{reason || "Vodič nie je k dispozícii."}</Feedback>
      <p>Môžeme nájsť náhradného vodiča. Cena aj rezervácia platby zostávajú rovnaké, storno poplatok sa neúčtuje.
        {recovery.decisionDeadline && ` Ak sa nerozhodnete do ${time(recovery.decisionDeadline)}, objednávka sa ukončí a rezervácia sa uvoľní.`}</p>
    </>}
    {recovery?.driverUnreachable && <Feedback tone="warning">{riding
      ? "Od vodiča dlhšie neprichádzajú údaje. Jazda zostáva evidovaná a preveríme ju."
      : "Vodič je momentálne nedostupný. Môžete počkať, vybrať náhradného vodiča alebo objednávku zrušiť."}</Feedback>}
    {recovery?.endRequested && <Feedback>Žiadosť o predčasné ukončenie sme zaznamenali. Jazdu ukončí vodič po bezpečnom zastavení.</Feedback>}
    {recovery?.underReview && <Feedback>Jazdu preveruje prevádzka TAXIDO.</Feedback>}
    {state.commandState === "sent" && !recovery?.endRequested && riding && <Feedback>Hlásenie sme prijali.</Feedback>}
    {state.commandState === "failed" && <Feedback tone="warning">Požiadavku sa nepodarilo potvrdiť. Skontrolujte stav a skúste to znova.</Feedback>}
    <div className="ride-recovery-actions">
      {(pending || recovery?.driverUnreachable && !riding) && <button className="btn" disabled={disabled} onClick={() => send("replacement")}>Nájsť náhradného vodiča</button>}
      {cancellable(status) && <button className="btn outline" disabled={disabled} onClick={() => flow.confirmCancel()}>Zrušiť objednávku</button>}
      {riding && !recovery?.endRequested && <button className="btn outline" disabled={disabled} onClick={() => setAsking("end")}>Ukončiť jazdu predčasne</button>}
      {riding && <button className="textbtn" disabled={disabled} onClick={() => setAsking("problem")}>Nahlásiť problém</button>}
      <a className="textbtn" href={supportMail(`TAXIDO – jazda ${bookingId}`, `Číslo jazdy: ${bookingId}\n\n`)}>Napísať podpore</a>
    </div>
    {asking === "end" && <FeedbackDialog className="ride-cancel-confirmation" label="Predčasné ukončenie jazdy" descriptionId="ride-end-description" onCancel={() => setAsking(null)}>
      <h2>Ukončiť jazdu predčasne?</h2>
      <p id="ride-end-description">Požiadame vodiča, aby bezpečne zastavil a jazdu ukončil. Cena jazdy sa tým automaticky nemení.</p>
      <div className="ride-cancel-actions">
        <button className="textbtn" onClick={() => setAsking(null)}>Pokračovať v jazde</button>
        <button className="btn" disabled={disabled} onClick={() => send("end-request")}>Požiadať o ukončenie</button>
      </div>
    </FeedbackDialog>}
    {asking === "problem" && <FeedbackDialog className="ride-cancel-confirmation ride-problem" label="Nahlásenie problému" onCancel={() => setAsking(null)}>
      <h2>Nahlásiť problém</h2>
      <label>Čoho sa týka
        <select value={category} onChange={event => setCategory(event.target.value as ProblemCategory)}>
          {Object.entries(problemCategories).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
        </select>
      </label>
      <label>Popis (nepovinný)<textarea maxLength={400} value={note} onChange={event => setNote(event.target.value)} /></label>
      <p>V bezprostrednom ohrození volajte 112.</p>
      <div className="ride-cancel-actions">
        <button className="textbtn" onClick={() => setAsking(null)}>Späť</button>
        <button className="btn" disabled={disabled} onClick={() => send("problem")}>Odoslať</button>
      </div>
    </FeedbackDialog>}
  </section>;
}
