import { names, type Page } from "@/lib/routes";
export function PageHeading({
  page,
  rideStep = 1,
  city = true,
}: {
  page: Page;
  rideStep?: number;
  city?: boolean;
}) {
  if (process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true" && ["ride", "confirm"].includes(page)) return null;
  if (process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true" && page === "rides") return <div className="pagehead customer-rides-heading"><h1>Moje jazdy</h1></div>;
  const quoteOnly = page === "confirm" && process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true";
  return (
    <>
      <div className="crumb">
        TAXIDO <span aria-hidden="true"> / </span>
        {quoteOnly ? "Overenie ceny" : names[page]}
      </div>
      <div className="pagehead">
        <div>
          <p className="eyebrow">
            {page === "ride" || page === "confirm"
              ? "Vaše mesto. Vaša jazda."
              : page === "active"
                ? "S vami až do cieľa."
                : page === "driver"
                  ? "Za volantom TAXIDO."
                  : "Všetko na jednom mieste."}
          </p>
          <h1>
            {page === "ride" ? (
              rideStep === 2 ? (
                <>
                  Vyberte si <span>jazdu.</span>
                </>
              ) : (
                <>
                  Kam sa dnes <span>vyberiete?</span>
                </>
              )
            ) : page === "confirm" ? (
              <>
                {quoteOnly ? <>Overenie <span>aktuálnej ceny.</span></> : <>Potvrdenie <span>a platba.</span></>}
              </>
            ) : page === "active" ? (
              <>
                Vaša jazda
              </>
            ) : (
              names[page]
            )}
          </h1>
          <p className="sub">
            {
              (
                {
                  ride: "Zadajte trasu. Potom si vyberte auto, ktoré vám vyhovuje.",
                  confirm:
                    quoteOnly ? "Vaša trasa, kategória a aktuálna serverová ponuka. Odsúhlasenie ceny nie je objednávka." : "Vaša trasa, zvolené auto a platba. Všetko pred potvrdením.",
                  active: "Všetky informácie o objednávke na jednom mieste.",
                  rides: process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true" ? "Vaše aktuálne a historické objednávky overené serverom." : "Vaše cesty, naplánované jazdy aj účtenky.",
                  account: "Vaše údaje a nastavenia. Jednoducho pod kontrolou.",
                  driver:
                    "Spoznajte možnosti spolupráce pre vodičov aj flotily.",
                  help: "S čím vám môžeme pomôcť?",
                  legal: "Prehľadne o pravidlách, súkromí a vašich voľbách.",
                } as Partial<Record<Page, string>>
              )[page]
            }
          </p>
        </div>
        {city && <span className="pill green">● Bratislava</span>}
      </div>
    </>
  );
}
