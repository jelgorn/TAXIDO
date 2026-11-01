import { useEffect, useRef, useState } from "react";
import { placeLocation } from "./places";
import type { Point } from "@/lib/api/contracts";
import type { MapConfig } from "./map-config";
type Props = { library: google.maps.PlacesLibrary; config: MapConfig; label: string; revision: number; onPoint: (point: Point, revision: number) => void; onCancel: () => void };
export function PlaceSearch({ library, config, label, revision, onPoint, onCancel }: Props) {
  const container = useRef<HTMLDivElement>(null);
  const callback = useRef(onPoint);
  const [message, setMessage] = useState("Vyberte výsledok Google. Bez výberu nie je poloha overená.");
  useEffect(() => { callback.current = onPoint; }, [onPoint]);
  useEffect(() => {
    let widget: google.maps.places.BasicPlaceAutocompleteElement;
    try {
      widget = new library.BasicPlaceAutocompleteElement({ includedRegionCodes: ["sk"], requestedLanguage: config.language, requestedRegion: config.region,
        placeholder: `Adresa alebo miesto: ${label}`, description: `${label}. Vyberte výsledok Google.` });
    } catch {
      queueMicrotask(() => setMessage("Google miesto sa nepodarilo overiť. Vyberte iný výsledok alebo zadajte súradnice."));
      return;
    }
    widget.setAttribute("aria-label", `Vyhľadať adresu: ${label}`); container.current!.append(widget); widget.tabIndex = 0; widget.focus();
    let request = 0, disposed = false;
    let deadline: ReturnType<typeof setTimeout> | undefined;
    const failure = () => { if (disposed) return; request++; clearTimeout(deadline); widget.disabled = false; setMessage("Google miesto sa nepodarilo overiť. Vyberte iný výsledok alebo zadajte súradnice."); };
    const select = (event: google.maps.places.PlaceSelectEvent) => {
      if (widget.disabled || disposed) return;
      const current = ++request; widget.disabled = true;
      setMessage("Overujeme polohu vybraného miesta…"); deadline = setTimeout(failure, 10_000);
      void placeLocation(library, event.place?.id).then(point => {
        if (disposed || request !== current) return;
        clearTimeout(deadline); callback.current(point, revision);
      }).catch(() => { if (!disposed && request === current) failure(); });
    };
    widget.addEventListener("gmp-select", select); widget.addEventListener("gmp-error", failure);
    return () => { disposed = true; request++; clearTimeout(deadline); widget.removeEventListener("gmp-select", select); widget.removeEventListener("gmp-error", failure); widget.remove(); };
  }, [library, config, label, revision]);
  return <div className="place-search"><div ref={container} /><p className="small" role="status">{message}</p><button type="button" className="textbtn" onClick={onCancel}>Zrušiť vyhľadávanie</button></div>;
}
