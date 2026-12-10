import type { Page } from "@playwright/test";
export async function openRouteOptions(page: Page) {
  const options = page.locator(".route-advanced");
  if (!(await options.evaluate(node => (node as HTMLDetailsElement).open)))
    await options.locator(":scope > summary").click();
}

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
  await openRouteOptions(page);
  const target = label === "vyzdvihnutia" ? "vyzdvihnutie" : "cieľ";
  const button = page.getByRole("button", { name: "Použiť polohu zariadenia ako " + target, exact: true });
  if (keyboard) await button.press("Enter");
  else await button.click();
}
