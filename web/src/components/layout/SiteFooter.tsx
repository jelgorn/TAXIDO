"use client";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { openCookieNotice } from "@/components/design/CookieNotice";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { directory, targets, type Go } from "@/features/landing/nav";
import { routes } from "@/lib/routes";
import { BrandWordmark } from "./BrandWordmark";

/** Navigation shared by the header, the footer and the landing sections. */
export function useGo(): Go {
  const router = useRouter();
  const { setAuthNext } = useExperience();
  return (target) => {
    const href = targets[target];
    const section = href.startsWith("#") && document.getElementById(href.slice(1));
    if (target === "login") setAuthNext("account");
    if (section) section.scrollIntoView();
    else if (href.startsWith("mailto:")) window.location.assign(href);
    else router.push(href.startsWith("#") ? routes.home + href : href);
  };
}

export function Directory({ go }: { go: Go }) {
  return (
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
}

/** The one footer of the web; render it inside .tx-home and outside <main>. */
export function SiteFooter() {
  const go = useGo();
  return (
    <div className="marketing">
      <footer>
        <div className="wrap">
          <div>
            <Link href={routes.home} aria-label="TAXIDO – úvod"><BrandWordmark alt="" /></Link>
            <p>Slovensko v pohybe.</p>
            <button className="cookie-settings" onClick={openCookieNotice}>Nastavenia cookies</button>
          </div>
          <Directory go={go} />
        </div>
        <small className="wrap">TAXIDO · Trasy a ceny na úvodnej stránke sú ilustračné.</small>
      </footer>
    </div>
  );
}
