import { useEffect, useId, useRef, useState } from "react";
import { Feedback } from "../../components/design/Feedback";
import { feedback, type FeedbackMessage } from "../../lib/feedback";
import { placeLocation } from "./places";
import type { MapConfig } from "./map-config";

function compactDetails(library: google.maps.PlacesLibrary, id: string) {
  const details = new library.PlaceDetailsCompactElement({ orientation: "HORIZONTAL", truncationPreferred: true });
  const request = new library.PlaceDetailsPlaceRequestElement();
  request.place = id;
  details.append(request, new library.PlaceAddressElement());
  return details;
}

type Props = {
  library: google.maps.PlacesLibrary;
  config: MapConfig;
  label: string;
  selectedId?: string;
  confirmedLabel?: string;
  editing: boolean;
  revision: number;
  onPoint: (place: NonNullable<ReturnType<typeof placeLocation>>, revision: number) => void;
  onEdit: () => void;
  onInput: (query: string) => void;
  mapAvailable: boolean;
};

export function PlaceSearch({ library, config, label, selectedId, confirmedLabel, editing, revision, onPoint, onEdit, onInput, mapAvailable }: Props) {
  const inputContainer = useRef<HTMLDivElement>(null);
  const detailContainer = useRef<HTMLDivElement>(null);
  const current = useRef({ onPoint, onInput, revision });
  const selected = useRef<{ id: string; clear: () => void; loaded: boolean } | null>(null);
  const [displayedId, setDisplayedId] = useState<string>();
  const [message, setMessage] = useState<FeedbackMessage | "loading" | null>(null);
  const messageId = useId();
  const invalid = !!message && message !== "loading" && message.placement === "field";

  useEffect(() => {
    if (editing) inputContainer.current?.querySelector<HTMLElement>("gmp-basic-place-autocomplete")?.focus();
  }, [editing]);
  useEffect(() => { current.current = { onPoint, onInput, revision }; });
  useEffect(() => {
    if (selected.current?.loaded && selected.current.id !== selectedId) selected.current.clear();
  }, [selectedId]);

  useEffect(() => {
    const inputHost = inputContainer.current!;
    const detailHost = detailContainer.current!;
    let widget: google.maps.places.BasicPlaceAutocompleteElement;
    try {
      widget = new library.BasicPlaceAutocompleteElement({
        noInputIcon: true, noClearButton: true, name: "route-search-" + label, includedRegionCodes: ["sk"], requestedLanguage: config.language, requestedRegion: config.region,
        placeholder: label === "Miesto vyzdvihnutia" ? "Odkiaľ vyrážate?" : "Kam cestujete?",
        description: label + ". Vyberte adresu zo zoznamu.",
      });
    } catch {
      queueMicrotask(() => setMessage(feedback.places));
      return;
    }
    widget.maxlength = 160;
    widget.setAttribute("aria-label", label);
    const viewport = window.visualViewport;
    const fitResults = () => {
      if (!widget.matches(":focus-within")) return;
      const bottom = (viewport?.offsetTop ?? 0) + (viewport?.height ?? window.innerHeight);
      widget.style.setProperty("--address-results-height", Math.max(90, Math.min(240, bottom - widget.getBoundingClientRect().top - 60)) + "px");
    };
    const fitAfterResize = () => {
      if (viewport && widget.matches(":focus-within")
        && widget.getBoundingClientRect().top + 52 > viewport.height + viewport.offsetTop - 110) {
        widget.scrollIntoView({ block: "center" });
      }
      fitResults();
    };
    const input = () => {
      selected.current?.clear();
      setMessage(null);
      // The widget exposes its form value under its documented name.
      const form = widget.closest("form");
      const query = form ? new FormData(form).get(widget.name!) : null;
      inputHost.closest(".address-field")?.setAttribute("data-typing", String(query === null || !!query));
      fitResults();
      current.current.onInput(typeof query === "string" ? query : "");
    };
    const error = () => { selected.current?.clear(); setMessage(feedback.places); };
    const load = (id: string) => {
      if (!id || selected.current?.id === id) return;
      selected.current?.clear();
      const details = compactDetails(library, id);
      const listeners = new AbortController();
      const clear = () => {
        listeners.abort();
        clearTimeout(timeout);
        details.remove();
        if (selected.current === selection) selected.current = null;
      };
      const selection = { id, clear, loaded: false };
      const fail = (notice: FeedbackMessage) => {
        clear();
        setMessage(notice);
      };
      const timeout = setTimeout(() => fail(feedback.placeTimeout), 10_000);
      selected.current = selection;
      details.addEventListener("gmp-load", () => {
        if (selected.current !== selection) return;
        const place = placeLocation(id, details.place);
        if (!place) { fail(feedback.placeInvalid); return; }
        clearTimeout(timeout);
        selection.loaded = true;
        setDisplayedId(id);
        setMessage(null);
        current.current.onPoint(place, current.current.revision);
      }, { once: true, signal: listeners.signal });
      details.addEventListener("gmp-error", () => fail(feedback.placeDetails),
        { once: true, signal: listeners.signal });
      setMessage("loading");
      detailHost.append(details);
    };
    const select = (event: google.maps.places.PlaceSelectEvent) => {
      inputHost.closest(".address-field")?.removeAttribute("data-typing");
      load(event.place.id);
    };
    widget.addEventListener("input", input);
    widget.addEventListener("focusin", fitResults);
    viewport?.addEventListener("resize", fitAfterResize);
    viewport?.addEventListener("scroll", fitResults);
    window.addEventListener("scroll", fitResults, { passive: true });
    widget.addEventListener("gmp-select", select);
    widget.addEventListener("gmp-error", error);
    inputHost.append(widget);
    const field = inputHost.closest<HTMLElement>(".address-field");
    if (field?.dataset.restoreInput === "true" || inputHost.closest("form")?.dataset.focusField === label) {
      widget.focus();
      if (field) delete field.dataset.restoreInput;
      const form = inputHost.closest("form");
      if (form) delete form.dataset.focusField;
    }
    return () => {
      inputHost.closest(".address-field")?.removeAttribute("data-typing");
      selected.current?.clear();
      widget.removeEventListener("input", input);
      widget.removeEventListener("focusin", fitResults);
      viewport?.removeEventListener("resize", fitAfterResize);
      viewport?.removeEventListener("scroll", fitResults);
      window.removeEventListener("scroll", fitResults);
      widget.removeEventListener("gmp-select", select);
      widget.removeEventListener("gmp-error", error);
      widget.remove();
    };
  }, [library, config, label]);

  useEffect(() => {
    const widget = inputContainer.current?.querySelector<google.maps.places.BasicPlaceAutocompleteElement>("gmp-basic-place-autocomplete");
    if (!widget) return;
    if (invalid) {
      widget.setAttribute("aria-invalid", "true");
      widget.setAttribute("aria-describedby", messageId);
    } else {
      widget.removeAttribute("aria-invalid");
      widget.removeAttribute("aria-describedby");
    }
    widget.description = invalid && message ? label + ". " + message.text : label + ". Vyberte adresu zo zoznamu.";
  }, [invalid, label, message, messageId, library, config]);
  const chosen = !!confirmedLabel && !editing;
  const showDetails = chosen && !!selectedId && displayedId === selectedId && !message;
  return <div className="place-search">
    <div ref={inputContainer} hidden={chosen} data-place-pending={message === "loading" && !chosen || undefined} />
    <div className="place-detail" ref={detailContainer} hidden={!showDetails && message !== "loading"}
      tabIndex={showDetails ? 0 : undefined}
      aria-label={showDetails ? "Upraviť – " + label : undefined}
      role={showDetails ? "group" : undefined}
      onKeyDown={event => {
        if (chosen && event.target === event.currentTarget && ["Enter", " "].includes(event.key)) {
          event.preventDefault();
          onEdit();
        }
      }}
      onClick={event => {
        if (chosen && !(event.target instanceof Element && event.target.closest("a,button"))) onEdit();
      }} />
    {chosen && !showDetails && <button type="button" className="address-edit" aria-label={"Upraviť – " + label} title={confirmedLabel} onClick={onEdit}>
      {confirmedLabel}
    </button>}
    {message === "loading" ? <Feedback placement="field" className="place-feedback" urgent={false}>
      <span role="status">Načítavame miesto…</span>
    </Feedback> : message && <Feedback id={messageId} message={message}
      className="place-feedback" urgent>{mapAvailable && (message === feedback.placeDetails || message === feedback.places)
        ? message.text + " Môžete tiež vybrať bod na mape." : message.text}</Feedback>}
  </div>;
}
