import { useId, useState } from "react";
type Props = {
  pickup: string;
  dest: string;
  setPickup: (v: string) => void;
  setDest: (v: string) => void;
  onChange?: () => void;
  onSwap?: () => void;
  suggestions?: boolean;
  pickupInput?: React.ReactNode;
  destInput?: React.ReactNode;
  pickupActions?: React.ReactNode;
  destActions?: React.ReactNode;
};
export function RouteStops({
  from,
  to,
  note,
}: {
  from: string;
  to: string;
  note?: string;
}) {
  return (
    <div className="route-stops">
      <div className="route-stop">
        <span className="route-marker pickup-marker" aria-hidden="true">
          <i />
        </span>
        <div>
          <small>Miesto vyzdvihnutia</small>
          <b>{from}</b>
          {note && <p>{note}</p>}
        </div>
      </div>
      <div className="route-stop">
        <span className="route-marker destination-marker" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none">
            <path
              d="M12 21s7-6 7-12A7 7 0 0 0 5 9c0 6 7 12 7 12Z"
              stroke="currentColor"
              strokeWidth="1.8"
            />
            <circle cx="12" cy="9" r="2.5" fill="currentColor" />
          </svg>
        </span>
        <div>
          <small>Cieľ cesty</small>
          <b>{to}</b>
        </div>
      </div>
    </div>
  );
}
export function RouteFields({
  pickup,
  dest,
  setPickup,
  setDest,
  onChange,
  onSwap,
  suggestions = true,
  pickupInput,
  destInput,
  pickupActions,
  destActions,
}: Props) {
  const id = useId();
  const [status, setStatus] = useState("");
  const Field = pickupActions || destActions ? "div" : "label";
  const Content = pickupActions || destActions ? "div" : "span";
  const places = [
    "Hodžovo námestie",
    "Eurovea",
    "Hlavná stanica",
    "Letisko Bratislava",
    "Nivy centrum",
    "Aupark",
  ];
  function edit(fn: (v: string) => void, value: string) {
    fn(value);
    setStatus("");
    onChange?.();
  }
  return (
    <div className="route-editor">
      <div className="route-inputs">
        <Field className="route-input">
          <span className="editor-marker pickup" aria-hidden="true">
            <i />
          </span>
          <Content className="route-input-content">
            <span>{pickupActions ? "Nástup" : "Odkiaľ vyrážate?"}</span>
            {pickupInput ?? <input
              required
              aria-label="Miesto vyzdvihnutia"
              value={pickup}
              onChange={(e) => edit(setPickup, e.target.value)}
              placeholder="Adresa nástupu"
              list={suggestions ? id + "-places" : undefined}
              autoComplete="off"
            />}
            {pickupActions}
          </Content>
        </Field>
        <Field className="route-input">
          <span className="editor-marker destination" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none">
              <path
                d="M12 21s7-6 7-12A7 7 0 0 0 5 9c0 6 7 12 7 12Z"
                stroke="currentColor"
                strokeWidth="1.8"
              />
              <circle cx="12" cy="9" r="2.5" fill="currentColor" />
            </svg>
          </span>
          <Content className="route-input-content">
            <span>{destActions ? "Cieľ" : "Kam cestujete?"}</span>
            {destInput ?? <input
              required
              aria-label="Cieľ cesty"
              value={dest}
              onChange={(e) => edit(setDest, e.target.value)}
              placeholder="Adresa cieľa"
              list={suggestions ? id + "-places" : undefined}
              autoComplete="off"
            />}
            {destActions}
          </Content>
        </Field>
      </div>
      <button
        className="route-swap"
        type="button"
        disabled={!pickup && !dest}
        title="Vymeniť miesto vyzdvihnutia a cieľ"
        aria-label="Vymeniť miesto vyzdvihnutia a cieľ"
        onClick={() => {
          if (onSwap) onSwap();
          else { setPickup(dest); setDest(pickup); }
          setStatus("Miesto vyzdvihnutia a cieľ boli vymenené.");
          onChange?.();
        }}
      >
        <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
          <path
            d="M8 19V5m-4 4 4-4 4 4m4-4v14m-4-4 4 4 4-4"
            stroke="currentColor"
            strokeWidth="1.8"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        </svg>
        <span>Vymeniť</span>
      </button>
      {suggestions && <datalist id={id + "-places"}>
        {places.map((p) => (
          <option key={p} value={p} />
        ))}
      </datalist>}
      <span className="sr-only" role="status">
        {status}
      </span>
    </div>
  );
}
