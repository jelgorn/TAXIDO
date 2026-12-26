import type { NextConfig } from "next";
import { PHASE_DEVELOPMENT_SERVER } from "next/constants.js";

export function backendOrigin(env: Record<string, string | undefined>, phase: string): URL {
  const preview = env.TAXIDO_WEB_PREVIEW === "true";
  if (preview && phase !== PHASE_DEVELOPMENT_SERVER)
    throw new Error("Design preview is allowed only in next dev; production builds require the real backend.");
  if (env.NEXT_PUBLIC_BACKEND_ENABLED !== (preview ? "false" : "true"))
    throw new Error("Set NEXT_PUBLIC_BACKEND_ENABLED=true, or explicitly use TAXIDO_WEB_PREVIEW=true with backend disabled in next dev.");
  if (!preview && !env.TAXIDO_BACKEND_ORIGIN)
    throw new Error("TAXIDO_BACKEND_ORIGIN is required; there is no production fallback.");
  const origin = new URL(env.TAXIDO_BACKEND_ORIGIN ?? "http://127.0.0.1:8081");
  if (!["http:", "https:"].includes(origin.protocol) || origin.username || origin.password ||
      origin.pathname !== "/" || origin.search !== "" || origin.hash !== "")
    throw new Error("TAXIDO_BACKEND_ORIGIN must be an HTTP(S) origin without credentials or path.");
  return origin;
}
export default function configuration(phase: string): NextConfig {
  const origin = backendOrigin(process.env, phase);
  return {
    devIndicators: false,
    turbopack: { root: process.cwd() },
    async rewrites() {
      if (process.env.TAXIDO_WEB_PREVIEW === "true") return [];
      const backend = [
        "/api/v1/web/auth/:operation(csrf|login|me|refresh|logout)",
        "/api/v1/web/auth/password-reset/:operation(request|confirm)",
        "/api/v1/web/auth/google",
        "/api/v1/web/auth/google/:operation(login|authorize|callback)",
        "/api/v1/web/auth/registration/complete",
        "/api/v1/auth/registration",
        "/api/v1/auth/registration/:operation(resend|verify)",
        "/api/v1/customers/me",
        "/api/v1/public/ride-options",
        "/api/v1/quotes",
        "/api/v1/quotes/:quoteId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})",
        "/api/v1/bookings",
        "/api/v1/payments/methods",
        "/api/v1/payment-intents",
        "/api/v1/payment-intents/:intentId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})",
        "/api/v1/payment-intents/:intentId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/reconcile",
        "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/payment",
        "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})",
        "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/cancel",
        "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/:operation(replacement|end-request|problem)",
        "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/assignment",
        "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/rating",
        "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/driver-image",
        "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/driver-location",
      ].map((source) => ({ source, destination: `${origin.origin}${source.replace(/:([A-Za-z]+)\([^)]*\)/g, ":$1")}` }));
      // The operations API is reachable through this web only where the panel was explicitly switched on.
      if (process.env.TAXIDO_OPERATIONS_PANEL === "true")
        backend.push({ source: "/api/v1/admin/operations/:path*", destination: `${origin.origin}/api/v1/admin/operations/:path*` });
      if (phase !== PHASE_DEVELOPMENT_SERVER || process.env.TAXIDO_LOCAL_GOOGLE_MAPS !== "true") return backend;
      return {
        beforeFiles: [{ source: "/map-config.json", destination: "/local-map-config" }],
        afterFiles: backend,
        fallback: [],
      };
    },
  };
}
