import { readFile } from "node:fs/promises";
import { configuredMap } from "@/features/route/map-config";

export async function GET() {
  if (process.env.NODE_ENV !== "development" || process.env.TAXIDO_LOCAL_GOOGLE_MAPS !== "true" ||
      process.env.TAXIDO_WEB_PREVIEW === "true") return new Response(null, { status: 404 });

  const headers = { "Cache-Control": "no-store" };
  try {
    const config = configuredMap(JSON.parse(await readFile(".env.google-demo.json", "utf8")));
    const temporaryPlaces = process.env.TAXIDO_LOCAL_PLACES_BOOKING_APPROVED === "true"
      && process.env.TAXIDO_DISPATCH_ZONES_ENABLED !== "true";
    return Response.json(config ? { ...config, temporaryPlaces } : { enabled: false }, { headers });
  } catch {
    return Response.json({ enabled: false }, { status: 503, headers });
  }
}
