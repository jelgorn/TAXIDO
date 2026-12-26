"use client";
import Link from "next/link";
import { useRef, useState, useEffect } from "react";
import { SessionUnavailable } from "@/features/experience/SessionUnavailable";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { Checkout, QuoteCheckout } from "@/components/design/Checkout";
import { PaymentProgress } from "@/features/booking/PaymentProgress";
import type { Point } from "@/lib/api/contracts";
export function ConfirmScreen() {
  const { backendEnabled } = useExperience();
  return backendEnabled ? <BackendConfirm /> : <PreviewConfirm />;
}
function BackendConfirm() {
  const { checkout, checkoutState, authSession, routeDraft, pickup, dest, go, bookingCreation, bookingState, setAuthNext } = useExperience();
  const openGatewayRef = useRef(false);
  const [handoff, setHandoff] = useState(false);
  useEffect(() => {
    if (!handoff) return;
    const timer = setTimeout(() => setHandoff(false), 12_000);
    return () => clearTimeout(timer);
  }, [handoff]);
  // Checking the price of the shown estimate costs no Google route, so it needs no extra tap.
  const verify = checkoutState.status === "ready" && !!checkoutState.intent?.request.offerToken && ["idle","profile"].includes(bookingState.status);
  useEffect(() => { if (verify) void checkout.calculate(); }, [verify, checkout]);
  if (authSession.status === "unavailable") return <SessionUnavailable />;
  if (["loading", "refreshing"].includes(authSession.status))
    return <section className="payment-focus" aria-busy="true"><div className="ride-skeleton" role="status"><span className="sr-only">Overujeme prihlásenie</span><i /><i /></div></section>;
  const gatewayReady = bookingState.status === "verifying" && bookingState.intent?.status === "PENDING_AUTHORIZATION" && !!bookingState.intent.gwUrl;
  const opening = !!checkoutState.intent && (bookingState.status === "creating" || (handoff && gatewayReady));
  const progress = authSession.status === "authenticated" && authSession.identity?.roles.includes("CUSTOMER") && !["idle","profile"].includes(bookingState.status)
    ? <PaymentProgress openGatewayRef={openGatewayRef} inline={opening} /> : null;
  if (progress && !opening) return progress;
  const intent = checkoutState.intent;
  if (!intent?.accountId || authSession.status !== "authenticated" || !authSession.identity?.roles.includes("CUSTOMER")
    || intent.accountId !== authSession.identity.accountId || intent.generation !== authSession.generation || intent.revision !== routeDraft.revision)
    return <section className="panel booking-result">
      <h1>Výber jazdy nie je platný</h1>
      {authSession.status === "expired" && <p>Relácia vypršala. Prihláste sa do účtu, z ktorého ste objednávali.</p>}
      <p>Ak ste už otvorili platobnú bránu, skontrolujte svoje jazdy.</p>
      <div className="booking-result-actions">
        {["anonymous", "expired"].includes(authSession.status)
          ? <button className="btn" onClick={() => { setAuthNext("rides"); go("auth", "login"); }}>Prihlásiť sa</button>
          : <Link className="btn" href="/moje-jazdy">Moje jazdy</Link>}
        <button className="textbtn" onClick={() => go("ride")}>Vybrať trasu</button>
      </div>
    </section>;
  const points = checkoutState.quote
    ? checkoutState.quote.route.operationalRequest ?? checkoutState.quote.route.request
    : intent.operationalRequest ?? intent.request;
  return <>{progress}<QuoteCheckout opening={opening} pickup={<CheckoutPoint label={pickup} point={points.pickup} kind="nástup" />}
    dest={<CheckoutPoint label={dest} point={points.dropoff} kind="cieľ" />} state={checkoutState} onCalculate={() => void checkout.calculate()}
    onAccept={() => void checkout.accept()} onStep={n => { if (n !== 3) go("ride", String(n)); }}
    onBook={async () => {
      const q = await checkout.orderable();
      if (q) {
        openGatewayRef.current = true;
        setHandoff(true);
        void bookingCreation.create(q, () => checkout.snapshot().status === "accepted" && checkout.snapshot().quote === q && checkout.observeSession());
      }
    }}
    checkoutMessage={bookingState.status === "idle" ? bookingState.message : ""}
    profileMessage={bookingState.status === "profile" ? bookingState.message : ""} onProfile={() => go("account")} /></>;
}
function CheckoutPoint({ label, point, kind }: { label: string; point: Point; kind: string }) {
  const coordinates = `${point.latitude},${point.longitude}`;
  return <><b>{label}</b><a className="textbtn" href={`https://www.google.com/maps/search/?api=1&query=${encodeURIComponent(coordinates)}`}
    target="_blank" rel="noreferrer" title={coordinates}>Zobraziť {kind} v Mapách Google</a></>;
}
function PreviewConfirm() {
  const {
    pickup,
    dest,
    car,
    payment,
    setPayment,
    pickupNote,
    setPickupNote,
    logged,
    go,
    setAuthNext,
    setAuth,
    setTrip,
  } = useExperience();
  return (
    <Checkout
      pickup={pickup}
      dest={dest}
      car={car}
      payment={payment}
      setPayment={setPayment}
      pickupNote={pickupNote}
      setPickupNote={setPickupNote}
      logged={logged}
      onStep={(n) => {
        if (n !== 3) go("ride", String(n));
      }}
      onConfirm={() => {
        if (!logged) {
          setAuthNext("confirm");
          setAuth("login");
          go("auth");
        } else {
          setTrip("searching");
          go("active");
        }
      }}
    />
  );
}
