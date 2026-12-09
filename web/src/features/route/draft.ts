import type { Point } from "../../lib/api/contracts.ts";

export type RouteField = "pickup" | "dest";
export type SelectionSource = "manual" | "gps" | "places" | "map";
export type RoutePoint = {
  text: string; name?: string; placeId?: string; coordinates: Point | null; source: SelectionSource | null; selectionId: number;
  input: { latitude: string; longitude: string };
};
export type RouteDraft = { pickup: RoutePoint; dest: RoutePoint; revision: number; mapTarget: RouteField; search: RouteField | null; quoteId: string | null };
const emptyPoint = (selectionId = 0): RoutePoint => ({ text: "", coordinates: null, source: null, selectionId, input: { latitude: "", longitude: "" } });
export const emptyRoute = (): RouteDraft => ({ pickup: emptyPoint(), dest: emptyPoint(), revision: 0, mapTarget: "pickup", search: null, quoteId: null });

export function coordinatePoint(latitude: number, longitude: number): Point | null {
  if (!Number.isFinite(latitude) || !Number.isFinite(longitude) || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) return null;
  return { latitude: Number(latitude.toFixed(7)), longitude: Number(longitude.toFixed(7)) };
}
export function manualPoint(input: RoutePoint["input"]): Point | null {
  const decimal = /^[+-]?\d{1,3}(?:\.\d{1,7})?$/;
  if (!decimal.test(input.latitude.trim()) || !decimal.test(input.longitude.trim())) return null;
  return coordinatePoint(Number(input.latitude), Number(input.longitude));
}
export function routeLabels(draft: RouteDraft) {
  return [draft.pickup,draft.dest].map(p => ({name:p.source === "places" ? p.name ?? null : null,formattedAddress:p.source === "places" ? p.text : null,placeId:p.placeId ?? null,source:p.source?.toUpperCase() ?? "UNKNOWN"}));
}
export function routeReady(draft: RouteDraft) {
  const a = draft.pickup.coordinates, b = draft.dest.coordinates;
  return draft.pickup.source !== "places" && draft.dest.source !== "places" && !!a && !!b && (a.latitude !== b.latitude || a.longitude !== b.longitude);
}
export type RouteAction =
  | { type: "text"; field: RouteField; value: string }
  | { type: "manual"; field: RouteField; axis: "latitude" | "longitude"; value: string }
  | { type: "search"; field: RouteField }
  | { type: "map-target"; field: RouteField } | { type: "clear"; field: RouteField }
  | { type: "cancel-search" }
  | { type: "select"; field: RouteField; point: Point; source: SelectionSource; revision: number; address?: string; name?: string; placeId?: string }
  | { type: "swap" } | { type: "reset" };
export function routeReducer(draft: RouteDraft, action: RouteAction): RouteDraft {
  const revision = draft.revision + 1;
  const base = { ...draft, revision, quoteId: null, search: null };
  if (action.type === "reset") return { ...emptyRoute(), revision, pickup: emptyPoint(revision), dest: emptyPoint(revision) };
  if (action.type === "swap") return { ...base, pickup: draft.dest, dest: draft.pickup };
  if (action.type === "cancel-search") return base;
  if (action.type === "map-target") return { ...base, mapTarget: action.field };
  if (action.type === "clear") return { ...base, [action.field]: emptyPoint(revision) };
  const previous = draft[action.field];
  if (action.type === "select") {
    if (action.revision !== draft.revision) return draft;
    const point = coordinatePoint(action.point.latitude, action.point.longitude);
    if (!point) return draft;
    if (action.source === "places" && (!action.address?.trim() || !action.placeId?.trim())) return draft;
    const text = action.source === "places" ? action.address!.trim() : action.source === "map" ? "Bod vybraný na mape" : action.source === "gps" ? "Poloha zariadenia" : "Poloha zo súradníc";
    return { ...base, mapTarget: action.field, [action.field]: { text, name: action.source === "places" ? action.name : undefined, placeId: action.source === "places" ? action.placeId : undefined, coordinates: point, source: action.source, selectionId: revision,
      input: { latitude: String(point.latitude), longitude: String(point.longitude) } } };
  }
  const point = { ...previous, name: undefined, placeId: undefined, coordinates: null, source: null, selectionId: revision };
  if (action.type === "text") return { ...base, [action.field]: { ...emptyPoint(revision), text: action.value } };
  if (action.type === "manual") return { ...base, [action.field]: { ...point, input: { ...previous.input, [action.axis]: action.value } } };
  return { ...base, search: action.field, [action.field]: { ...emptyPoint(revision), text: previous.text } };
}
