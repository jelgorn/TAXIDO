"use client";
import { usePathname } from "next/navigation";
import { SiteHeader } from "./SiteHeader";
import { pageForPath } from "@/lib/routes";
export function TaxidoFrame({
  children,
  footer,
}: {
  children: React.ReactNode;
  footer: React.ReactNode;
}) {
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
        <main id="main-content">{children}</main>
        {footer}
      </div>
    </div>
  );
}
