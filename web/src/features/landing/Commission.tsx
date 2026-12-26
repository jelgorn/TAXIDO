"use client";
import { useState } from "react";
import { ArrowRight } from "@phosphor-icons/react";
import type { Go } from "./nav";

const money = new Intl.NumberFormat("sk-SK", {
  style: "currency",
  currency: "EUR",
  minimumFractionDigits: 2,
});
const euros = (cents: number) => money.format(cents / 100);
const rate = 10;

export function Commission({ go }: { go: Go }) {
  const [average, setAverage] = useState("10");
  const [rides, setRides] = useState("200");
  const [comparison, setComparison] = useState(25);
  const valid = /^\d{1,5}([.,]\d{1,2})?$/.test(average) && /^\d{1,6}$/.test(rides);
  const gross = valid ? Math.round(Number(average.replace(",", ".")) * 100) * Number(rides) : 0;
  const fee = Math.round((gross * rate) / 100);
  const other = Math.round((gross * comparison) / 100);
  const difference = other - fee;
  return (
    <section className="commission" id="provizia" tabIndex={-1}>
      <div className="share">
        <div className="wrap">
          <div>
            <h2>
              Tvoja práca.
              <br />
              Tvoje zárobky.
            </h2>
            <p>
              V modeli TAXIDO tvorí provízia 10 % z ceny jazdy. Zvyšných 90 % ostáva tebe pred odpočítaním
              ďalších nákladov.
            </p>
          </div>
          <strong className="percentage" aria-hidden="true">
            10<span>%</span>
          </strong>
          <div className="distribution">
            <div className="line">
              <b>90 % vodič</b>
              <b>10 % TAXIDO</b>
            </div>
            <div>
              <i />
            </div>
          </div>
        </div>
      </div>
      <div className="wrap space calculator">
        <div>
          <h3>Koľko ti zostane po provízii?</h3>
          <p>
            Zadaj priemernú cenu jazdy a počet jázd za mesiac. Druhú sadzbu si nastav podľa toho, čo chceš
            porovnať.
          </p>
          <div className="revenues">
            <label>
              Cena jazdy v €
              <input
                inputMode="decimal"
                maxLength={8}
                value={average}
                onChange={(e) => setAverage(e.target.value)}
              />
            </label>
            <label>
              Jazdy za mesiac
              <input
                inputMode="numeric"
                maxLength={6}
                value={rides}
                onChange={(e) => setRides(e.target.value)}
              />
            </label>
          </div>
          <label className="rate">
            <span className="line">
              Porovnávacia provízia <b>{comparison} %</b>
            </span>
            <input
              aria-label="Porovnávacia provízia"
              aria-valuetext={comparison + " %"}
              type="range"
              min="0"
              max="100"
              step="1"
              value={comparison}
              onChange={(e) => setComparison(Number(e.target.value))}
            />
          </label>
        </div>
        <div className="breakdown" aria-live="polite" aria-atomic="true">
          {valid ? (
            <>
              <div className="line">
                <span>Mesačné tržby</span>
                <strong>{euros(gross)}</strong>
              </div>
              {[
                [comparison, other],
                [rate, fee],
              ].map(([percent, amount], i) => (
                <div key={i}>
                  <div className="line">
                    <span>
                      {i ? "TAXIDO" : "Porovnanie"} · {percent} %
                    </span>
                    <strong>{euros(gross - amount)}</strong>
                  </div>
                  <small>Provízia {euros(amount)}</small>
                  <div className="meter">
                    <i style={{ transform: "scaleX(" + (gross ? 1 - percent / 100 : 0) + ")" }} />
                  </div>
                </div>
              ))}
              <div className="difference">
                <span>
                  {difference === 0
                    ? "Rovnaká suma po provízii"
                    : difference > 0
                      ? "S TAXIDO ti navyše zostane"
                      : "Rozdiel v prospech druhej sadzby"}
                </span>
                <strong>{euros(Math.abs(difference))}</strong>
              </div>
            </>
          ) : (
            <p role="alert">Zadaj nezápornú cenu s najviac dvoma desatinnými miestami a celý počet jázd.</p>
          )}
          <small>
            Ilustračný mesačný výpočet pred nákladmi a daňami. Výška čistého príjmu závisí od tvojich nákladov
            a počtu jázd. Zárobok negarantujeme.
          </small>
          <button className="row more" onClick={() => go("registracia-vodica")}>
            Pozrieť postup registrácie <ArrowRight />
          </button>
        </div>
      </div>
    </section>
  );
}

