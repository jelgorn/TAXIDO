"use client";
import { usePathname } from "next/navigation";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { SiteHeader } from "./SiteHeader";
import { pageForPath } from "@/lib/routes";
export function TaxidoFrame({
  children,
  footer,
}: {
  children: React.ReactNode;
  footer: React.ReactNode;
}) {
  const { backendEnabled, bookingState, go } = useExperience();
  const pathname = usePathname() ?? "/";
  const page = pageForPath(pathname);
  const recoveryNotice = backendEnabled && page !== "confirm" && !["idle","profile"].includes(bookingState.status)
    ? <section className="note" role="status">Overenie predchádzajúcej objednávky ešte nie je dokončené. <button className="textbtn" onClick={() => go("confirm")}>Skontrolovať objednávku</button></section> : null;
  const previewNotice = !backendEnabled ? <section className="note" role="status">Demo režim – bez skutočných platieb.</section> : null;
  if (page === "home") return <>{previewNotice}{recoveryNotice}{children}</>;
  return (
    <div
      className={
        "tax" + (backendEnabled && ["ride", "confirm", "active", "rides"].includes(page) ? " customer-experience" : "") +
        (["ride", "confirm", "active", "rides", "driver"].includes(page)
          ? " polished"
          : "")
      }
    >
      <div className="shell">
        <SiteHeader />
        {previewNotice}
        {recoveryNotice}
        <main id="main-content">{children}</main>
        {footer}
      </div>
    </div>
  );
}
