"use client";
import Image from "next/image";
import { useExperience } from "@/features/experience/ExperienceProvider";
import Link from "next/link";
import { names, routes } from "@/lib/routes";
export function SiteHeader() {
  const { page, auth, logged, setAuthNext, backendEnabled, authSession } = useExperience();
  return (
    <header>
      <Link className="logo" href={routes.home} aria-label="TAXIDO – úvod">
        <Image
          src="/assets/5fef80d076cbb52be79304e8.png"
          alt="TAXIDO"
          width={110}
          height={24}
        />
      </Link>
      <nav aria-label="Hlavná navigácia">
        {(["ride", "active", "rides", "driver", "help"] as const).filter((p) => !["active", "rides"].includes(p) || !backendEnabled || (logged && authSession.identity?.roles.includes("CUSTOMER"))).map((p) => (
          <Link
            key={p}
            className={"textbtn " + (page === p ? "selected" : "")}
            aria-current={page === p ? "page" : undefined}
            href={routes[p]}
          >
            {p === "ride"
              ? "Objednať jazdu"
              : p === "driver"
                ? "Pre vodičov"
                : names[p]}
          </Link>
        ))}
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
              Prihlásenie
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
    </header>
  );
}
