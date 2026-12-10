/** Google encoded polyline (precision 5); bounded before it reaches the map. */
export function decodePolyline(encoded: string) {
  if (!encoded.length || encoded.length > 100_000) throw new Error("Invalid route geometry");
  let index = 0, lat = 0, lng = 0;
  const points: { lat: number; lng: number }[] = [];
  function delta() {
    let value = 0, shift = 0, part: number;
    do {
      if (index >= encoded.length || shift > 25) throw new Error("Invalid route geometry");
      part = encoded.charCodeAt(index++) - 63;
      if (part < 0 || part > 63) throw new Error("Invalid route geometry");
      value += (part & 31) * 2 ** shift; shift += 5;
    } while (part >= 32);
    return value % 2 ? -(Math.floor(value / 2) + 1) : value / 2;
  }
  while (index < encoded.length) {
    lat += delta(); lng += delta();
    if (Math.abs(lat) > 9_000_000 || Math.abs(lng) > 18_000_000) throw new Error("Invalid route geometry");
    points.push({ lat: lat / 100_000, lng: lng / 100_000 });
  }
  if (points.length < 2) throw new Error("Invalid route geometry");
  return points;
}
export function routeGeometry(route: Record<string, unknown>): { encodedPolyline?: string; provider?: string } {
  if (route.provider != null && (typeof route.provider !== "string" || !/^[A-Za-z0-9_-]{1,64}$/.test(route.provider))) throw new Error("Invalid route provider");
  if (route.encodedPolyline == null) {
    if (typeof route.provider === "string" && /^(?:fixture_)?google_/.test(route.provider)) throw new Error("Missing Google route geometry");
    return route.provider == null ? {} : { provider: route.provider as string };
  }
  if (typeof route.encodedPolyline !== "string" || typeof route.provider !== "string" || !/^(?:fixture_)?google_/.test(route.provider)) throw new Error("Invalid route geometry");
  decodePolyline(route.encodedPolyline);
  return { provider: route.provider, encodedPolyline: route.encodedPolyline };
}
