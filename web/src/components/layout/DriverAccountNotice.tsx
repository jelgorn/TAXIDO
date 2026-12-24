import Link from "next/link";
import { routes } from "@/lib/routes";

export function DriverAccountNotice() {
  return (
    <section className="panel" role="status">
      <h1>Toto je vodičský účet.</h1>
      <p className="sub">Jazdy sa z vodičského účtu cez web neobjednávajú. Ponuky jázd prijímajte v aplikácii TAXIDO Driver.</p>
      <Link className="btn sectiongap" href={routes.driver}>Informácie pre vodičov</Link>
    </section>
  );
}
