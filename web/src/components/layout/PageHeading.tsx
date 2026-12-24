import { names, type Page } from "@/lib/routes";

export function PageHeading({ page, rideStep = 1 }: { page: Page; rideStep?: number }) {
  const backendEnabled = process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true";
  if (page === "ride" && rideStep === 2) return null;
  if (backendEnabled && (page === "ride" || page === "confirm")) return null;
  if (backendEnabled && page === "rides") return <div className="pagehead customer-rides-heading"><h1>Moje jazdy</h1></div>;

  const title = page === "ride"
    ? <>Kam sa dnes <span>vyberiete?</span></>
    : page === "confirm" ? <>Potvrdenie <span>a platba.</span></>
    : page === "active" ? "Vaša jazda" : names[page];

  return (
    <div className="pagehead">
      <div>
        <h1>{title}</h1>
        {page === "ride" && <p className="sub">Zadajte trasu. Potom si vyberte auto, ktoré vám vyhovuje.</p>}
        {page === "driver" && <p className="sub">Spoznajte možnosti spolupráce pre samostatných vodičov.</p>}
      </div>
    </div>
  );
}
