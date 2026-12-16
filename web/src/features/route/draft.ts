import type { Point } from "../../lib/api/contracts.ts";

export type RouteField = "pickup" | "dest";
export type SelectionSource = "gps" | "places" | "map";
export type RoutePoint = {
  text: string; placeId?: string; coordinates: Point | null; source: SelectionSource | null; searchEpoch: number;
};
export type RouteDraft = { pickup: RoutePoint; dest: RoutePoint; revision: number; mapTarget: RouteField; search: RouteField | null; quoteId: string | null; stops?: Point[] };
const emptyPoint = (searchEpoch = 0): RoutePoint => ({ text: "", coordinates: null, source: null, searchEpoch });
export const emptyRoute = (): RouteDraft => ({ pickup: emptyPoint(), dest: emptyPoint(), revision: 0, mapTarget: "pickup", search: null, quoteId: null });

export function coordinatePoint(latitude: number, longitude: number): Point | null {
  if (!Number.isFinite(latitude) || !Number.isFinite(longitude) || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) return null;
  return { latitude: Number(latitude.toFixed(7)), longitude: Number(longitude.toFixed(7)) };
}
export function routeLabels(draft: RouteDraft) {
  const label = (source?: SelectionSource | null) => ({name:null,formattedAddress:null,placeId:null,source:source?.toUpperCase() ?? "UNKNOWN"});
  return [label(draft.pickup.source), ...(draft.stops ?? []).map(() => label()), label(draft.dest.source)];
}
export function routeReady(draft: RouteDraft) {
  if (draft.pickup.source === "places" || draft.dest.source === "places") return false;
  const a = draft.pickup.coordinates, b = draft.dest.coordinates;
  return !!a && !!b && (a.latitude !== b.latitude || a.longitude !== b.longitude);
}
export type RouteAction =
  | { type: "text"; field: RouteField; value: string }
  | { type: "search"; field: RouteField }
  | { type: "map-target"; field: RouteField } | { type: "clear"; field: RouteField }
  | { type: "cancel-search" }
  | { type: "select"; field: RouteField; point: Point; source: SelectionSource; revision: number; placeId?: string }
  | { type: "restore-quote"; pickup: Point; dropoff: Point; stops?: Point[] }
  | { type: "swap" } | { type: "reset" };
export function routeReducer(draft: RouteDraft, action: RouteAction): RouteDraft {
  const revision = draft.revision + 1;
  const base = { ...draft, revision, quoteId: null, search: null };
  if (action.type === "reset") return { ...emptyRoute(), revision, pickup: emptyPoint(revision), dest: emptyPoint(revision) };
  if (action.type === "swap") return { ...base, pickup: { ...draft.dest, searchEpoch: revision }, dest: { ...draft.pickup, searchEpoch: revision }, ...(draft.stops ? {stops:[...draft.stops].reverse()} : {}) };
  if (action.type === "restore-quote") return {
    ...base, mapTarget: "pickup", stops: action.stops,
    pickup: { ...emptyPoint(revision), coordinates: action.pickup, text: "Potvrdený nástup" },
    dest: { ...emptyPoint(revision), coordinates: action.dropoff, text: "Potvrdený cieľ" },
  };
  if (action.type === "cancel-search") return base;
  if (action.type === "map-target") return { ...base, mapTarget: action.field };
  if (action.type === "clear") return { ...base, [action.field]: emptyPoint(revision) };
  const previous = draft[action.field];
  if (action.type === "select") {
    if (action.revision !== draft.revision) return draft;
    const point = coordinatePoint(action.point.latitude, action.point.longitude);
    if (!point) return draft;
    if (action.source === "places" && !action.placeId?.trim()) return draft;
    const text = action.source === "places" ? "Miesto z vyhľadávania" : action.source === "map" ? "Bod vybraný na mape" : "Poloha zariadenia";
    return { ...base, mapTarget: action.field, [action.field]: { text, placeId: action.placeId, coordinates: point, source: action.source, searchEpoch: previous.searchEpoch } };
  }
  if (action.type === "text") return { ...base, [action.field]: { ...emptyPoint(previous.searchEpoch), text: action.value } };
  return { ...base, search: action.field, [action.field]: { ...emptyPoint(revision), text: previous.text } };
}
