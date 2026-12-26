"use client";
import { usePathname } from "next/navigation";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { useNight } from "@/lib/theme";
import { SiteFooter } from "./SiteFooter";
import { SiteHeader } from "./SiteHeader";
import { pageForPath } from "@/lib/routes";
import { DriverAccountNotice } from "./DriverAccountNotice";
import "@/features/landing/preview.css";
import "@/features/landing/marketing.css";
import "@/features/landing/motion.css";
import "./site.css";
export function TaxidoFrame({ children }: { children: React.ReactNode }) {
  const night = useNight();
  const { backendEnabled, paymentLocked, searchActive, go, authSession } = useExperience();
  const pathname = usePathname() ?? "/";
  const page = pageForPath(pathname);
  const recoveryNotice = paymentLocked && page !== "confirm"
    ? <section className="note" role="status">Rozpracovaná platba <button className="textbtn" onClick={() => go("confirm")}>Zobraziť priebeh platby</button></section> : null;
  // The web orders rides for customers only; driver accounts work in the Driver app.
  const driverOrdering = backendEnabled && !paymentLocked && (page === "ride" || page === "confirm")
    && !!authSession.identity?.roles.includes("DRIVER");
  // The internal operations panel shares no navigation with the public site.
  if (pathname.startsWith("/prevadzka")) return <>{children}</>;
  // The landing and sign-in screens bring their own shell.
  if (page === "home" || page === "auth") return <>{recoveryNotice}{children}</>;
  return (
    <div className="site">
    <div className="tx-home" data-night={night}><SiteHeader /></div>
    <div
      className={
        "tax" + (backendEnabled && ["ride", "confirm", "active", "rides"].includes(page) ? " customer-experience" : "") +
        (["ride", "confirm", "active", "rides", "driver"].includes(page)
          ? " polished"
          : "")
      }
    >
      <div className="shell">
        <main id="main-content">
          {recoveryNotice}
          {driverOrdering ? <DriverAccountNotice /> : !(paymentLocked && page === "ride") && children}
        </main>
      </div>
    </div>
    {!searchActive && <div className="tx-home" data-night={night}><SiteFooter /></div>}
    </div>
  );
}
