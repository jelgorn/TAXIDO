import Image from "next/image";

export function GoogleRouteAttribution({ provider }: { provider?: string }) {
  if (!provider?.startsWith("google_")) return null;
  return (
    <Image
      className="google-route-attribution"
      src="/assets/google-maps-attribution.png"
      alt="Google Maps"
      width={98}
      height={18}
      unoptimized
    />
  );
}
