import type { Page } from "@playwright/test";

import { statusLabels } from "../../src/features/booking/booking-detail";
import type { BookingStatus } from "../../src/lib/api/bookings";
export const rideStatus = (page: Page, status: string) => page.getByRole("heading", { name: statusLabels[status as BookingStatus], exact: true });

export async function selectFixtureLocation(page: Page, label: string, latitude: string, longitude: string, keyboard = false) {
  await page.evaluate(({ latitude, longitude }) => {
    Object.defineProperty(navigator, "geolocation", { configurable: true, value: {
      getCurrentPosition: (success: PositionCallback) => success({
        coords: { latitude: Number(latitude), longitude: Number(longitude), accuracy: 10 },
      } as GeolocationPosition),
    } });
  }, { latitude, longitude });
  const target = label === "vyzdvihnutia" ? "nástup" : "cieľ";
  const button = page.getByRole("button", { name: "Moja poloha – " + target, exact: true });
  if (keyboard) await button.press("Enter");
  else await button.click();
}
