"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { SiteHeader } from "@/components/layout/SiteHeader";
import { pageForPath, routes } from "@/lib/routes";
import styles from "./not-found.module.css";

export default function NotFound() {
  const content = (
    <section className={styles.content} aria-labelledby="not-found-title">
      <div className={styles.copy}>
        <p className={styles.code}>404</p>
        <h1 id="not-found-title">Tadiaľto cesta nevedie.</h1>
        <p className={styles.description}>Stránka, ktorú hľadáte, neexistuje alebo bola presunutá.</p>
      </div>
      <svg className={styles.route} viewBox="0 0 640 440" fill="none" aria-hidden="true" focusable="false">
        <g className={styles.streets} strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
          <path d="M56 96H150Q176 96 195 76L234 38M52 162H177Q203 162 222 143L295 70H455Q476 70 495 88L532 125H596" />
          <path d="M44 236H180Q202 236 220 254L266 300H400Q430 300 451 279L506 224Q526 204 552 204H606" />
          <path d="M60 382H226Q251 382 270 363L326 307M402 398L455 345H590" />
          <path d="M114 51V184Q114 210 96 228L59 265M203 188L161 230V302Q161 322 146 337L119 364" />
          <path d="M338 31V100Q338 124 355 141L402 188V263M260 164L295 199V259Q295 281 311 297L360 346V407" />
          <path d="M476 42V115Q476 138 459 155L432 182M548 75V155Q548 180 565 197L591 223M527 250V306Q527 329 544 346L580 382" />
          <path d="M51 298H128M160 300H224M220 254L248 226M374 114H449M477 298H527M464 369L490 396" />
        </g>
        <g stroke="currentColor" strokeWidth="6" strokeLinecap="round" strokeLinejoin="round">
          <path d="M108 324H174Q204 324 204 294V241Q204 218 227 218H267Q288 218 303 203L313 193" />
          <path d="M386 158H427Q452 158 470 140L509 101Q525 85 547 85H559" />
          <circle cx="92" cy="324" r="13" fill="var(--background)" />
        </g>
        <path d="M323 183L335 171M360 161L376 159" stroke="var(--input)" strokeWidth="3" strokeLinecap="round" strokeDasharray="2 7" />
        <path d="M342 159L353 170M353 159L342 170" stroke="var(--input)" strokeWidth="3" strokeLinecap="round" />
        <rect x="559" y="71" width="28" height="28" rx="5" fill="var(--brand)" stroke="currentColor" strokeWidth="3" />
      </svg>
      <Link className={`btn ${styles.action}`} href={routes.home} prefetch={false}>
        Späť na úvod
      </Link>
    </section>
  );

  // Match TaxidoFrame's rule for routes whose content provides its own shell.
  const pathname = usePathname() ?? routes.home;
  if (pageForPath(pathname) !== "home") return content;

  return (
    <div className="site">
      <div className="tx-home"><SiteHeader logoOnly /></div>
      <div className="tax">
        <div className="shell">
          <main id="main-content">{content}</main>
        </div>
      </div>
    </div>
  );
}
