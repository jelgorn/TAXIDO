import { quoteFixture, quoteOwner, quoteRequest } from "./quote.ts";
export const bookingCustomer = "44444444-4444-4444-8444-444444444444";
/** Complete API fixture only; production amounts always come from the backend. */
export function bookingFixture(now = Date.now()) {
  const q = quoteFixture(quoteRequest,quoteOwner,now);
  const routeExpiresAt = new Date(now + 29 * 86_400_000).toISOString();
  return { bookingId: "55555555-5555-4555-8555-555555555555", customerId: bookingCustomer, quoteId: q.quoteId, status: "SEARCHING", paymentMethod: "CASH", createdAt: q.createdAt,
    contact: { name: "Fixture Customer", phoneNumber: "+421900123456" },
    price: { tariffVersionId: q.tariff.id, vehicleCategory: q.tariff.vehicleCategory, currency: "EUR", netTotal: q.breakdown.netTotal, vatTotal: q.breakdown.vatTotal, grossTotal: q.breakdown.grossTotal },
    stops: [{ position: 0, kind: "PICKUP", ...q.route.request.pickup, routeExpiresAt }, { position: 1, kind: "DROPOFF", ...q.route.request.dropoff, routeExpiresAt }] };
}
