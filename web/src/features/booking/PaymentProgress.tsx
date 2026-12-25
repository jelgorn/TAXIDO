"use client";
import { useOnline } from "./useOnline";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState, type RefObject } from "react";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { priceDigest, quotePrice } from "@/lib/api/bookings";
import { readOwnQuote } from "@/lib/api/quotes";
import { session } from "@/lib/api/session";

export function PaymentProgress({ openGatewayRef, inline }: { inline: boolean; openGatewayRef: RefObject<boolean> }) {
  const { checkout, bookingState: state, bookingCreation: flow, restoreCheckout, go } = useExperience();
  const router = useRouter();
  const record = state.record;
  const createdAt = record?.createdAt;
  const bookingId = state.booking?.bookingId;
  const pendingGateway = state.status === "verifying" && state.intent?.status === "PENDING_AUTHORIZATION" ? state.intent : null;
  const gateway = pendingGateway?.gwUrl;
  const expiresAt = pendingGateway?.expiresAt;
  const resolvedFailure = state.status === "rejected" || state.status === "expired";
  const [delayed, setDelayed] = useState(false);
  const [restoreAttempt, setRestoreAttempt] = useState(0);
  const [restoreError, setRestoreError] = useState<number | null>(null);

  const offline = !useOnline();
  useEffect(() => flow.watchRecovery(), [flow]);
  useEffect(() => {
    const began = createdAt ? Date.parse(createdAt) : Date.now();
    const timer = setTimeout(() => setDelayed(true), Math.max(0, began + 12_000 - Date.now()));
    return () => clearTimeout(timer);
  }, [createdAt]);
  useEffect(() => {
    if (bookingId) router.replace("/moje-jazdy/" + bookingId);
  }, [bookingId, router]);
  useEffect(() => {
    if (!gateway || !expiresAt || Date.parse(expiresAt) <= Date.now() || !openGatewayRef.current) return;
    openGatewayRef.current = false;
    window.location.assign(gateway);
  }, [gateway, expiresAt, openGatewayRef]);
  useEffect(() => {
    const pending = record;
    if (!resolvedFailure || !pending?.checkoutResolved) return;
    openGatewayRef.current = false;
    const abort = new AbortController();
    const restore = async () => {
      try {
        const cached = checkout.snapshot().quote;
        const quote = cached?.quoteId === pending.quoteId && cached.ownerAccountId === pending.accountId
          ? cached : await readOwnQuote(session, pending.quoteId, pending.accountId, abort.signal);
        const digest = await priceDigest(quote.quoteId, quotePrice(quote));
        if (abort.signal.aborted || flow.snapshot().record !== pending) return;
        if (digest !== pending.digest || !restoreCheckout(quote) || !flow.finish(state.message)) setRestoreError(restoreAttempt);
      } catch {
        if (!abort.signal.aborted) setRestoreError(restoreAttempt);
      }
    };
    void restore();
    return () => abort.abort();
  }, [checkout, flow, openGatewayRef, record, resolvedFailure, restoreAttempt, restoreCheckout, state.message]);

  if (inline) return null;
  const waiting = !bookingId && !resolvedFailure;
  const problem = waiting && (offline || delayed);
  return <section className="payment-focus">
    <div className="payment-center">
      {state.status === "blocked" ? <>
        <h1>Výsledok platby sa nedá overiť</h1>
        <p>Platbu zatiaľ neopakujte. S overením vám pomôže podpora.</p>
        <Link className="btn" href="/pomoc">Kontaktovať podporu</Link>
      </> : resolvedFailure && restoreError === restoreAttempt ? <>
        <h1>{state.message}</h1>
        <p>Pôvodný výber jazdy sa nepodarilo načítať.</p>
        <button className="btn" onClick={() => setRestoreAttempt(value => value + 1)}>Obnoviť výber jazdy</button>
        <button className="textbtn" onClick={() => { if (flow.finish()) go("ride"); }}>Vybrať trasu znova</button>
      </> : <>
        <svg className="flow-spinner" viewBox="0 0 64 64" aria-hidden="true">
          <circle cx="32" cy="32" r="28" fill="none" stroke="var(--line)" strokeWidth="5" />
          <circle cx="32" cy="32" r="28" fill="none" stroke="var(--brand)" strokeWidth="5" strokeLinecap="round" strokeDasharray="64 176" />
        </svg>
        <h1>Overujeme rezerváciu platby</h1>
        <p role="status" aria-atomic="true">{bookingId ? "Načítavame vašu jazdu." : resolvedFailure ? "Načítavame váš výber jazdy." :
          offline ? "Ste offline. Po pripojení overenie automaticky dokončíme." :
          delayed ? <><span>Výsledok platby sa zatiaľ overuje.</span> Platbu zatiaľ neopakujte.</> :
          state.intent?.status === "AUTHORIZED" ? "Suma rezervovaná. Vytvárame objednávku." :
          "Po potvrdení rezervácie začneme hľadať vášho vodiča."}</p>
        <div className="payment-assist">
          {problem && <Link className="textbtn" href="/pomoc">Pomoc s platbou</Link>}
          {!offline && gateway && expiresAt && <a className="btn" href={gateway} rel="noreferrer" onClick={event => {
            if (Date.parse(expiresAt) <= Date.now()) event.preventDefault();
          }}>Pokračovať v platbe</a>}
          {state.intent?.environment === "SANDBOX" && <small>Sandbox · bez skutočnej úhrady.</small>}
        </div>
      </>}
    </div>
  </section>;
}
