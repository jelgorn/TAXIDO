import type { Point } from "../../lib/api/contracts.ts";

export type RouteField = "pickup" | "dest";
export type SelectionSource = "gps" | "places" | "map";
export type RoutePoint = {
  text: string; placeId?: string; coordinates: Point | null; source: SelectionSource | null; searchEpoch: number; temporaryPlace?: boolean;
};
export type RouteDraft = { pickup: RoutePoint; dest: RoutePoint; revision: number; mapTarget: RouteField; search: RouteField | null; quoteId: string | null; stops?: Point[]; placesStops?: boolean[] };
const emptyPoint = (searchEpoch = 0): RoutePoint => ({ text: "", coordinates: null, source: null, searchEpoch });
export const emptyRoute = (): RouteDraft => ({ pickup: emptyPoint(), dest: emptyPoint(), revision: 0, mapTarget: "pickup", search: null, quoteId: null });

export function coordinatePoint(latitude: number, longitude: number): Point | null {
  if (!Number.isFinite(latitude) || !Number.isFinite(longitude) || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) return null;
  return { latitude: Number(latitude.toFixed(7)), longitude: Number(longitude.toFixed(7)) };
}
export function routeLabels(draft: RouteDraft) {
  const label = (source?: SelectionSource | null, placeId?: string) => ({name:null,formattedAddress:null,placeId:placeId ?? null,source:source?.toUpperCase() ?? "UNKNOWN"});
  return [label(draft.pickup.source,draft.pickup.placeId), ...(draft.stops ?? []).map((_, i) => label(draft.placesStops?.[i] ? "places" : null)), label(draft.dest.source,draft.dest.placeId)];
}
export function routePointReady(point: RoutePoint) {
  return !!point.coordinates && (point.source !== "places" || point.temporaryPlace === true);
}
export function estimateRequest(draft: RouteDraft) {
  const labels = routeLabels(draft);
  return { pickup: draft.pickup.coordinates!, dropoff: draft.dest.coordinates!, stops: draft.stops ?? [],
    ...(labels.some(label => label.source === "PLACES") ? { labels } : {}) };
}
export function routeEstimateKey(draft: RouteDraft) {
  const key = ({ coordinates, source, placeId, temporaryPlace }: RoutePoint) =>
    coordinates ? [coordinates, source, placeId, temporaryPlace] : null;
  return [key(draft.pickup), key(draft.dest), draft.stops ?? [], draft.placesStops ?? []];
}
export function routeReady(draft: RouteDraft) {
  if (draft.search || !routePointReady(draft.pickup) || !routePointReady(draft.dest)) return false;
  const a = draft.pickup.coordinates, b = draft.dest.coordinates;
  return !!a && !!b && (a.latitude !== b.latitude || a.longitude !== b.longitude);
}
export type RouteAction =
  | { type: "text"; field: RouteField; value: string }
  | { type: "search"; field: RouteField }
  | { type: "clear"; field: RouteField }
  | { type: "cancel-search" }
  | { type: "select"; field: RouteField; point: Point; source: SelectionSource; revision: number; expectedPoint?: RoutePoint; placeId?: string; temporaryPlace?: boolean }
  | { type: "restore-quote"; pickup: Point; dropoff: Point; stops?: Point[]; placesPositions?: number[] }
  | { type: "swap" } | { type: "reset" };
export function routeReducer(draft: RouteDraft, action: RouteAction): RouteDraft {
  const revision = draft.revision + 1;
  const base = { ...draft, revision, quoteId: null, search: null };
  if (action.type === "reset") return { ...emptyRoute(), revision, pickup: emptyPoint(revision), dest: emptyPoint(revision) };
  if (action.type === "swap") return { ...base, pickup: { ...draft.dest, searchEpoch: revision }, dest: { ...draft.pickup, searchEpoch: revision },
    ...(draft.stops ? {stops:[...draft.stops].reverse()} : {}), ...(draft.placesStops ? {placesStops:[...draft.placesStops].reverse()} : {}) };
  if (action.type === "restore-quote") {
    const restored = (coordinates: Point, text: string, index: number): RoutePoint => ({
      ...emptyPoint(revision), coordinates, text,
      ...(action.placesPositions?.includes(index) ? { source: "places", temporaryPlace: true } : {}),
    });
    return { ...base, mapTarget: "pickup", stops: action.stops,
      placesStops: action.stops?.map((_, i) => action.placesPositions?.includes(i + 1) === true),
      pickup: restored(action.pickup, "Potvrdený nástup", 0),
      dest: restored(action.dropoff, "Potvrdený cieľ", (action.stops?.length ?? 0) + 1),
    };
  }
  if (action.type === "cancel-search") return draft.search
    ? { ...base, [draft.search]: { ...draft[draft.search], searchEpoch: revision } } : base;
  if (action.type === "clear") return { ...base, [action.field]: emptyPoint(revision) };
  const previous = draft[action.field];
  if (action.type === "select") {
    // Independent callbacks may finish in the same render. A replaced field never accepts an older result.
    if (action.expectedPoint ? action.expectedPoint !== previous : action.revision !== draft.revision) return draft;
    const point = coordinatePoint(action.point.latitude, action.point.longitude);
    if (!point) return draft;
    if (action.source === "map" && previous.source === "places" && previous.temporaryPlace) {
      return { ...base, mapTarget: action.field, [action.field]: {
        ...emptyPoint(revision), coordinates: point, text: "Bod spresnený na mape", source: "places", temporaryPlace: true,
      } };
    }
    if (action.source === "places" && !action.placeId?.trim()) return draft;
    const text = action.source === "places" ? "Bod podľa adresy" : action.source === "map" ? "Bod vybraný na mape" : "Poloha zariadenia";
    return { ...base, search: draft.search === action.field ? null : draft.search, mapTarget: action.field, [action.field]: { text, placeId: action.placeId, coordinates: point, source: action.source,
      searchEpoch: action.source === "places" ? previous.searchEpoch : revision, ...(action.temporaryPlace ? { temporaryPlace: true } : {}) } };
  }
  if (action.type === "text") return { ...base, [action.field]: { ...emptyPoint(previous.searchEpoch), text: action.value } };
  return { ...base, search: action.field };
}
