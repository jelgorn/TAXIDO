import { expect, type Locator, type Page } from "@playwright/test";

import { statusLabels } from "../../src/features/booking/booking-detail";
import { devicePoint } from "../../src/features/route/geolocation";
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
  // GPS is a pickup action. Move it to the destination with the real swap control.
  const swap = page.getByRole("button", { name: "Vymeniť miesto vyzdvihnutia a cieľ" });
  const destination = label === "cieľa";
  if (destination && await swap.isEnabled()) await swap.click();
  let button = page.getByRole("button", { name: "Moja poloha – nástup", exact: true });
  const locate = page.getByRole("button", { name: /^(Vaša poloha|Povoliť prístup k polohe)$/ });
  if (!await button.isVisible() && await page.locator(".address-field").count()) {
    await focusAddress(page, "pickup");
    button = locate;
  }
  if (keyboard) await button.press("Enter");
  else await button.click();
  if (devicePoint({ latitude: Number(latitude), longitude: Number(longitude), accuracy: 10 })) {
    await expect(page.locator(".route-point-actions").first()).toHaveAttribute("data-filled", "true");
  }
  if (destination) {
    await swap.click();
    await expect(page.locator(".route-point-actions").nth(1)).toHaveAttribute("data-filled", "true");
  }
}

// The server renders controls before React attaches their handlers; a click or key press that early is lost.
export async function hydrated(element: Locator) {
  await expect.poll(() => element.evaluate(node => Object.keys(node).some(key => key.startsWith("__reactProps")))).toBe(true);
}

export async function focusAddress(page: Page, field: "pickup" | "dest") {
  const box = page.locator(".address-field").nth(field === "pickup" ? 0 : 1);
  await hydrated(box);
  await box.locator("input:visible, gmp-basic-place-autocomplete:visible, .place-detail[tabindex]:visible, .address-edit:visible").first().focus();
}

export async function openRouteMap(page: Page, field: "pickup" | "dest") {
  await focusAddress(page, field);
  await page.getByRole("button", { name: field === "pickup" ? "Nástup na mape" : "Cieľ na mape", exact: true }).click();
}
