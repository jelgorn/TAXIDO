"use client";
import Link from "next/link";
import { ArrowRight } from "@phosphor-icons/react";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { routes } from "@/lib/routes";
import { supportMail } from "@/lib/support";

/** Driver onboarding is an ADMIN action on an existing verified account, so the request only carries its ID. */
export function DriverRequest() {
  const { authSession, setAuthNext } = useExperience();
  const identity = authSession.status === "authenticated" ? authSession.identity : null;
  if (identity?.roles.includes("DRIVER")) return <>
    <h2>Váš účet je vodičský.</h2>
    <p className="sub">Prihláste sa rovnakým účtom v aplikácii TAXIDO Driver. Jazdy sa z neho cez web neobjednávajú.</p>
  </>;
  return <>
    <h2>Žiadosť o registráciu vodiča</h2>
    <ol className="preparation-list">
      <li><span>01</span><b>Vytvorte si účet a overte email.</b></li>
      <li><span>02</span><b>Prihláste sa a pošlite nám žiadosť emailom.</b></li>
      <li><span>03</span><b>Po schválení sa prihláste v aplikácii TAXIDO Driver.</b></li>
    </ol>
    {identity
      ? <a className="btn wide sectiongap" href={supportMail("TAXIDO – žiadosť vodiča",
          `Chcem jazdiť s TAXIDO.\n\nID účtu: ${identity.accountId}\nEmail účtu: ${identity.email}\n\nMeno a priezvisko:\nTelefón:\nMesto:\nVozidlo:\n\nDoklady zatiaľ neposielajte.`)}>
          Poslať žiadosť emailom <ArrowRight size={20} weight="bold" aria-hidden="true" />
        </a>
      : <>
          <Link className="btn wide sectiongap" href={routes.register} onClick={() => setAuthNext("account")}>Vytvoriť účet <ArrowRight size={20} weight="bold" aria-hidden="true" /></Link>
          <Link className="textbtn" href={routes.login} onClick={() => setAuthNext("account")}>Už mám účet</Link>
        </>}
    <p className="small">Samotné vytvorenie účtu nie je žiadosť o spoluprácu. Schválenie vykoná prevádzkovateľ.</p>
  </>;
}
