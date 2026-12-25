import { Feedback } from "@/components/design/Feedback";
import { useLayoutEffect } from "react";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { useOnline } from "./useOnline";
import Image from "next/image";
import Link from "next/link";
import { publicVehicles } from "@/components/design/RidePicker";
import type { Booking } from "@/lib/api/bookings";
import { stopLabel } from "@/lib/api/ride-detail-fields";
import { type BookingDetail, statusLabels } from "./booking-detail";
import { usePaymentSummary } from "./PaymentSummary";
import { PickupMap } from "./DriverTrackingMap";

export function DriverSearch({ booking, state, flow, children }: {
  booking: Booking;
  state: ReturnType<BookingDetail["snapshot"]>;
  flow: BookingDetail;
  children: React.ReactNode;
}) {
  const { bookingId, price, stops } = booking;
  const { setSearchId } = useExperience();
  useLayoutEffect(() => {
    setSearchId(bookingId);
    return () => setSearchId(null);
  }, [bookingId, setSearchId]);
  const { summary, authorized, loading } = usePaymentSummary({ bookingId, bookingStatus: booking.status, ...price }, true);
  const online = useOnline();
  const searching = online && !state.stale && !state.cancelUncertain && authorized;
  const heading = !online ? "Ste offline" : state.cancelUncertain ? "Overujeme zrušenie" :
    state.stale ? "Overujeme stav jazdy" : searching ? "Hľadáme vodiča" :
    loading ? "Načítavame jazdu" : statusLabels.SEARCHING;
  const vehicle = publicVehicles.find(v => v.category === price.vehicleCategory);
  const pickup = stops.find(stop => stop.kind === "PICKUP");
  return <section className="driver-search">
    <div className="pickup-view">
      {pickup && pickup.latitude !== null && pickup.longitude !== null && searching
        ? <PickupMap key={pickup.latitude + ":" + pickup.longitude} stop={pickup} />
        : loading && online ? <p className="map-skeleton">Načítavame jazdu…</p> : <p>Mapa nástupu nie je dostupná.</p>}
    </div>
    <div className="panel payment-panel search-panel">
      <div role="status" aria-atomic="true">
        <h1>{heading}</h1>
      </div>
      {state.message && <Feedback>{state.message}</Feedback>}
      {(!online || state.stale) && <Feedback tone="warning">Zobrazený stav nemusí byť aktuálny.</Feedback>}
      {state.cancelUncertain && <Feedback tone="warning">Zrušenie zatiaľ nie je potvrdené.</Feedback>}
      {searching && <div role="progressbar" aria-label="Hľadanie vodiča" className="search-track" />}
      {stops.some(stop => stop.name || stop.formattedAddress) ? <ol className="ride-stop-list" aria-label="Vaša trasa">{stops.map(stop => <li key={stop.position}>
        <strong>{stop.kind === "PICKUP" ? "Nástup" : stop.kind === "DROPOFF" ? "Cieľ" : "Zastávka"}</strong>
        <span>{stopLabel(stop)}</span>
        {stop.name && stop.formattedAddress && <small>{stop.formattedAddress}</small>}
      </li>)}</ol> : <p className="search-route-note">Trasa podľa vybraných bodov · adresy nie sú dostupné.</p>}
      {stops.some(stop => stop.formattedAddress && stop.verification === "UNVERIFIED") && <small>Adresy z výberu zákazníka nie sú serverom overené.</small>}
      <div className="search-fare">
        {vehicle && <Image src={vehicle.image} alt="" width={84} height={56} unoptimized />}
        <b>{vehicle?.name ?? price.vehicleCategory}</b>
        <strong>{new Intl.NumberFormat("sk-SK", {style:"currency", currency:price.currency}).format(price.grossTotal)}</strong>
      </div>
      {summary}
      {online && children}
      <div className="search-actions">
        {!online ? null : state.stale ? <button className="textbtn" disabled={state.busy} onClick={() => void flow.refresh()}>Obnoviť stav</button>
          : <button className="textbtn" disabled={state.busy} onClick={() => flow.confirmCancel()}>Zrušiť objednávku</button>}
        <Link className="textbtn" href="/pomoc">Pomoc</Link>
      </div>
    </div>
  </section>;
}
