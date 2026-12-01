"use client";
import { SessionUnavailable } from "@/features/experience/SessionUnavailable";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { Checkout, QuoteCheckout } from "@/components/design/Checkout";
import { BookingResult } from "@/features/booking/BookingResult";
export function ConfirmScreen() {
  const { backendEnabled } = useExperience();
  return backendEnabled ? <BackendConfirm /> : <PreviewConfirm />;
}
function BackendConfirm() {
  const { checkout, checkoutState, authSession, routeDraft, pickup, dest, go, dispatchRoute, bookingCreation, bookingState } = useExperience();
  if (authSession.status === "unavailable") return <SessionUnavailable />;
  if (authSession.status === "authenticated" && authSession.identity?.roles.includes("CUSTOMER") && !["idle","profile"].includes(bookingState.status)) return <BookingResult />;
  const intent = checkoutState.intent;
  if (!intent?.accountId || authSession.status !== "authenticated" || !authSession.identity?.roles.includes("CUSTOMER")
    || intent.accountId !== authSession.identity.accountId || intent.generation !== authSession.generation || intent.revision !== routeDraft.revision)
    return <section className="panel"><h1>Výber jazdy nie je platný</h1><p>Vyberte trasu a kategóriu jazdy znova.</p><button className="btn" onClick={() => go("ride")}>Vybrať trasu</button></section>;
  return <QuoteCheckout pickup={pickup} dest={dest} state={checkoutState} onCalculate={() => void checkout.calculate()}
    onAccept={() => checkout.accept()} onStep={n => { if (n !== 3) go("ride", String(n)); }}
    onBook={method => { const q = checkout.snapshot().quote; if (q) void bookingCreation.create(q, () => { checkout.expire(); return checkout.snapshot().status === "accepted" && checkout.snapshot().quote === q && checkout.observeSession(); },method); }}
    checkoutMessage={bookingState.status === "idle" ? bookingState.message : ""}
    profileMessage={bookingState.status === "profile" ? bookingState.message : ""} onProfile={() => go("account")}
    onCancel={() => { dispatchRoute({ type: "reset" }); go("ride"); }} />;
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
