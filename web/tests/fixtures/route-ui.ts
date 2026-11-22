import type { Page } from "@playwright/test";
export async function openRouteOptions(page: Page) {
  const options = page.locator(".route-advanced");
  if (!(await options.evaluate(node => (node as HTMLDetailsElement).open)))
    await options.locator(":scope > summary").click();
}

import { statusLabels } from "../../src/features/booking/booking-detail";
import type { BookingStatus } from "../../src/lib/api/bookings";
export const rideStatus = (page: Page, status: string) => page.getByRole("heading", { name: statusLabels[status as BookingStatus], exact: true });
