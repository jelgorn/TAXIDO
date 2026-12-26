import Image from "next/image";
import { ArrowDown, ArrowRight, ArrowUpRight } from "@phosphor-icons/react";
import type { Go } from "./nav";

export function Opening({ go }: { go: Go }) {
  return (
    <section className="hero opening">
      <div className="opening-film">
        <Image src="/assets/departure.webp" alt="" fill unoptimized preload />
      </div>
      <div className="wrap">
        <h1>
          <span>Lepší spôsob, </span>
          <span>
            ako sa pohnúť<i>.</i>
          </span>
        </h1>
        <p>
          Objednaj si jazdu cez web alebo v aplikácii.
          <br />
          Viac možností pre cestujúcich. Férové podmienky pre vodičov.
        </p>
        <div className="decision row">
          <button className="action" onClick={() => go("objednat")}>
            Objednať jazdu <ArrowUpRight weight="bold" />
          </button>
          <button className="row join" onClick={() => go("pre-vodicov")}>
            Stať sa vodičom <ArrowRight />
          </button>
        </div>
      </div>
      <div className="opening-index wrap line">
        <button className="row" onClick={() => document.getElementById("cesta")?.focus()}>
          <ArrowDown /> Ako to funguje
        </button>
        <span className="row" aria-hidden="true">
          01 <i /> 09
        </span>
      </div>
    </section>
  );
}

export function Perspective() {
  return (
    <section className="perspective">
      <div className="cut">
        <Image src="/assets/preview-passenger.webp" alt="" className="back-seat" fill unoptimized />
        <Image src="/assets/mirror.webp" alt="" className="reflection" fill unoptimized />
        <h2 className="wrap">
          <span>Pre teba je to cesta. </span>
          <span>Pre niekoho je to živobytie.</span>
        </h2>
      </div>
    </section>
  );
}

export function Ending({ go }: { go: Go }) {
  return (
    <section className="destination-end finale">
      <div className="wrap">
        <h2>Kam sa pohneš ďalej?</h2>
        <div className="fork">
          <div>
            <h3>Chcem cestovať.</h3>
            <button className="action" onClick={() => go("objednat")}>
              Objednať jazdu <ArrowUpRight />
            </button>
            <button className="row more" onClick={() => go("customer")}>
              TAXIDO Customer <ArrowRight />
            </button>
          </div>
          <div>
            <h3>Chcem jazdiť.</h3>
            <button className="action" onClick={() => go("registracia-vodica")}>
              Registrácia vodiča <ArrowUpRight />
            </button>
            <button className="row more" onClick={() => go("driver")}>
              TAXIDO Driver <ArrowRight />
            </button>
          </div>
        </div>
      </div>
      <svg aria-hidden="true" viewBox="0 0 1200 170" fill="none">
        <path
          pathLength="1"
          d="M-10 145H467 Q505 145 536 114L605 45Q630 20 670 20H1200"
          stroke="#ffd200"
          strokeWidth="6"
        />
        <path pathLength="1" d="M470 145H1200" stroke="#ffd200" strokeWidth="6" />
      </svg>
    </section>
  );
}
