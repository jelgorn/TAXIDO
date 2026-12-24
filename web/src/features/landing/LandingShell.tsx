"use client";
import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { CaretDown, ClockCounterClockwise, List, UserCircle, X } from "@phosphor-icons/react";
import { BrandWordmark } from "@/components/layout/BrandWordmark";
import { Directory, SiteFooter, useGo } from "@/components/layout/SiteFooter";
import { ThemeToggle } from "@/components/layout/ThemeToggle";
import { useNight } from "@/lib/theme";
import { useExperience } from "@/features/experience/ExperienceProvider";
import type { Go } from "./nav";

function Sheet({ close, children }: { close: () => void; children: React.ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = ref.current!;
    dialog.showModal();
    return () => dialog.close();
  }, []);
  return (
    <dialog ref={ref} aria-labelledby="sheet-title" onCancel={close}
      onClick={(e) => { if (e.target === ref.current) close(); }}>
      <div className="panel">
        <div className="line">
          <h2 id="sheet-title">Menu</h2>
          <button className="round" aria-label="Zavrieť" onClick={close}><X /></button>
        </div>
        {children}
      </div>
    </dialog>
  );
}

/** Header, menu and footer of the landing design. */
export function LandingShell({ children }: { children: React.ReactNode }) {
  const navigate = useGo();
  const { logged } = useExperience();
  const dark = useNight();
  const [menu, setMenu] = useState(false);

  const go: Go = (target) => {
    setMenu(false);
    navigate(target);
  };
  const account = (
    <button className="login row" onClick={() => go(logged ? "account" : "login")}>
      <UserCircle />
      {logged ? "Môj účet" : "Prihlásiť sa"}
    </button>
  );

  return (
    <div className="tx-home" data-night={dark}>
      <header>
        <div className="wrap line">
          <Link className="row" href="/" aria-label="TAXIDO – úvod" onClick={() => window.scrollTo({ top: 0 })}>
            <BrandWordmark alt="" />
          </Link>
          <nav aria-label="Hlavná navigácia">
            <button onClick={() => go("pre-cestujucich")}>Pre cestujúcich</button>
            <button onClick={() => go("pre-vodicov")}>Pre vodičov</button>
            <button onClick={() => go("aplikacie")}>Aplikácie</button>
            <button className="row" onClick={() => setMenu(true)}>Viac <CaretDown size={16} /></button>
          </nav>
          <div className="row tools">
            <ThemeToggle className="round" />
            <button className="direct-link" onClick={() => go("objednat")}>Objednať jazdu</button>
            {account}
            <button className="round menu" aria-label="Menu" onClick={() => setMenu(true)}><List /></button>
          </div>
        </div>
      </header>
      <main id="main-content" tabIndex={-1}>{children}</main>
      <SiteFooter />
      {menu && (
        <Sheet close={() => setMenu(false)}>
          <Directory go={go} />
          <button className="row" onClick={() => go("history")}><ClockCounterClockwise />Moje jazdy</button>
          {account}
        </Sheet>
      )}
    </div>
  );
}
