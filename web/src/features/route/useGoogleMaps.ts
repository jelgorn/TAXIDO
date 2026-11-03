import { useEffect, useState } from "react";
import { loadMapConfig, type MapConfig } from "./map-config";
export type GoogleRuntime = {
  status: "loading" | "disabled" | "error" | "ready"; config: MapConfig | null;
  maps: google.maps.MapsLibrary | null; marker: google.maps.MarkerLibrary | null;
  places: google.maps.PlacesLibrary | null; placesError: boolean;
};
const initial: GoogleRuntime = { status: "loading", config: null, maps: null, marker: null, places: null, placesError: false };
/** Only mounted by explicit real map flows. The loader itself is a separate lazy chunk. */
export function useGoogleMaps(withPlaces = true) {
  const [runtime, setRuntime] = useState(initial);
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    const abort = new AbortController();
    let deadline: ReturnType<typeof setTimeout> | undefined;
    let failed = false;
    const target = window as Window & { gm_authFailure?: () => void };
    const previous = target.gm_authFailure;
    const failure = () => { failed = true; if (!abort.signal.aborted) setRuntime({ ...initial, status: "error", placesError: true }); };
    target.gm_authFailure = failure;
    void (async () => {
      try {
        const config = await loadMapConfig(AbortSignal.any([abort.signal, AbortSignal.timeout(8_000)]));
        if (abort.signal.aborted) return;
        if (!config) { setRuntime({ ...initial, status: "disabled" }); return; }
        const { googleLibrary } = await import("./google-maps");
        if (abort.signal.aborted || failed) return;
        deadline = setTimeout(failure, 15_000);
        const mapTask = Promise.all([googleLibrary(config, "maps"), googleLibrary(config, "marker")]).then(([maps, marker]) => {
          if (!abort.signal.aborted && !failed) setRuntime(value => ({ ...value, config, maps, marker, status: "ready" }));
        }).catch(failure);
        const placesTask = withPlaces ? googleLibrary(config, "places").then(places => {
          if (!abort.signal.aborted && !failed) setRuntime(value => ({ ...value, config, places }));
        }).catch(() => { if (!abort.signal.aborted && !failed) setRuntime(value => ({ ...value, placesError: true })); }) : Promise.resolve();
        await Promise.all([mapTask, placesTask]); clearTimeout(deadline);
      } catch { failure(); }
    })();
    return () => { abort.abort(); clearTimeout(deadline); if (target.gm_authFailure === failure) target.gm_authFailure = previous; };
  }, [attempt, withPlaces]);
  return { runtime, retry: () => { setRuntime(initial); setAttempt(value => value + 1); } };
}
