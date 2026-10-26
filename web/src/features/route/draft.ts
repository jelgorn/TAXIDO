export const vehicleCategories = { ECONOMY: 'Economy', BUSINESS: 'Business', FIRST_CLASS: 'First Class', XX7: 'XX7' } as const;
export type VehicleCategory = keyof typeof vehicleCategories;
export type RoutePoint = { latitude: number; longitude: number };
// Incomplete/invalid text belongs to the draft too; only validated points become numbers.
export type PointInput = { latitude: string; longitude: string };
export type PointId = 'pickup' | 'dropoff' | `stop-${string}`;
export type RouteDraft = { pickup: PointInput; dropoff: PointInput; stops: { id: PointId; point: PointInput }[]; vehicleCategory: VehicleCategory; quoteId: string | null };
export type QuoteRequest = { serviceType: 'TAXI'; vehicleCategory: VehicleCategory; pickup: RoutePoint; dropoff: RoutePoint; stops: RoutePoint[] };
export type PointErrors = Partial<Record<keyof PointInput | 'point', string>>;
export type DraftErrors = Partial<Record<PointId, PointErrors>>;
export type DraftAction =
  | { type: 'quote'; id: string | null }
  | { type: 'clear'; id: PointId }
  | { type: 'coordinate'; id: PointId; axis: keyof PointInput; value: string }
  | { type: 'point'; id: PointId; point: RoutePoint }
  | { type: 'add'; id: PointId }
  | { type: 'remove'; id: PointId }
  | { type: 'move'; id: PointId; direction: -1 | 1 }
  | { type: 'category'; value: VehicleCategory }
  | { type: 'reset' };

const blankPoint = (): PointInput => ({ latitude: '', longitude: '' });
export const newDraft = (): RouteDraft => ({ pickup: blankPoint(), dropoff: blankPoint(), stops: [], vehicleCategory: 'ECONOMY', quoteId: null });
export function routeEntries(draft: RouteDraft) {
  return [{ id: 'pickup' as PointId, label: 'Vyzdvihnutie', symbol: 'A', point: draft.pickup },
    ...draft.stops.map((stop, index) => ({ ...stop, label: `Zastávka ${index + 1}`, symbol: String(index + 1) })),
    { id: 'dropoff' as PointId, label: 'Cieľ', symbol: 'B', point: draft.dropoff }];
}

export function coordinateError(value: string, axis: keyof PointInput): string | undefined {
  if (!value.trim()) return 'Zadajte súradnicu.';
  if (!/^-?\d+(?:\.\d{1,7})?$/.test(value.trim())) return 'Použite desatinnú bodku a najviac 7 desatinných miest.';
  const limit = axis === 'latitude' ? 90 : 180;
  if (!Number.isFinite(Number(value)) || Math.abs(Number(value)) > limit) return `Zadajte hodnotu od −${limit} do ${limit}.`;
}
export function validPoint(input: PointInput): RoutePoint | null {
  return coordinateError(input.latitude, 'latitude') || coordinateError(input.longitude, 'longitude')
    ? null : { latitude: Number(input.latitude), longitude: Number(input.longitude) };
}
export function pointInput(point: RoutePoint): PointInput | null {
  if (!Number.isFinite(point.latitude) || Math.abs(point.latitude) > 90 || !Number.isFinite(point.longitude) || Math.abs(point.longitude) > 180) return null;
  return { latitude: String(Number(point.latitude.toFixed(7))), longitude: String(Number(point.longitude.toFixed(7))) };
}

export function validateDraft(draft: RouteDraft): DraftErrors {
  const errors: DraftErrors = {};
  const entries = routeEntries(draft);
  for (const [index, entry] of entries.entries()) {
    const latitude = coordinateError(entry.point.latitude, 'latitude');
    const longitude = coordinateError(entry.point.longitude, 'longitude');
    if (latitude || longitude) errors[entry.id] = { latitude, longitude };
    const point = validPoint(entry.point);
    const previous = index > 0 ? validPoint(entries[index - 1].point) : null;
    if (point && previous && point.latitude === previous.latitude && point.longitude === previous.longitude) {
      errors[entry.id] = { point: 'Susedné body musia mať rozdielnu polohu.' };
    }
  }
  if (draft.stops.length > 8) errors.dropoff = { ...errors.dropoff, point: 'Trasa môže mať najviac 8 zastávok.' };
  return errors;
}

export function toQuoteRequest(draft: RouteDraft): QuoteRequest | null {
  if (Object.keys(validateDraft(draft)).length || !Object.hasOwn(vehicleCategories, draft.vehicleCategory)) return null;
  return { serviceType: 'TAXI', vehicleCategory: draft.vehicleCategory, pickup: validPoint(draft.pickup)!,
    dropoff: validPoint(draft.dropoff)!, stops: draft.stops.map(stop => validPoint(stop.point)!) };
}

export function updateDraft(draft: RouteDraft, action: DraftAction): RouteDraft {
  if (action.type === 'quote') return { ...draft, quoteId: toQuoteRequest(draft) ? action.id : null };
  if (action.type === 'reset') return newDraft();
  if (action.type === 'category') return { ...draft, vehicleCategory: action.value, quoteId: null };
  if (action.type === 'add') {
    if (draft.stops.length >= 8 || !action.id.startsWith('stop-') || draft.stops.some(stop => stop.id === action.id)) return draft;
    return { ...draft, stops: [...draft.stops, { id: action.id, point: blankPoint() }], quoteId: null };
  }
  if (action.type === 'remove') return { ...draft, stops: draft.stops.filter(stop => stop.id !== action.id), quoteId: null };
  if (action.type === 'move') {
    const index = draft.stops.findIndex(stop => stop.id === action.id), next = index + action.direction;
    if (index < 0 || next < 0 || next >= draft.stops.length) return draft;
    const stops = [...draft.stops]; [stops[index], stops[next]] = [stops[next], stops[index]];
    return { ...draft, stops, quoteId: null };
  }
  const entry = routeEntries(draft).find(entry => entry.id === action.id);
  if (!entry) return draft;
  const point = action.type === 'clear' ? blankPoint() : action.type === 'point' ? pointInput(action.point) : { ...entry.point, [action.axis]: action.value };
  if (!point) return draft;
  return { ...draft, ...(action.id === 'pickup' || action.id === 'dropoff' ? { [action.id]: point }
    : { stops: draft.stops.map(stop => stop.id === action.id ? { ...stop, point } : stop) }), quoteId: null };
}
