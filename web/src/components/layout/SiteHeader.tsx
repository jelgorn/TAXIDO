"use client";
import { useRef, useState } from "react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { List, UserCircle, X } from "@phosphor-icons/react";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { names, routes } from "@/lib/routes";
import { BrandWordmark } from "./BrandWordmark";
import { ThemeToggle } from "./ThemeToggle";

const labels = { ...names, ride: "Objednať jazdu", driver: "Pre vodičov" };

/** The landing header with the navigation of the application; render it inside .tx-home. */
export function SiteHeader({ logoOnly = false }: { logoOnly?: boolean }) {
  const { page, searchActive, logged, setAuthNext, backendEnabled, authSession } = useExperience();
  const current = searchActive ? "active" : page;
  const pathname = usePathname();
  const [menuPath, setMenuPath] = useState<string | null>(null);
  const toggle = useRef<HTMLButtonElement>(null);
  const open = menuPath === pathname;
  const close = () => setMenuPath(null);
  const customer = !backendEnabled || (logged && authSession.identity?.roles.includes("CUSTOMER"));
  const logo = (
    <Link className="row" href={routes.home} aria-label="TAXIDO – úvod">
      <BrandWordmark alt="TAXIDO" />
    </Link>
  );
  if (logoOnly) return <header><div className="wrap line">{logo}</div></header>;

  return (
    <header onKeyDown={event => { if (event.key === "Escape" && open) { close(); toggle.current?.focus(); } }}>
      <div className="wrap line">
        {logo}
        <nav id="customer-navigation" className={open ? "open" : undefined} aria-label="Hlavná navigácia"
          onClick={event => { if ((event.target as HTMLElement).closest("a")) close(); }}>
          {(["ride", "active", "rides", "driver", "help"] as const)
            .filter(p => customer || !["active", "rides"].includes(p))
            .map(p => (
              <Link key={p} aria-current={current === p ? "page" : undefined} href={routes[p]}>{labels[p]}</Link>
            ))}
          {searchActive && <Link href={routes.legal}>Právne informácie</Link>}
        </nav>
        <div className="row tools">
          <ThemeToggle className="round" />
          {logged
            ? <Link className="login row" href={routes.account}><UserCircle />Môj účet</Link>
            : <Link className="login row" href={routes.login} onClick={() => setAuthNext("account")}><UserCircle />Prihlásiť sa</Link>}
          <button ref={toggle} type="button" className="round menu" aria-label={open ? "Zavrieť navigáciu" : "Otvoriť navigáciu"}
            aria-expanded={open} aria-controls="customer-navigation" onClick={() => setMenuPath(open ? null : pathname)}>
            {open ? <X /> : <List />}
          </button>
        </div>
      </div>
    </header>
  );
}
