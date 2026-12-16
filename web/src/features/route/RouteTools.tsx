import { useEffect, useRef, useState, type Dispatch } from "react";
import { type RouteAction, type RouteDraft, type RouteField } from "./draft";
import { devicePoint, gpsMessage } from "./geolocation";
type Props = { draft: RouteDraft; dispatch: Dispatch<RouteAction>; field: RouteField; onMap?: () => void };
export function PointTools({ draft, dispatch, field, onMap }: Props) {
  const label = field === "pickup" ? "vyzdvihnutia" : "cieľa", point = draft[field];
  const name = field === "pickup" ? "nástup" : "cieľ";
  const [feedback, setFeedback] = useState({ revision: -1, message: "", pending: false });
  const request = useRef(0);
  useEffect(() => () => { request.current++; }, [draft.revision]);
  const message = feedback.revision === draft.revision ? feedback.message : "";
  const pending = feedback.revision === draft.revision && feedback.pending;
  function gps() {
    const revision = draft.revision, current = ++request.current;
    if (!navigator.geolocation) { setFeedback({ revision, pending: false, message: gpsMessage(2, !!onMap) }); return; }
    setFeedback({ revision, pending: true, message: "Zisťujeme polohu…" });
    navigator.geolocation.getCurrentPosition(position => {
      if (request.current !== current) return;
      const selected = devicePoint(position.coords);
      if (!selected) { setFeedback({ revision, pending: false, message: "Poloha nie je dostatočne presná. Skúste ju zistiť znova." }); return; }
      setFeedback({ revision, pending: false, message: "" });
      dispatch({ type: "select", field, point: selected, source: "gps", revision });
    }, error => { if (request.current === current) setFeedback({ revision, pending: false, message: gpsMessage(error.code, !!onMap) }); }, { enableHighAccuracy: true, timeout: 10_000, maximumAge: 0 });
  }
  return <div className="route-point-actions">
    <p className="small point-status" role="status">{point.source === "places"
      ? "Náhľad adresy. Bod potvrďte na mape alebo použite polohu."
      : point.coordinates ? `Poloha ${label} je potvrdená.` : point.text ? `Poloha ${label} nie je potvrdená.` : ""}</p>
    {message && <p className="small point-feedback" role="status">{message}</p>}
    <div className="point-actions">
      {onMap && <button type="button" className="textbtn" aria-haspopup="dialog" onClick={event => { event.currentTarget.focus(); onMap(); }}>{field === "pickup" ? "Nástup na mape" : "Cieľ na mape"}</button>}
      <button type="button" className="textbtn" aria-label={`Moja poloha – ${name}`} disabled={pending} onClick={gps}>Moja poloha</button>
      {(point.text || point.coordinates) && <button type="button" className="textbtn" aria-label={`Odstrániť ${name}`}
        onClick={() => dispatch({ type: "clear", field })}>Odstrániť</button>}
    </div>
  </div>;
}
