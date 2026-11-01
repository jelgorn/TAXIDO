import type { NextConfig } from "next";
const backendOrigin =
  process.env.TAXIDO_BACKEND_ORIGIN ?? "http://127.0.0.1:8081";
const origin = new URL(backendOrigin);
if (
  !["http:", "https:"].includes(origin.protocol) ||
  origin.username ||
  origin.password ||
  origin.pathname !== "/"
)
  throw new Error(
    "TAXIDO_BACKEND_ORIGIN must be an HTTP(S) origin without credentials or path.",
  );
const config: NextConfig = {
  turbopack: { root: process.cwd() },
  async rewrites() {
    return [
      { source: "/api/:path*", destination: `${origin.origin}/api/:path*` },
    ];
  },
};
export default config;
