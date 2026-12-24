import { useState } from "react";
import { ArrowRight } from "@phosphor-icons/react";
import { regions, roads } from "./regions.json";

export function Coverage({
  detail,
  more,
  recruit,
}: {
  detail: boolean;
  more: () => void;
  recruit: () => void;
}) {
  const [selected, select] = useState("");
  return (
    <section id="dostupnost" className="wrap duet space coverage">
      <div>
        <h2>Slovensko. V novom pohybe.</h2>
        <p>
          TAXIDO pripravujeme pre slovenské mestá a regióny. Vyber kraj a pozri si, čo už vieme o dostupnosti
          jázd.
        </p>
        {!detail && (
          <button className="row more" onClick={more}>
            Dostupnosť v regiónoch <ArrowRight />
          </button>
        )}
        <button className="row more" onClick={recruit}>
          Jazdi s nami vo svojom meste <ArrowRight />
        </button>
      </div>
      <div>
        <svg viewBox="0 0 900 475" aria-label="Kraje Slovenska">
          <defs>
            <clipPath id="sk">
              {regions.map((r) => (
                <path key={r.name} d={r.shape} />
              ))}
            </clipPath>
          </defs>
          {regions.map((r) => (
            <path
              className="county"
              key={r.name}
              d={r.shape}
              data-active={r.name === selected}
              onClick={() => select(r.name)}
            >
              <title>{r.name + " kraj"}</title>
            </path>
          ))}
          <path d={roads} clipPath="url(#sk)" className="roads" />
        </svg>
        <select aria-label="Vybrať kraj" value={selected} onChange={(e) => select(e.target.value)}>
          <option value="">Vyber kraj</option>
          {regions.map((r) => (
            <option key={r.name} value={r.name}>
              {r.name} kraj
            </option>
          ))}
        </select>
        <small role="status">
          {selected
            ? selected + " kraj · Dostupnosť zatiaľ nie je potvrdená."
            : "Mapa zobrazuje regióny Slovenska. Pokrytie služby zatiaľ nie je potvrdené."}
        </small>
      </div>
    </section>
  );
}
