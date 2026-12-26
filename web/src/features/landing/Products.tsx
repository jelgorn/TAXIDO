import Image from "next/image";
import { useEffect, useRef, useState, type CSSProperties } from "react";
import { ArrowRight, ArrowLeft } from "@phosphor-icons/react";
import { customerSteps, driverSteps } from "./steps";

export function useStory(count: number, first = 0, keepChoice = false) {
  const [step, select] = useState(first);
  const manual = useRef(false);
  const initialStep = useRef(first);
  const markers = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const node = markers.current;
    if (!node) return;
    let observer: IntersectionObserver;
    const connect = () => {
      observer?.disconnect();
      const half = Math.floor(window.innerHeight / 2) - 1;
      observer = new IntersectionObserver(
        (entries) => {
          for (const entry of entries)
            if (!manual.current && entry.isIntersecting && node.offsetHeight)
              select((Number((entry.target as HTMLElement).dataset.index) + initialStep.current) % count);
        },
        { rootMargin: "-" + half + "px 0px -" + half + "px 0px" },
      );
      for (const marker of node.children) observer.observe(marker);
    };
    connect();
    window.addEventListener("resize", connect);
    return () => {
      observer.disconnect();
      window.removeEventListener("resize", connect);
    };
  }, [count]);
  function change(i: number) {
    const next = (i + count) % count;
    select(next);
    if (keepChoice) {
      manual.current = true;
      return;
    }
    // Keep a manually chosen chapter in sync when the next wheel or touch scroll arrives.
    const track = markers.current;
    if (track?.offsetHeight) {
      const index = (next - initialStep.current + count) % count;
      track.children[index].scrollIntoView({ block: "center", behavior: "instant" });
    }
  }
  return { step, change, markers };
}

export function Product({
  driver = false,
  order,
  more,
}: {
  driver?: boolean;
  order: () => void;
  more: () => void;
}) {
  const steps = driver ? driverSteps : customerSteps;
  const { step, change, markers } = useStory(steps.length, 0, true);
  const title = driver ? "TAXIDO Driver" : "TAXIDO Customer";
  const [id, label, description] = steps[step];
  const cta = driver ? "Stať sa vodičom TAXIDO" : "Objednať jazdu";
  const imagery = driver
    ? ["preview-driver", "apps-driver", "journey-2", "journey-0", "story-3", "journey-1", "journey-3"]
    : [
        "apps-customer",
        "preview-crossing",
        "story-1",
        "preview-driver",
        "story-2",
        "preview-passenger",
        "story-0",
      ];
  return (
    <section
      id={driver ? "aplikacia-vodic" : "aplikacie"}
      aria-label={title}
      className={"product showcase feature-tour " + (driver ? "partner" : "passenger")}
      data-ready={false}
      style={{ "--steps": steps.length } as CSSProperties}
    >
      <div className="story-track" aria-hidden="true" ref={markers}>
        {steps.map(([name], i) => (
          <span key={name} data-index={i} />
        ))}
      </div>
      <div className="story-frame">
        <div className="wrap">
          <div className="product-text">
            <span className="kicker">{title}</span>
            <h2>{driver ? "Za volantom rozhoduješ ty." : "Celá cesta. V jednej aplikácii."}</h2>
            <button className="row more" onClick={order}>
              {cta} <ArrowRight />
            </button>
            <button className="row explore" onClick={more}>
              {driver ? "Viac pre vodičov" : "Dostupnosť aplikácie"} <ArrowRight />
            </button>
          </div>
          <div className="product-visual" data-screen={false}>
            <Image
              className="editorial"
              key={id}
              fill
              unoptimized
              src={"/assets/" + imagery[step] + ".webp"}
              alt=""
            />
          </div>
          {driver ? (
            <div className="driver-chapters">
              <div className="line">
                <small>
                  0{step + 1} / 0{steps.length}
                </small>
                <div className="row">
                  <button
                    className="round"
                    aria-label="Predchádzajúci krok vodiča"
                    onClick={() => change(step - 1)}
                  >
                    <ArrowLeft />
                  </button>
                  <button className="round" aria-label="Ďalší krok vodiča" onClick={() => change(step + 1)}>
                    <ArrowRight />
                  </button>
                </div>
              </div>
              <div className="shift-meter">
                <i style={{ transform: "scaleX(" + (step + 1) / steps.length + ")" }} />
              </div>
              <div aria-live="polite" key={id}>
                <h3>{label}</h3>
                <p>{description}</p>
              </div>
            </div>
          ) : (
            <div className="customer-chapters" role="group" aria-label="Kroky cestujúceho">
              {steps.map(([name, heading, detail], i) => (
                <button
                  key={name}
                  aria-label={`0${i + 1} ${heading}`}
                  aria-pressed={i === step}
                  onClick={() => change(i)}
                >
                  <span>0{i + 1}</span>
                  <span>
                    {heading}
                    {i === step && <small>{detail}</small>}
                  </span>
                </button>
              ))}
            </div>
          )}
        </div>
      </div>
    </section>
  );
}
