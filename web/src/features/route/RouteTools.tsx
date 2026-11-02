import { useEffect, useRef, useState, type Dispatch } from "react";
import { manualPoint, type RouteAction, type RouteDraft, type RouteField } from "./draft";
import { devicePoint, gpsMessage } from "./geolocation";
import type { GoogleRuntime } from "./useGoogleMaps";
import { PlaceSearch } from "./PlaceSearch";
type Props = { draft: RouteDraft; dispatch: Dispatch<RouteAction>; runtime: GoogleRuntime };
function PointTools({ draft, dispatch, runtime, field }: Props & { field: RouteField }) {
  const label = field === "pickup" ? "vyzdvihnutia" : "cieľa", point = draft[field];
  const [feedback, setFeedback] = useState({ revision: -1, message: "", pending: false });
  const request = useRef(0);
  useEffect(() => () => { request.current++; }, [draft.revision]);
  const message = feedback.revision === draft.revision ? feedback.message : "";
  const pending = feedback.revision === draft.revision && feedback.pending;
  function gps() {
    const revision = draft.revision, current = ++request.current;
    if (!navigator.geolocation) { setFeedback({ revision, pending: false, message: gpsMessage(2) }); return; }
    setFeedback({ revision, pending: true, message: "Zisťujeme polohu na vašu žiadosť…" });
    navigator.geolocation.getCurrentPosition(position => {
      if (request.current !== current) return;
      const selected = devicePoint(position.coords);
      if (!selected) { setFeedback({ revision, pending: false, message: "Poloha nie je dostatočne presná (vyžaduje sa najviac 100 m). Zadajte súradnice alebo skúste znova." }); return; }
      setFeedback({ revision, pending: false, message: "" });
      dispatch({ type: "select", field, point: selected, source: "gps", revision });
    }, error => { if (request.current === current) setFeedback({ revision, pending: false, message: gpsMessage(error.code) }); }, { enableHighAccuracy: true, timeout: 10_000, maximumAge: 0 });
  }
  return <div className="route-point-tools">
    <p className="small" role="status">{point.coordinates ? `Poloha ${label} je overená (${point.source === "map" ? "bod na mape, nie overená poštová adresa" : point.source === "manual" ? "súradnice" : point.source === "gps" ? "GPS" : "Google"}): ${point.coordinates.latitude}, ${point.coordinates.longitude}.` : `Poloha ${label} nie je overená. Samotný text nestačí.`}</p>
    {runtime.status === "ready" && runtime.places && runtime.config && <button type="button" className="btn outline" onClick={() => dispatch({ type: "search", field })}>Vyhľadať adresu {label}</button>}
    {draft.search === field && runtime.status === "ready" && runtime.places && runtime.config && <PlaceSearch key={draft.revision} library={runtime.places} config={runtime.config} label={label} revision={draft.revision}
      onPoint={(selected, revision) => dispatch({ type: "select", field, point: selected, source: "places", revision })} onCancel={() => dispatch({ type: "cancel-search" })} />}
    {runtime.status === "ready" && <button type="button" className="textbtn" aria-pressed={draft.mapTarget === field}
      onClick={() => dispatch({ type: "map-target", field })}>Vybrať {field === "pickup" ? "nástup" : "cieľ"} na mape</button>}
    <button type="button" className="textbtn" disabled={!point.text && !point.coordinates}
      onClick={() => dispatch({ type: "clear", field })}>Odstrániť {field === "pickup" ? "nástup" : "cieľ"}</button>
    <details>
      <summary>Zadať súradnice {label}</summary>
      <div className="formgrid">
        <label className="field"><span>Šírka {label}</span><input inputMode="decimal" autoComplete="off" value={point.input.latitude} onChange={e => dispatch({ type: "manual", field, axis: "latitude", value: e.target.value })} /></label>
        <label className="field"><span>Dĺžka {label}</span><input inputMode="decimal" autoComplete="off" value={point.input.longitude} onChange={e => dispatch({ type: "manual", field, axis: "longitude", value: e.target.value })} /></label>
      </div>
      <p className="small">Desatinná bodka, najviac 7 desatinných miest. Šírka −90 až 90, dĺžka −180 až 180.</p>
      <button type="button" className="textbtn" onClick={() => {
        const selected = manualPoint(point.input);
        if (!selected) { setFeedback({ revision: draft.revision, pending: false, message: "Zadajte platnú šírku a dĺžku s najviac 7 desatinnými miestami." }); return; }
        dispatch({ type: "select", field, point: selected, source: "manual", revision: draft.revision });
      }}>Overiť súradnice {label}</button>
    </details>
    <button type="button" className="textbtn" disabled={pending} onClick={gps}>Použiť polohu zariadenia ako {field === "pickup" ? "vyzdvihnutie" : "cieľ"}</button>
    {message && <p className="small" role="status">{message}</p>}
  </div>;
}
export function RouteTools(props: Props) {
  return <div className="route-tools"><PointTools {...props} field="pickup" /><PointTools {...props} field="dest" /></div>;
}
