import { spring } from "./client";
import { session } from "./session";
import type {
  QuoteRequest,
  BookingScope,
} from "./contracts";
export { customerApi } from "./customer-profile";
/** Prepared ride adapters; not wired to the illustrative ride screens yet.
 * Unknown response types are intentional until their full DTOs are integrated. */
export const quoteApi = {
  create: (body: QuoteRequest) => spring.mutate("/api/v1/quotes", body, 201),
  get: (id: string) => session.get("/api/v1/quotes/" + encodeURIComponent(id)),
};
export const bookingApi = {
  list: (scope: BookingScope, cursor?: string) =>
    session.get(
      "/api/v1/bookings?" +
        new URLSearchParams({
          scope,
          limit: "20",
          ...(cursor ? { cursor } : {}),
        }),
    ),
  get: (id: string) => session.get("/api/v1/bookings/" + encodeURIComponent(id)),
};
