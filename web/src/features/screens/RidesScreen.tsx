"use client";
import Image from "next/image";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { vehicles } from "@/components/design/RidePicker";
import { RouteStops } from "@/components/design/RouteControls";
import { CustomerBookingScreen } from "@/features/booking/CustomerBookingScreen";
function Stops({ from, to }: { from?: string; to?: string }) {
  const { pickup, dest } = useExperience();
  return <RouteStops from={from || pickup} to={to || dest} />;
}
function Car() {
  return (
    <Image
      src={vehicles[0].image}
      alt="3D model Comfort"
      width={80}
      height={48}
      style={{ objectFit: "contain" }}
    />
  );
}
export function RidesScreen() {
  const { backendEnabled } = useExperience();
  return backendEnabled ? <CustomerBookingScreen /> : <PreviewRidesScreen />;
}
function PreviewRidesScreen() {
  const {
    notice,
    setNotice,
    rideTab,
    setRideTab,
    detail,
    setDetail,
    receipt,
    setReceipt,
    setSupport,
    pastRides,
    selectedTrip,
    selectedRide,
    setSelectedRide,
    go,
    downloadReceipt,
  } = useExperience();
  return (
    <>
      <div className="tabs">
        {["História", "Nadchádzajúce"].map((v) => (
          <button
            key={v}
            className={rideTab === v ? "active" : ""}
            onClick={() => {
              setRideTab(v);
              setDetail(false);
              setReceipt(false);
            }}
          >
            {v}
          </button>
        ))}
      </div>
      <div className="contentgrid rides-layout">
        <section>
          {rideTab === "História" ? (
            pastRides.map(({ date: d, from, to, price: p }, i) => (
              <article
                className={
                  "rideitem " +
                  (detail && selectedRide === i ? "is-selected" : "")
                }
                key={d}
              >
                <span className="rideicon">
                  <Car />
                </span>
                <div>
                  <b>
                    {from} → {to}
                  </b>
                  <p>{d} · TAXIDO · dokončená</p>
                </div>
                <strong>{p} €</strong>
                <button
                  className="btn outline"
                  onClick={() => {
                    setSelectedRide(i);
                    setDetail(true);
                    setTimeout(() => {
                      const panel = document.getElementById("ride-detail");
                      panel?.focus({
                        preventScroll: true,
                      });
                      if (window.matchMedia("(max-width: 760px)").matches)
                        panel?.scrollIntoView({
                          block: "start",
                          behavior: "auto",
                        });
                    }, 0);
                    setReceipt(false);
                    setNotice("");
                  }}
                  aria-pressed={detail && selectedRide === i}
                >
                  {detail && selectedRide === i ? "Otvorené" : "Detail →"}
                </button>
              </article>
            ))
          ) : (
            <div className="empty">
              <h2>Zatiaľ žiadne naplánované jazdy.</h2>
              <p>Keď si naplánujete cestu, nájdete ju tu.</p>
              <button className="btn" onClick={() => go("ride")}>
                Vybrať jazdu →
              </button>
            </div>
          )}
          <p
            className="small"
            style={{
              marginTop: 20,
            }}
          >
            História obsahuje ilustračné údaje prototypu.
          </p>
        </section>
        <aside className="panel" id="ride-detail" tabIndex={-1}>
          <h2>
            {detail ? "Detail jazdy" : "Všetky cesty poruke."}
            {detail && (
              <button
                className="detail-close"
                aria-label="Zavrieť detail jazdy"
                onClick={() => {
                  setDetail(false);
                  setReceipt(false);
                }}
              >
                ×
              </button>
            )}
          </h2>
          {detail ? (
            <>
              <span className="pill green">✓ Dokončená jazda</span>
              <p className="trip-detail-date">
                {selectedTrip.date} · ukážková jazda
              </p>
              <Stops from={selectedTrip.from} to={selectedTrip.to} />
              <div className="detail-stats">
                <div>
                  <small>Vzdialenosť · ukážka</small>
                  <b>3,2 km</b>
                </div>
                <div>
                  <small>Trvanie · ukážka</small>
                  <b>12 min</b>
                </div>
              </div>
              <div className="detail-driver">
                <div className="avatar">MK</div>
                <div>
                  <b>Martin K. · {selectedTrip.category}</b>
                  <p>Škoda Octavia · BA 123 XY</p>
                </div>
              </div>
              <div className="detail-fare">
                <div>
                  <b>Celkom zaplatené</b>
                  <small>Platobná karta · ukážka</small>
                </div>
                <strong>{selectedTrip.price} €</strong>
              </div>
              <button
                className="btn wide outline"
                onClick={() => setReceipt(!receipt)}
              >
                {receipt ? "Skryť účtenku" : "Zobraziť účtenku"} <span>↗</span>
              </button>
              {receipt && (
                <div className="receipt">
                  <p className="eyebrow">Ukážka účtenky</p>
                  <h3>TAXIDO · {selectedTrip.date}</h3>
                  <div className="row">
                    <span>Jazda</span>
                    <b>{selectedTrip.price} €</b>
                  </div>
                  <div className="line" />
                  <div className="row">
                    <b>Spolu</b>
                    <b>{selectedTrip.price} €</b>
                  </div>
                  <p className="small">
                    Náhľad nie je daňovým dokladom. Reálny doklad bude dostupný
                    po spustení.
                  </p>
                  <button className="textbtn" onClick={downloadReceipt}>
                    Stiahnuť ukážku účtenky ↓
                  </button>
                </div>
              )}
              <button
                className="textbtn"
                onClick={() => {
                  setSupport(true);
                  go("help");
                }}
              >
                Pomoc s touto jazdou →
              </button>
              {notice && <p className="small">{notice}</p>}
            </>
          ) : (
            <>
              <p className="sub">
                Vyberte si jazdu a pozrite si trasu, vodiča aj platbu.
              </p>
              <div className="line" />
              <p className="small">
                Potrebujete pomoc s konkrétnou cestou? Otvorte jej detail.
              </p>
              <button className="textbtn" onClick={() => go("help")}>
                Prejsť na podporu →
              </button>
            </>
          )}
        </aside>
      </div>
    </>
  );
}
