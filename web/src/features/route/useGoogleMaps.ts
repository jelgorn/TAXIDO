import { useEffect, useState } from "react";
import { discardIdleMap } from "./map-instance";
import { loadMapConfig, type MapConfig } from "./map-config";
export type GoogleRuntime = {
  status: "loading" | "disabled" | "error" | "ready"; config: MapConfig | null;
  maps: google.maps.MapsLibrary | null; marker: google.maps.MarkerLibrary | null;
  places: google.maps.PlacesLibrary | null; placesError: boolean;
};
const initial: GoogleRuntime = { status: "loading", config: null, maps: null, marker: null, places: null, placesError: false };
/** Only mounted by explicit real map flows. The loader itself is a separate lazy chunk. */
export function useGoogleMaps(withPlaces = true, active = true) {
  const [runtime, setRuntime] = useState(initial);
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    if (!active) return;
    const abort = new AbortController();
    let deadline: ReturnType<typeof setTimeout> | undefined;
    let placesDeadline: ReturnType<typeof setTimeout> | undefined;
    let failed = false;
    const target = window as Window & { gm_authFailure?: () => void };
    const previous = target.gm_authFailure;
    const failure = () => { failed = true; discardIdleMap(); if (!abort.signal.aborted) setRuntime({ ...initial, status: "error" }); };
    target.gm_authFailure = failure;
    void (async () => {
      try {
        const config = await loadMapConfig(AbortSignal.any([abort.signal, AbortSignal.timeout(8_000)]));
        if (abort.signal.aborted) return;
        if (!config) { setRuntime({ ...initial, status: "disabled" }); return; }
        const { googleLibrary } = await import("./google-maps");
        if (abort.signal.aborted || failed) return;
        setRuntime(value => ({ ...value, config }));
        const mapFailed = () => {
          if (!abort.signal.aborted && !failed) setRuntime(value => ({ ...value, status: "error", maps: null, marker: null }));
        };
        let mapTimedOut = false;
        deadline = setTimeout(() => { mapTimedOut = true; mapFailed(); }, 15_000);
        const mapTask = Promise.all([googleLibrary(config, "maps"), googleLibrary(config, "marker")]).then(([maps, marker]) => {
          if (!abort.signal.aborted && !failed && !mapTimedOut) setRuntime(value => ({ ...value, config, maps, marker, status: "ready" }));
        }).catch(mapFailed).finally(() => clearTimeout(deadline));
        let placesTimedOut = false;
        const placesFailed = () => { if (!abort.signal.aborted && !failed) setRuntime(value => ({ ...value, placesError: true })); };
        if (withPlaces) placesDeadline = setTimeout(() => { placesTimedOut = true; placesFailed(); }, 15_000);
        const placesTask = withPlaces ? googleLibrary(config, "places").then(places => {
          if (!abort.signal.aborted && !failed && !placesTimedOut) setRuntime(value => ({ ...value, config, places }));
        }).catch(placesFailed).finally(() => clearTimeout(placesDeadline)) : Promise.resolve();
        await Promise.all([mapTask, placesTask]); clearTimeout(deadline);
      } catch { failure(); }
    })();
    return () => { abort.abort(); clearTimeout(deadline); clearTimeout(placesDeadline); if (target.gm_authFailure === failure) target.gm_authFailure = previous; };
  }, [attempt, withPlaces, active]);
  return { runtime, retry: () => { discardIdleMap(); setRuntime(initial); setAttempt(value => value + 1); } };
}
