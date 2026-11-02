import type { NextConfig } from "next";
const backendOrigin =
  process.env.TAXIDO_BACKEND_ORIGIN ?? "http://127.0.0.1:8081";
const origin = new URL(backendOrigin);
if (
  !["http:", "https:"].includes(origin.protocol) ||
  origin.username ||
  origin.password ||
  origin.pathname !== "/" || origin.search !== "" || origin.hash !== ""
)
  throw new Error(
    "TAXIDO_BACKEND_ORIGIN must be an HTTP(S) origin without credentials or path.",
  );
const config: NextConfig = {
  turbopack: { root: process.cwd() },
  async rewrites() {
    return [
      "/api/v1/web/auth/:operation(csrf|login|me|refresh|logout)",
      "/api/v1/web/auth/password-reset/:operation(request|confirm)",
      "/api/v1/web/auth/google",
      "/api/v1/web/auth/google/:operation(login|authorize|callback)",
      "/api/v1/auth/:operation(register|verify-email)",
      "/api/v1/auth/verification/resend",
      "/api/v1/customers/me",
      "/api/v1/public/ride-options",
      "/api/v1/quotes",
      "/api/v1/bookings",
      "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})",
      "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/cancel",
      "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/assignment",
      "/api/v1/bookings/:bookingId([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/driver-location",
    ].map((source) => ({ source, destination: `${origin.origin}${source.replace(/:([A-Za-z]+)\([^)]*\)/g, ":$1")}` }));
  },
};
export default config;
