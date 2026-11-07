import { useEffect, useRef, useState } from "react";
import { placeLocation } from "./places";
import type { MapConfig } from "./map-config";
type Props = { library: google.maps.PlacesLibrary; config: MapConfig; label: string; value: string; revision: number;
  onPoint: (place: Awaited<ReturnType<typeof placeLocation>>, revision: number) => void; onText: (value: string) => void };
export function PlaceSearch({ library, config, label, value, revision, onPoint, onText }: Props) {
  const container = useRef<HTMLDivElement>(null), widgetRef = useRef<google.maps.places.PlaceAutocompleteElement | null>(null);
  const current = useRef({ onPoint, onText, revision });
  const [message, setMessage] = useState("");
  useEffect(() => { current.current = { onPoint, onText, revision }; }, [onPoint, onText, revision]);
  useEffect(() => {
    let widget: google.maps.places.PlaceAutocompleteElement;
    try {
      widget = new library.PlaceAutocompleteElement({ includedRegionCodes: ["sk"], requestedLanguage: config.language, requestedRegion: config.region,
        locationBias: { center: { lat: 48.1486, lng: 17.1077 }, radius: 30_000 },
        placeholder: label === "Miesto vyzdvihnutia" ? "Odkiaľ vás vyzdvihneme?" : "Kam chcete ísť?", description: `${label}. Vyberte výsledok Google.` });
    } catch {
      queueMicrotask(() => setMessage("Vyhľadávanie nie je dostupné. Použite GPS, mapu alebo pokročilé súradnice."));
      return;
    }
    widget.setAttribute("aria-label", label); container.current!.append(widget); widgetRef.current = widget;
    let request = 0, disposed = false;
    let deadline: ReturnType<typeof setTimeout> | undefined;
    const failure = () => { if (disposed) return; request++; clearTimeout(deadline); setMessage("Google miesto sa nepodarilo overiť. Vyberte iný výsledok alebo použite GPS."); };
    const input = () => { request++; clearTimeout(deadline); setMessage(""); current.current.onText(widget.value); };
    const select = (event: google.maps.places.PlacePredictionSelectEvent) => {
      if (disposed) return;
      clearTimeout(deadline);
      const expected = current.current.revision, active = ++request;
      setMessage("Overujeme polohu vybraného miesta…"); deadline = setTimeout(failure, 10_000);
      void placeLocation(event.placePrediction).then(place => {
        if (disposed || request !== active || current.current.revision !== expected) return;
        clearTimeout(deadline); setMessage(""); current.current.onPoint(place, expected);
      }).catch(() => { if (!disposed && request === active) failure(); });
    };
    widget.addEventListener("input", input); widget.addEventListener("gmp-select", select); widget.addEventListener("gmp-error", failure);
    return () => { disposed = true; request++; clearTimeout(deadline); widget.removeEventListener("input", input); widget.removeEventListener("gmp-select", select); widget.removeEventListener("gmp-error", failure); widget.remove(); widgetRef.current = null; };
  }, [library, config, label]);
  useEffect(() => { if (widgetRef.current && widgetRef.current.value !== value) widgetRef.current.value = value; }, [value, library, config]);
  return <div className="place-search"><div ref={container} />{message && <p className="small" role="status">{message}</p>}</div>;
}
