"use client";
import { usePathname } from "next/navigation";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { sessionMessages } from "@/lib/api/session";
import { SiteHeader } from "./SiteHeader";
import { uuid } from "@/lib/api/bookings";
import { pageForPath } from "@/lib/routes";
export function TaxidoFrame({
  children,
  footer,
}: {
  children: React.ReactNode;
  footer: React.ReactNode;
}) {
  const { backendEnabled, authSession, bookingState, go } = useExperience();
  const pathname = usePathname();
  const page = pageForPath(pathname);
  const bookingDetail = pathname.startsWith("/moje-jazdy/") && uuid(pathname.split("/")[2]);
  const recoveryNotice = backendEnabled && page !== "confirm" && !["idle","profile"].includes(bookingState.status)
    ? <section className="note" role="status">Existuje rozpracované overenie objednávky. Pred ďalšou objednávkou overte jeho výsledok. <button className="textbtn" onClick={() => go("confirm")}>Otvoriť overenie objednávky</button></section> : null;
  if (page === "home") return <>{recoveryNotice}{children}</>;
  return (
    <div
      className={
        "tax" +
        (["ride", "confirm", "active", "rides", "driver"].includes(page)
          ? " polished"
          : "")
      }
    >
      <div className="shell">
        <SiteHeader />
        {recoveryNotice}
        <main id="main-content">{backendEnabled && !bookingDetail && pathname !== "/moje-jazdy" && ["rides", "active"].includes(page) ? <section className="panel" role="status">{authSession.status === "authenticated" ? "Jazdy sú zatiaľ dostupné iba v ukážkovom režime." : sessionMessages[authSession.status]}</section> : children}</main>
        {footer}
      </div>
    </div>
  );
}
