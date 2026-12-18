"use client";
import { useRef, useState } from "react";
import { usePathname } from "next/navigation";
import { useExperience } from "@/features/experience/ExperienceProvider";
import Link from "next/link";
import { names, routes } from "@/lib/routes";
import { BrandWordmark } from "./BrandWordmark";
export function SiteHeader({ logoOnly = false }: { logoOnly?: boolean }) {
  const { page, searchActive, auth, logged, setAuthNext, backendEnabled, authSession } = useExperience();
  const current = searchActive ? "active" : page;
  const pathname = usePathname();
  const [menuPath, setMenuPath] = useState<string | null>(null);
  const toggle = useRef<HTMLButtonElement>(null);
  const open = menuPath === pathname;
  const close = () => setMenuPath(null);
  const logo = (
    <Link className="logo" href={routes.home} aria-label="TAXIDO – úvod">
      <BrandWordmark alt="TAXIDO" />
    </Link>
  );
  if (logoOnly) return <header>{logo}</header>;

  return (
    <header onKeyDown={event => { if (event.key === "Escape" && open) { close(); toggle.current?.focus(); } }}>
      {logo}
      <button ref={toggle} className="site-menu-toggle textbtn" type="button" aria-label={open ? "Zavrieť navigáciu" : "Otvoriť navigáciu"} aria-expanded={open} aria-controls="customer-navigation" onClick={() => setMenuPath(open ? null : pathname)}>
        <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true"><path d={open ? "M6 6l12 12M6 18L18 6" : "M4 6h16M4 12h16M4 18h16"} /></svg>
      </button>
      <div id="customer-navigation" className={"site-menu" + (open ? " open" : "")} onClick={event => { if ((event.target as HTMLElement).closest("a")) close(); }}>
      <nav aria-label="Hlavná navigácia">
        {(["ride", "active", "rides", "driver", "help"] as const).filter((p) => !["active", "rides"].includes(p) || !backendEnabled || (logged && authSession.identity?.roles.includes("CUSTOMER"))).map((p) => (
          <Link
            key={p}
            className={"textbtn " + (current === p ? "selected" : "")}
            aria-current={current === p ? "page" : undefined}
            href={routes[p]}
          >
            {p === "ride"
              ? "Objednať jazdu"
              : p === "driver"
                ? "Pre vodičov"
                : names[p]}
          </Link>
        ))}
        {searchActive && <Link className="textbtn" href={routes.legal}>Právne informácie</Link>}
      </nav>
      <div className="nav-account">
        {logged ? (
          <Link className="btn outline" href={routes.account}>
            Môj účet ↗
          </Link>
        ) : (
          <>
            <Link
              className={
                "textbtn nav-login " +
                (page === "auth" && auth === "login" ? "selected" : "")
              }
              href={routes.login}
              onClick={() => setAuthNext("account")}
            >
              Prihlásiť sa
            </Link>
            <Link
              className={
                "btn outline nav-register " +
                (page === "auth" && auth === "register" ? "selected" : "")
              }
              href={routes.register}
              onClick={() => setAuthNext("account")}
            >
              Registrácia <span aria-hidden="true">↗</span>
            </Link>
          </>
        )}
      </div>
      </div>
    </header>
  );
}
