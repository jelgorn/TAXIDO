import { useEffect, useRef, useState } from "react";
import { placeLocation } from "./places";
import type { MapConfig } from "./map-config";

type Props = {
  library: google.maps.PlacesLibrary;
  config: MapConfig;
  label: string;
  selectedId?: string;
  confirmedLabel?: string;
  revision: number;
  onPoint: (place: NonNullable<ReturnType<typeof placeLocation>>, revision: number) => void;
  onEdit: () => void;
};

export function PlaceSearch({ library, config, label, selectedId, confirmedLabel, revision, onPoint, onEdit }: Props) {
  const inputContainer = useRef<HTMLDivElement>(null);
  const detailContainer = useRef<HTMLDivElement>(null);
  const current = useRef({ onPoint, onEdit, revision });
  const selected = useRef<{ id: string; clear: () => void; loaded: boolean } | null>(null);
  const [message, setMessage] = useState("");

  useEffect(() => { current.current = { onPoint, onEdit, revision }; });
  useEffect(() => {
    if (selected.current?.loaded && selected.current.id !== selectedId) selected.current.clear();
  }, [selectedId]);

  useEffect(() => {
    const inputHost = inputContainer.current!;
    const detailHost = detailContainer.current!;
    let widget: google.maps.places.BasicPlaceAutocompleteElement;
    try {
      widget = new library.BasicPlaceAutocompleteElement({
        includedRegionCodes: ["sk"], requestedLanguage: config.language, requestedRegion: config.region,
        locationBias: { center: { lat: 48.1486, lng: 17.1077 }, radius: 30_000 },
        placeholder: label === "Miesto vyzdvihnutia" ? "Odkiaľ vyrážate?" : "Kam cestujete?",
        description: label + ". Vyberte adresu zo zoznamu.",
      });
    } catch {
      queueMicrotask(() => setMessage("Vyhľadávanie nie je dostupné. Použite mapu alebo polohu zariadenia."));
      return;
    }
    widget.maxlength = 160;
    widget.setAttribute("aria-label", label);
    const input = () => {
      selected.current?.clear();
      setMessage("");
      current.current.onEdit();
    };
    const error = () => setMessage("Vyhľadávanie teraz nie je dostupné. Skúste neskôr alebo použite mapu.");
    const select = (event: google.maps.places.PlaceSelectEvent) => {
      const id = event.place.id;
      if (!id || selected.current?.id === id) return;
      selected.current?.clear();
      const expectedRevision = current.current.revision;
      const details = new library.PlaceDetailsCompactElement({ orientation: "HORIZONTAL" });
      const request = new library.PlaceDetailsPlaceRequestElement();
      request.place = id;
      details.append(request, new library.PlaceNameElement(), new library.PlaceAddressElement());
      const listeners = new AbortController();
      const clear = () => {
        listeners.abort();
        clearTimeout(timeout);
        details.remove();
        if (selected.current === selection) selected.current = null;
      };
      const selection = { id, clear, loaded: false };
      const fail = (text: string) => {
        clear();
        setMessage(text);
      };
      const timeout = setTimeout(() => fail("Načítanie miesta trvalo príliš dlho. Vyberte výsledok znova."), 10_000);
      selected.current = selection;
      details.addEventListener("gmp-load", () => {
        if (current.current.revision !== expectedRevision) { clear(); setMessage(""); return; }
        const place = placeLocation(id, details.place);
        if (!place) { fail("Miesto sa nepodarilo potvrdiť. Vyberte iný výsledok."); return; }
        clearTimeout(timeout);
        selection.loaded = true;
        setMessage("");
        current.current.onPoint(place, expectedRevision);
      }, { once: true, signal: listeners.signal });
      details.addEventListener("gmp-error", () => fail("Miesto sa nepodarilo načítať. Skúste neskôr alebo použite mapu."),
        { once: true, signal: listeners.signal });
      setMessage("Načítavame miesto…");
      detailHost.append(details);
    };
    widget.addEventListener("input", input);
    widget.addEventListener("gmp-select", select);
    widget.addEventListener("gmp-error", error);
    inputHost.append(widget);
    return () => {
      selected.current?.clear();
      widget.removeEventListener("input", input);
      widget.removeEventListener("gmp-select", select);
      widget.removeEventListener("gmp-error", error);
      widget.remove();
    };
  }, [library, config, label]);

  return <div className="place-search"><div ref={inputContainer} /><div className="place-detail" ref={detailContainer} />
    {confirmedLabel && <p className="small">{confirmedLabel}</p>}
    <p className="small place-feedback" role="status">{message}</p></div>;
}
