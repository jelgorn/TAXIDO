import Link from "next/link";
import { CookieBannerButton } from "./CookieBanner";
import { routes } from "@/lib/routes";
export function SiteFooter() {
  return (
    <footer>
      <span>© 2026 TAXIDO · Bratislava je v pohybe.</span>
      <div className="footlinks">
        {[
          [routes.account, "Môj účet"],
          [routes.active, "Aktívna jazda"],
          [routes.help, "Pomoc"],
          [routes.legal, "Podmienky"],
          [routes.privacy, "Súkromie"],
          [routes.cookies, "Cookies"],
        ].map(([href, label]) => (
          <Link className="textbtn" key={href} href={href}>
            {label}
          </Link>
        ))}
        <CookieBannerButton />
      </div>
    </footer>
  );
}
