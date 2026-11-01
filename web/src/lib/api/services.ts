import { spring } from "./client";
import type {
  CustomerCreate,
  CustomerPatch,
  QuoteRequest,
  BookingScope,
} from "./contracts";
/** Prepared adapters; not wired to the illustrative ride/profile screens yet.
 * Unknown response types are intentional until their full DTOs are integrated. */
export const customerApi = {
  get: () => spring.get("/api/v1/customers/me"),
  create: (body: CustomerCreate) =>
    spring.mutate("/api/v1/customers/me", body, [200, 201]),
  patch: (body: CustomerPatch) =>
    spring.mutate("/api/v1/customers/me", body, 200, "PATCH"),
};
export const quoteApi = {
  create: (body: QuoteRequest) => spring.mutate("/api/v1/quotes", body, 201),
  get: (id: string) => spring.get("/api/v1/quotes/" + encodeURIComponent(id)),
};
export const bookingApi = {
  list: (scope: BookingScope, cursor?: string) =>
    spring.get(
      "/api/v1/bookings?" +
        new URLSearchParams({
          scope,
          limit: "20",
          ...(cursor ? { cursor } : {}),
        }),
    ),
  get: (id: string) => spring.get("/api/v1/bookings/" + encodeURIComponent(id)),
};
