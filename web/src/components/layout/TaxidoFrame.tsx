"use client";
import { usePathname } from "next/navigation";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { sessionMessages } from "@/lib/api/session";
import { SiteHeader } from "./SiteHeader";
import { pageForPath } from "@/lib/routes";
export function TaxidoFrame({
  children,
  footer,
}: {
  children: React.ReactNode;
  footer: React.ReactNode;
}) {
  const { backendEnabled, authSession } = useExperience();
  const page = pageForPath(usePathname());
  if (page === "home") return children;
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
        <main id="main-content">{backendEnabled && ["rides", "active", "confirm"].includes(page) ? <section className="panel" role="status">{page === "confirm" ? "Overená cena zatiaľ nie je dostupná. Objednávku ani platbu nemožno potvrdiť." : authSession.status === "authenticated" ? "Jazdy sú zatiaľ dostupné iba v ukážkovom režime." : sessionMessages[authSession.status]}</section> : children}</main>
        {footer}
      </div>
    </div>
  );
}
