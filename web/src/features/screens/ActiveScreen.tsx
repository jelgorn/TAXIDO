"use client";
import { CustomerBookingScreen } from "@/features/booking/CustomerBookingScreen";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { RouteMap as Map } from "@/components/design/RouteMap";
import { TripProgress } from "@/components/design/PolishUI";
import { DriverRating } from "@/components/design/DriverRating";
import { DriverContact } from "@/components/design/DriverContact";
import { RouteStops } from "@/components/design/RouteControls";
function Stops({ from, to }: { from?: string; to?: string }) {
  const { pickup, dest } = useExperience();
  return <RouteStops from={from || pickup} to={to || dest} />;
}
export function ActiveScreen() {
  const { backendEnabled } = useExperience();
  return backendEnabled ? <CustomerBookingScreen activeOnly /> : <PreviewActiveScreen />;
}
function PreviewActiveScreen() {
  const {
    notice,
    trip,
    setTrip,
    setDetail,
    setSupport,
    cancel,
    setCancel,
    vehicle,
    go,
  } = useExperience();
  return (
    <>
      <TripProgress
        trip={trip}
        onChange={(value) => {
          setTrip(value);
          setCancel(false);
        }}
      />
      <div className="split active-layout">
        <section className="panel">
          {trip === "searching" ? (
            <>
              <span className="pill">Hľadáme vodiča</span>
              <h2
                style={{
                  marginTop: 20,
                }}
              >
                Vaša jazda sa začína.
              </h2>
              <p className="sub">
                V reálnej službe tu uvidíte priebeh hľadania dostupného vozidla.
              </p>
              <div className="progress">
                <span />
              </div>
              <button className="textbtn" onClick={() => setTrip("confirmed")}>
                Zobraziť ukážku potvrdeného vodiča →
              </button>
            </>
          ) : trip === "done" ? (
            <>
              <span className="pill green">✓ Jazda dokončená</span>
              <h2
                style={{
                  marginTop: 20,
                }}
              >
                Ste v cieli.
              </h2>
              <p className="sub">Ďakujeme, že ste sa odviezli s TAXIDO.</p>
              <div className="row">
                <span>Ukážková suma</span>
                <b className="bigprice">{vehicle.price} €</b>
              </div>
              <button
                className="btn wide"
                onClick={() => {
                  setDetail(true);
                  go("rides");
                }}
              >
                Detail a účtenka →
              </button>
            </>
          ) : (
            <>
              <span className="pill green">
                ●{" "}
                {trip === "arrived"
                  ? "Vodič je na mieste"
                  : trip === "riding"
                    ? "Jazda prebieha"
                    : "Vodič príde približne o 2 min"}
              </span>
              <h2
                style={{
                  marginTop: 20,
                }}
              >
                {trip === "riding"
                  ? "Pohodlne až do cieľa."
                  : trip === "arrived"
                    ? "Môžete nastúpiť."
                    : "Martin je na ceste."}
              </h2>
              <p className="sub">
                {trip === "riding"
                  ? "Do cieľa zostáva približne 8 minút."
                  : "Počkajte pri hlavnom vstupe na Hodžovom námestí."}
              </p>
              <div className="line" />
              <div className="driverblock">
                <div className="avatar">MK</div>
                <div>
                  <b>Martin K.</b>
                  <DriverRating />
                </div>
              </div>
              <div className="row">
                <div>
                  <b>Škoda Octavia</b>
                  <p className="small">Strieborná · {vehicle.name}</p>
                </div>
                <span className="numberplate">BA 123 XY</span>
              </div>
              <DriverContact key={trip} />
            </>
          )}
          <Stops />
          {trip !== "done" && (
            <div className="row">
              <button className="textbtn" onClick={() => setCancel(true)}>
                Zrušiť jazdu
              </button>
              <button
                className="textbtn"
                onClick={() => {
                  setSupport(true);
                  go("help");
                }}
              >
                Potrebujem pomoc
              </button>
            </div>
          )}
          {cancel && (
            <div className="note">
              <b>Zrušiť ukážkovú jazdu?</b>
              <p>Táto zmena ukončí len simuláciu.</p>
              <div className="row">
                <button
                  className="btn outline"
                  onClick={() => setCancel(false)}
                >
                  Pokračovať v jazde
                </button>
                <button
                  className="textbtn"
                  onClick={() => {
                    setCancel(false);
                    go("ride");
                  }}
                >
                  Áno, zrušiť
                </button>
              </div>
            </div>
          )}
          {notice && (
            <p className="status" role="status">
              {notice}
            </p>
          )}
        </section>
        <Map active />
      </div>
    </>
  );
}
