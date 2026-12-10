import { useEffect, useRef, useState, type Dispatch } from "react";
import { type RouteAction, type RouteDraft, type RouteField } from "./draft";
import { devicePoint, gpsMessage } from "./geolocation";
import type { GoogleRuntime } from "./useGoogleMaps";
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
      if (!selected) { setFeedback({ revision, pending: false, message: "Poloha nie je dostatočne presná (vyžaduje sa najviac 100 m). Skúste znova, vyhľadajte adresu alebo použite mapu." }); return; }
      setFeedback({ revision, pending: false, message: "" });
      dispatch({ type: "select", field, point: selected, source: "gps", revision });
    }, error => { if (request.current === current) setFeedback({ revision, pending: false, message: gpsMessage(error.code) }); }, { enableHighAccuracy: true, timeout: 10_000, maximumAge: 0 });
  }
  return <div className="route-point-tools">
    <p className="small" role="status">{point.source === "places" ? "Miesto je vybrané z vyhľadávania." : point.coordinates ? 'Poloha ' + label + ' je potvrdená.' : 'Poloha ' + label + ' nie je potvrdená. Vyberte bod alebo použite polohu zariadenia.'}</p>
    {runtime.status === "ready" && <button type="button" className="textbtn" aria-pressed={draft.mapTarget === field}
      onClick={() => dispatch({ type: "map-target", field })}>Vybrať {field === "pickup" ? "nástup" : "cieľ"} na mape</button>}
    <button type="button" className="textbtn" disabled={!point.text && !point.coordinates}
      onClick={() => dispatch({ type: "clear", field })}>Odstrániť {field === "pickup" ? "nástup" : "cieľ"}</button>
    <button type="button" className="textbtn" disabled={pending} onClick={gps}>Použiť polohu zariadenia ako {field === "pickup" ? "vyzdvihnutie" : "cieľ"}</button>
    {message && <p className="small" role="status">{message}</p>}
  </div>;
}
export function RouteTools(props: Props) {
  return <details className="route-advanced"><summary>Ďalšie možnosti</summary><div className="route-tools"><PointTools {...props} field="pickup" /><PointTools {...props} field="dest" /></div></details>;
}
