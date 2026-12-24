"use client";
import { useEffect, useRef, useState } from "react";
import { flushSync } from "react-dom";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { CaretDown, ClockCounterClockwise, List, Moon, Sun, UserCircle, X } from "@phosphor-icons/react";
import { BrandWordmark } from "@/components/layout/BrandWordmark";
import { openCookieNotice } from "@/components/design/CookieNotice";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { Ending, Opening, Perspective } from "./Cinema";
import { Commission } from "./Commission";
import { Coverage } from "./Coverage";
import { Garage } from "./Garage";
import { Product } from "./Products";
import { directory, targets, type Go } from "./nav";
import "@fontsource-variable/manrope";
import "./preview.css";
import "./marketing.css";
import "./motion.css";
import "./garage.css";
import "./journey.css";
import "./products.css";
import "./cinema.css";

// Kept for the browser session only; nothing is written to storage.
let night = false;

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

export function Landing() {
  const router = useRouter();
  const { logged } = useExperience();
  const [dark, setDark] = useState(night);
  const [menu, setMenu] = useState(false);

  const go: Go = (target) => {
    setMenu(false);
    const href = targets[target];
    if (href.startsWith("#")) document.getElementById(href.slice(1))?.scrollIntoView();
    else if (href.startsWith("mailto:")) window.location.assign(href);
    else router.push(href);
  };
  function toggleTheme() {
    const update = () => setDark((night = !dark));
    if (!document.startViewTransition || matchMedia("(prefers-reduced-motion: reduce)").matches) update();
    else void document.startViewTransition(() => flushSync(update)).ready.catch(() => undefined);
  }
  const links = (
    <div className="directory">
      {directory.map(([group, items]) => (
        <div key={group}>
          <strong>{group}</strong>
          {items.map(([label, target]) => (
            <button key={target} onClick={() => go(target)}>{label}</button>
          ))}
        </div>
      ))}
    </div>
  );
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
            <button className="round" aria-label={dark ? "Svetlý režim" : "Tmavý režim"} onClick={toggleTheme}>
              {dark ? <Sun /> : <Moon />}
            </button>
            <button className="direct-link" onClick={() => go("objednat")}>Objednať jazdu</button>
            {account}
            <button className="round menu" aria-label="Menu" onClick={() => setMenu(true)}><List /></button>
          </div>
        </div>
      </header>
      <main id="main-content" tabIndex={-1}>
        <div className="marketing">
          <Opening go={go} />
          <Garage order={() => go("objednat")} />
          <Product order={() => go("objednat")} more={() => go("pomoc")} />
          <Perspective />
          <Commission go={go} />
          <Product driver order={() => go("registracia-vodica")} more={() => go("pre-vodicov")} />
          <Coverage detail={false} more={() => go("pomoc")} recruit={() => go("pre-vodicov")} />
          <Ending go={go} />
        </div>
      </main>
      {/* Outside <main> so it is the page's contentinfo landmark; the class keeps the landing styles. */}
      <div className="marketing">
        <footer>
          <div className="wrap">
            <div>
              <Link href="/" aria-label="TAXIDO – úvod"><BrandWordmark alt="" /></Link>
              <p>Slovensko v pohybe.</p>
              <button className="cookie-settings" onClick={openCookieNotice}>Nastavenia cookies</button>
            </div>
            {links}
          </div>
          <small className="wrap">TAXIDO · Trasy a ceny na úvodnej stránke sú ilustračné.</small>
        </footer>
      </div>
      {menu && (
        <Sheet close={() => setMenu(false)}>
          {links}
          <button className="row" onClick={() => go("history")}><ClockCounterClockwise />Moje jazdy</button>
          {account}
        </Sheet>
      )}
    </div>
  );
}
