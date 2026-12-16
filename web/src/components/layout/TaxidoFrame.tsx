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
  const { backendEnabled, paymentLocked, searchActive, go } = useExperience();
  const pathname = usePathname() ?? "/";
  const page = pageForPath(pathname);
  const recoveryNotice = paymentLocked && page !== "confirm"
    ? <section className="note" role="status">Rozpracovaná platba <button className="textbtn" onClick={() => go("confirm")}>Zobraziť priebeh platby</button></section> : null;
  if (page === "home") return <>{recoveryNotice}{children}</>;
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
        <main id="main-content">
          {recoveryNotice}
          {!(paymentLocked && page === "ride") && children}
        </main>
        {!searchActive && footer}
      </div>
    </div>
  );
}
