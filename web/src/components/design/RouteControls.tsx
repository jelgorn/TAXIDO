import { useEffect, useId, useRef, useState, type ReactNode } from "react";
import { feedback } from "../../lib/feedback";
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
  onCancelAddress?: (field: "pickup" | "dest") => void;
  destActions?: React.ReactNode;
};
export function RouteStops({
  from,
  to,
  note,
}: {
  from: ReactNode;
  to: ReactNode;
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
          {typeof from === "string" ? <b>{from}</b> : from}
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
          {typeof to === "string" ? <b>{to}</b> : to}
        </div>
      </div>
    </div>
  );
}
function AddressField({ children, contextual, onCancel }: {
  children: ReactNode;
  contextual: boolean;
  onCancel?: () => void;
}) {
  const [expanded, setExpanded] = useState(false);
  const fieldRef = useRef<HTMLDivElement>(null);
  const pointer = useRef(false);
  useEffect(() => {
    const field = fieldRef.current;
    if (!field) return;
    let outside = false;
    let frame = 0;
    const start = (event: PointerEvent) => {
      pointer.current = true;
      outside = field.contains(document.activeElement) && event.target instanceof Node && !field.contains(event.target);
    };
    const finish = () => {
      pointer.current = false;
      if (outside) {
        // Keep the following controls in place through pointerup and click.
        cancelAnimationFrame(frame);
        frame = requestAnimationFrame(() => {
          if (field.contains(document.activeElement)) return;
          delete field.dataset.actionsRequested;
          setExpanded(false);
        });
      }
    };
    document.addEventListener("pointerdown", start, true);
    document.addEventListener("pointerup", finish, true);
    document.addEventListener("pointercancel", finish, true);
    return () => {
      cancelAnimationFrame(frame);
      document.removeEventListener("pointerdown", start, true);
      document.removeEventListener("pointerup", finish, true);
      document.removeEventListener("pointercancel", finish, true);
    };
  }, [contextual]);
  function reveal(field: HTMLElement) {
    setExpanded(true);
    requestAnimationFrame(() => {
      const menu = field.querySelector<HTMLElement>(".address-menu");
      if (!menu?.getClientRects().length) return;
      const viewport = window.visualViewport;
      const bottom = viewport ? viewport.height + viewport.offsetTop : window.innerHeight;
      const hidden = menu.getBoundingClientRect().bottom + 8 - bottom;
      if (hidden > 0) window.scrollBy({ top: hidden, behavior: "instant" });
    });
  }
  if (!contextual) return children;
  return <div ref={fieldRef} className="address-field" data-expanded={expanded}
    onFocus={event => {
      if (!pointer.current && !event.currentTarget.contains(event.relatedTarget)) reveal(event.currentTarget);
    }}
    onClick={event => {
      if (!(event.target instanceof Element && event.target.closest(".address-menu"))) reveal(event.currentTarget);
    }}
    onBlur={event => {
      if (!pointer.current && !event.currentTarget.contains(event.relatedTarget)) {
        delete event.currentTarget.dataset.actionsRequested;
        setExpanded(false);
      }
    }}
    onKeyDown={event => {
      if (event.key === "Escape") {
        delete event.currentTarget.dataset.actionsRequested;
        setExpanded(false);
        onCancel?.();
      }
      if (event.key === "ArrowDown" && event.altKey) {
        const field = event.currentTarget;
        const focus = field.querySelector<HTMLElement>(".place-search, input, .address-edit");
        if (focus?.matches(":focus-within,:focus")) {
          event.preventDefault();
          field.dataset.actionsRequested = "true";
          reveal(field);
          requestAnimationFrame(() => field.querySelector<HTMLButtonElement>(".address-menu button")?.focus());
        }
      }
    }}
    onInput={event => { delete event.currentTarget.dataset.actionsRequested; }}>{children}</div>;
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
  onCancelAddress,
}: Props) {
  const id = useId();
  const [swapNotice, setSwapNotice] = useState(0);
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
    setSwapNotice(0);
    onChange?.();
  }
  return (
    <div className={"route-editor" + (pickupActions ? " live-route-fields" : "")}>
      <div className="route-inputs">
        <Field className="route-input">
          <span className="editor-marker pickup" aria-hidden="true">
            <i />
          </span>
          <Content className="route-input-content">
            <span>{pickupActions ? "Nástup" : "Odkiaľ vyrážate?"}</span>
            <AddressField contextual={!!pickupActions} onCancel={() => onCancelAddress?.("pickup")}>
            {pickupInput ?? <input
              required
              aria-label="Miesto vyzdvihnutia"
              value={pickup}
              onChange={(e) => edit(setPickup, e.target.value)}
              placeholder="Odkiaľ vyrážate?"
              list={suggestions ? id + "-places" : undefined}
              autoComplete="off"
            />}
            {pickupActions}
            </AddressField>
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
            <AddressField contextual={!!destActions} onCancel={() => onCancelAddress?.("dest")}>
            {destInput ?? <input
              required
              aria-label="Cieľ cesty"
              value={dest}
              onChange={(e) => edit(setDest, e.target.value)}
              placeholder="Kam cestujete?"
              list={suggestions ? id + "-places" : undefined}
              autoComplete="off"
            />}
            {destActions}
            </AddressField>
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
          setSwapNotice(value => value + 1);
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
      <span className="sr-only" role="status">{swapNotice > 0 && <span key={swapNotice}>{feedback.routeSwapped}</span>}</span>
    </div>
  );
}
