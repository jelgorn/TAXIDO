/** Request contracts copied from the existing Spring controllers, not UI labels. */
export type CustomerProfile = {
  customerId: string;
  accountId: string;
  firstName: string;
  lastName: string;
  phoneNumber: string;
  preferredLanguage: "sk" | "en";
  createdAt: string;
  updatedAt: string;
};
export type CustomerCreate = Pick<
  CustomerProfile,
  "firstName" | "lastName" | "phoneNumber" | "preferredLanguage"
>;
export type CustomerPatch = Partial<CustomerCreate>;
export type Point = { latitude: number; longitude: number };
export type QuoteRequest = {
  pickup: Point;
  dropoff: Point;
  serviceType: "TAXI";
  vehicleCategory: "ECONOMY" | "BUSINESS" | "FIRST_CLASS" | "XXL";
  labels?: {name: string | null; formattedAddress: string | null; placeId: string | null; source: string}[];
  /** Token of the shown estimate: an unchanged route is quoted without a second Google route. */
  offerToken?: string;
};
export type BookingScope = "ACTIVE" | "HISTORY";
