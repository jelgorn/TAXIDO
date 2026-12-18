import { useEffect, useRef, useState, type Dispatch } from "react";
import { type RouteAction, type RouteDraft, type RouteField } from "./draft";
import { Feedback } from "../../components/design/Feedback";
import { feedback as messages, type FeedbackMessage } from "../../lib/feedback";
import { devicePoint, gpsMessage } from "./geolocation";
type Props = { draft: RouteDraft; dispatch: Dispatch<RouteAction>; field: RouteField; onMap?: (returnFocus: HTMLElement | null) => void };
export function PointTools({ draft, dispatch, field, onMap }: Props) {
  const label = field === "pickup" ? "vyzdvihnutia" : "cieľa", point = draft[field];
  const name = field === "pickup" ? "nástup" : "cieľ";
  const [permission, setPermission] = useState<PermissionState>();
  const [feedback, setFeedback] = useState({ revision: -1, message: null as FeedbackMessage | null, pending: false });
  const request = useRef(0);
  useEffect(() => () => { request.current++; }, [draft.revision]);
  const message = feedback.revision === draft.revision ? feedback.message : null;
  const pending = feedback.revision === draft.revision && feedback.pending;
  useEffect(() => {
    if (field !== "pickup") return;
    let active = true;
    let result: PermissionStatus | undefined;
    const update = () => {
      if (!active || !result) return;
      setPermission(result.state);
      if (result.state === "granted") setFeedback(value => value.message === messages.gpsDenied
        ? { ...value, message: null } : value);
    };
    void navigator.permissions?.query({ name: "geolocation" }).then(value => {
      if (!active) return;
      result = value;
      result.addEventListener("change", update);
      update();
    }).catch(() => {});
    return () => { active = false; result?.removeEventListener("change", update); };
  }, [field]);
  function gps() {
    const revision = draft.revision, current = ++request.current;
    const policy = (document as Document & { featurePolicy?: { allowsFeature(name: string): boolean } }).featurePolicy;
    if (policy?.allowsFeature("geolocation") === false || permission === "denied") {
      setPermission("denied");
      setFeedback({ revision, pending: false, message: gpsMessage(1) });
      return;
    }
    if (!navigator.geolocation) { setFeedback({ revision, pending: false, message: gpsMessage(2) }); return; }
    setFeedback({ revision, pending: true, message: null });
    navigator.geolocation.getCurrentPosition(position => {
      if (request.current !== current) return;
      const selected = devicePoint(position.coords);
      if (!selected) { setFeedback({ revision, pending: false, message: messages.gpsAccuracy }); return; }
      setFeedback({ revision, pending: false, message: null });
      dispatch({ type: "select", field, point: selected, source: "gps", revision });
    }, error => {
      if (request.current !== current) return;
      if (error.code === 1) setPermission("denied");
      setFeedback({ revision, pending: false, message: gpsMessage(error.code) });
    }, { enableHighAccuracy: true, timeout: 10_000, maximumAge: 0 });
  }
  function clear(button: HTMLButtonElement) {
    request.current++;
    const wrapper = button.closest<HTMLElement>(".address-field");
    if (wrapper) {
      wrapper.dataset.restoreInput = "true";
      delete wrapper.dataset.typing;
    }
    dispatch({ type: "clear", field });
    requestAnimationFrame(() => wrapper?.querySelector<HTMLElement>("input, gmp-basic-place-autocomplete")?.focus());
  }
  return <div className="route-point-actions" data-filled={!!(point.text || point.coordinates)}>
    <p className={point.source === "places" && !point.temporaryPlace ? "small point-status" : "sr-only"} role="status">{point.source === "places" && !point.temporaryPlace
      ? onMap ? "Iba náhľad. Vyberte samostatný bod na mape." : "Iba náhľad. Tento bod zatiaľ nemožno použiť na výpočet trasy."
      : point.coordinates ? `Poloha ${label} je potvrdená.` : point.text ? `Poloha ${label} nie je potvrdená.` : ""}</p>
    {message && <Feedback className="point-feedback" message={message} urgent />}
    {pending && <span className="sr-only" role="status">Zisťujeme polohu…</span>}
    <div className="address-slot">
      {field === "pickup" && <button type="button" className="route-icon address-locate"
        title={permission === "denied" ? "Pomoc s povolením polohy" : "Vaša poloha"}
        aria-label="Moja poloha – nástup" disabled={pending} onClick={gps}>
        {pending ? <span className="location-spinner" aria-hidden="true" /> :
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true"><circle cx="12" cy="12" r="7"/><circle cx="12" cy="12" r="2"/><path d="M12 1v4m0 14v4M1 12h4m14 0h4"/></svg>}
      </button>}
      <button type="button" className="route-icon address-clear" aria-label={`Odstrániť ${name}`}
        onClick={event => clear(event.currentTarget)}><span aria-hidden="true">×</span></button>
    </div>
    {(onMap || field === "pickup") && <div className="address-menu" onMouseDown={event => {
      // Keep focus on the address on pointer activation. Tab still reaches every action.
      if (event.target instanceof Element && event.target.closest("button")) event.preventDefault();
    }} role="group" aria-label={`Možnosti – ${name}`}>
      {field === "pickup" && permission !== "denied" && <button type="button" disabled={pending} onClick={gps}>
        {permission === "prompt" ? "Povoliť prístup k polohe" : "Vaša poloha"}
      </button>}
      {onMap && <button type="button" aria-label={field === "pickup" ? "Nástup na mape" : "Cieľ na mape"}
        aria-haspopup="dialog" onClick={event => onMap(event.currentTarget.closest(".address-field"))}>{point.coordinates && (point.source !== "places" || point.temporaryPlace)
          ? field === "pickup" ? "Upraviť miesto nástupu" : "Upraviť cieľ"
          : "Vybrať na mape"}</button>}
    </div>}
  </div>;
}
