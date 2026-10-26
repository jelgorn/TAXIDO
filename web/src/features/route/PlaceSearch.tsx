import { useEffect, useRef, useState, type RefObject } from 'react';
import type { PointId, RoutePoint } from './draft';
import type { MapConfig } from './map-config';
import { placeLocation } from './places';

type Props = { id: PointId; label: string; library: google.maps.PlacesLibrary; config: MapConfig; revision: RefObject<number>; onPoint: (id: PointId, point: RoutePoint) => void; onCancel: () => void };
export function PlaceSearch({ id, label, library, config, revision, onPoint, onCancel }: Props) {
  const container = useRef<HTMLDivElement>(null);
  const callbacks = useRef({ onPoint, onCancel });
  const [message, setMessage] = useState('Vyberte výsledok Google. Pôvodné súradnice boli zrušené.');
  useEffect(() => { callbacks.current = { onPoint, onCancel }; }, [onPoint, onCancel]);
  useEffect(() => {
    const widget = new library.BasicPlaceAutocompleteElement({
      includedRegionCodes: ['sk'], requestedLanguage: config.language, requestedRegion: config.region,
      placeholder: `Adresa alebo miesto: ${label}`, description: `${label}. Vyberte miesto zo zoznamu Google.`,
    });
    widget.setAttribute('aria-label', `Vyhľadať adresu: ${label}`);
    container.current!.append(widget);
    widget.tabIndex = 0; widget.focus();
    let request = 0, disposed = false;
    let deadline: ReturnType<typeof setTimeout> | undefined;
    const failure = () => {
      request++; clearTimeout(deadline); widget.disabled = false;
      setMessage('Google miesto sa nepodarilo overiť. Skúste ďalší výber alebo zadajte súradnice.');
    };
    const select = (event: google.maps.places.PlaceSelectEvent) => {
      // The UI Kit has no documented text-change event. Disable editing while resolving
      // its ID; opening a new search has already cleared the previous draft point.
      if (widget.disabled) return;
      const current = ++request, version = revision.current;
      widget.disabled = true;
      setMessage('Overujeme súradnice vybraného miesta…');
      deadline = setTimeout(failure, 10_000);
      void placeLocation(library, event.place?.id).then(point => {
        if (disposed || request !== current || revision.current !== version) return;
        clearTimeout(deadline); callbacks.current.onPoint(id, point);
      }).catch(() => { if (!disposed && request === current && revision.current === version) failure(); });
    };
    widget.addEventListener('gmp-select', select);
    widget.addEventListener('gmp-error', failure);
    return () => {
      disposed = true; request++; clearTimeout(deadline);
      widget.removeEventListener('gmp-select', select); widget.removeEventListener('gmp-error', failure); widget.remove();
    };
  }, [id, label, library, config, revision]);
  return <div className="place-search">
    <div ref={container} />
    <p className="field-hint" role="status">{message}</p>
    <button type="button" className="text-button" onClick={onCancel}>Zrušiť vyhľadávanie: {label}</button>
  </div>;
}
