"use client";
import { useGo } from "@/components/layout/SiteFooter";
import { LandingShell } from "./LandingShell";
import { Ending, Opening, Perspective } from "./Cinema";
import { Commission } from "./Commission";
import { Coverage } from "./Coverage";
import { Garage } from "./Garage";
import { Product } from "./Products";
import "./garage.css";
import "./journey.css";
import "./products.css";
import "./cinema.css";

export function Landing() {
  const go = useGo();
  return (
    <LandingShell>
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
    </LandingShell>
  );
}
