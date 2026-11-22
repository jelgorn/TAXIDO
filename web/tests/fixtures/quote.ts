import type { QuoteRequest } from "../../src/lib/api/contracts.ts";
export const quoteRequest: QuoteRequest = { pickup: { latitude: 48.1, longitude: 17.1 }, dropoff: { latitude: 48.2, longitude: 17.2 }, stops: [], serviceType: "TAXI", vehicleCategory: "ECONOMY" };
export const quoteOwner = "11111111-1111-4111-8111-111111111111";
/** Complete Spring PriceQuote fixture, not a server pricing calculation. */
export function quoteFixture(request = quoteRequest, owner = quoteOwner, now = Date.now(), gross = 18.45) {
  const net = gross === 18.45 ? 15 : gross === 11.37 ? 9.24 : 20;
  const rate = gross === 18.45 ? 1.5 : gross === 11.37 ? 0.9244 : 2;
  return { quoteId: "22222222-2222-4222-8222-222222222222", ownerAccountId: owner,
    route: { request: { pickup: request.pickup, dropoff: request.dropoff, stops: request.stops ?? [] }, distanceMeters: 10000, durationSeconds: 600,
      pickupRegionCode: "FIXTURE", pickupMunicipalityCode: "CITY", dropoffMunicipalityCode: "CITY", provider: "isolated_fixture" },
    tariff: { id: "33333333-3333-4333-8333-333333333333", versionNumber: 1, regionCode: "FIXTURE", serviceType: "TAXI", vehicleCategory: request.vehicleCategory,
      currency: "EUR", algorithm: "LEGACY_KM_MIN_V1", entryFeeNet: 0, fixedFeeNet: 0, perMinuteNet: 0, perKmNet: rate, outsidePerKmNet: rate,
      minimumNet: 6, vatPercent: 23, validFrom: new Date(now - 60000).toISOString(), validUntil: new Date(now + 86400000).toISOString(), status: "ACTIVE" },
    currency: "EUR", breakdown: { entryFeeNet: 0, fixedFeeNet: 0, timeChargeNet: 0, surchargeNet: 0, perKmNetUsed: rate, outsideRateApplied: false,
      distanceChargeNet: net, minimumAdjustmentNet: 0, vatPercent: 23, netTotal: net, vatTotal: Number((gross - net).toFixed(2)), grossTotal: gross },
    createdAt: new Date(now).toISOString(), expiresAt: new Date(now + 300000).toISOString() };
}
