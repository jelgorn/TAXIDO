import Link from "next/link";
export default function NotFound() {
  return (
    <section className="panel sectiongap">
      <h1>Stránku sme nenašli.</h1>
      <p className="sub">Skontrolujte adresu alebo sa vráťte na úvod.</p>
      <Link className="btn sectiongap" href="/">
        Späť na úvod →
      </Link>
    </section>
  );
}
