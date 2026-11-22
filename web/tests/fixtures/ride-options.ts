import type { RideOptions } from "../../src/lib/api/ride-options.ts";
/** Synthetic API contract fixture only; never imported by application code. */
export function rideOptionsFixture(now = Date.now()): RideOptions {
  return {
    calculatedAt: new Date(now).toISOString(), expiresAt: new Date(now + 90_000).toISOString(), acceptanceGuaranteed: false,
    route: { distanceMeters: 4870, durationSeconds: 846 },
    categories: [
      { category: "ECONOMY", grossTotal: 11.37, currency: "EUR", availability: "AVAILABILITY_UNKNOWN" },
      { category: "BUSINESS", grossTotal: 18.62, currency: "EUR", availability: "SERVICE_NOT_READY" },
      { category: "FIRST_CLASS", grossTotal: 24.81, currency: "EUR", availability: "NO_NEARBY_DRIVER" },
      { category: "XX7", grossTotal: 16.43, currency: "EUR", availability: "CANDIDATE_DETECTED" },
    ],
  };
}
