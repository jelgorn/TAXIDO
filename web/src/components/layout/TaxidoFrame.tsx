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
  const pathname = usePathname();
  const page = pageForPath(pathname);
  const recoveryNotice = backendEnabled && page !== "confirm" && !["idle","profile"].includes(bookingState.status)
    ? <section className="note" role="status">Existuje rozpracované overenie objednávky. Pred ďalšou objednávkou overte jeho výsledok. <button className="textbtn" onClick={() => go("confirm")}>Otvoriť overenie objednávky</button></section> : null;
  const previewNotice = !backendEnabled ? <section className="note" role="status">Dizajnové preview · testovací režim. Údaje, jazdy a platby sú ukážkové; nič sa neodosiela.</section> : null;
  if (page === "home") return <>{previewNotice}{recoveryNotice}{children}</>;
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
        {previewNotice}
        {recoveryNotice}
        <main id="main-content">{children}</main>
        {footer}
      </div>
    </div>
  );
}
