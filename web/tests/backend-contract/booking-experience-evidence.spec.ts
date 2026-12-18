import { expect, test } from "@playwright/test";
import { join } from "node:path";
import { fixture } from "../fixtures/route";
import { rideOptionsFixture } from "../fixtures/ride-options";
import { openRouteMap } from "../fixtures/route-ui";

const folder = process.env.TAXIDO_BOOKING_EXPERIENCE_EVIDENCE;
const phase = process.env.TAXIDO_BOOKING_EXPERIENCE_PHASE ?? "after";
test.skip(!folder, "Explicit synthetic booking experience capture");

for (const width of [390, 1440]) test(`synthetic booking experience at ${width}px`, async ({ page }) => {
  await fixture(page, true);
  let failing = false;
  let releaseRoute = () => {};
  const draw = new Promise<void>(resolve => { releaseRoute = resolve; });
  await page.route("**/public/ride-options", async route => {
    await draw;
    const result = rideOptionsFixture();
    Object.assign(result.route, { provider: "google_test", encodedPolyline: "_pqdH_zjgB_pR_pR" });
    return route.fulfill(failing ? { status: 503, json: { code: "ROUTING_UNAVAILABLE" } } : { json: result });
  });
  await page.addInitScript(() => Object.defineProperty(navigator, "geolocation", {
    value: { getCurrentPosition: (_ok: unknown, fail: (error: { code: number }) => void) => fail({ code: 1 }) },
  }));
  await page.setViewportSize({ width, height: width < 768 ? 844 : 980 });
  async function capture(name: string) {
    await page.evaluate(() => document.fonts.ready);
    await page.screenshot({ path: join(folder!, `${phase}-${width}-${name}.png`), animations: "disabled" });
  }
  await page.goto("/");
  await expect(page.getByRole("button", { name: "Zobraziť ceny" })).toBeVisible();
  await capture("landing");
  await page.goto("/jazda");
  const input = page.locator("gmp-basic-place-autocomplete").first().getByRole("textbox");
  await expect(input).toBeVisible();
  const field = page.locator(".address-field").first();
  const emptyHeight = (await field.boundingBox())!.height;
  const frameHeight = () => field.evaluate(node => Number.parseFloat(getComputedStyle(node, "::before").height));
  const emptyFrame = await frameHeight();
  const swap = page.getByRole("button", { name: "Vymeniť miesto vyzdvihnutia a cieľ" });
  const swapBefore = (await swap.boundingBox())!.y;
  await capture("empty");
  await input.click();
  await capture("editor");
  await input.fill("Námestie");
  const prediction = page.getByRole("button", { name: "Námestie SNP", exact: true });
  await expect(prediction).toBeVisible();
  await capture("predictions");
  await prediction.click();
  await expect(page.locator("gmp-place-address").first()).toBeVisible();
  const selectedHeight = (await field.boundingBox())!.height;
  const selectedFrame = await frameHeight();
  const swapAfter = (await swap.boundingBox())!.y;
  await capture("one-place");
  await page.getByRole("button", { name: "Odstrániť nástup" }).click();
  await page.getByRole("button", { name: "Moja poloha – nástup" }).click();
  await expect(page.locator(".point-feedback")).toContainText("Prístup k polohe ste nepovolili");
  await capture("gps-denied");
  await openRouteMap(page, "pickup");
  await expect(page.locator("dialog:modal")).toBeVisible();
  await capture("map-editor");
  await page.getByRole("button", { name: "Potvrdiť miesto nástupu" }).click();
  await openRouteMap(page, "dest");
  await page.evaluate(() => Reflect.get(window, "__routeGoogle").instances.at(-1).emit("click", { latLng: { lat: () => 48.16, lng: () => 17.12 } }));
  await page.getByRole("button", { name: "Potvrdiť cieľ", exact: true }).click();
  await expect(page.getByText("Bod vybraný na mape", { exact: true })).toHaveCount(2);
  await capture("two-points");
  const oldContinue = page.getByRole("button", { name: "Zobraziť jazdy", exact: true });
  if (phase === "before") await oldContinue.click();
  const started = Date.now();
  releaseRoute();
  await expect(page.getByText(/km · približne/)).toBeVisible();
  await expect(page.getByRole("button", { name: "Zobraziť celú trasu" })).toBeVisible();
  console.log("SYNTHETIC LAYOUT", JSON.stringify({ width, phase, emptyHeight, selectedHeight, emptyFrame, selectedFrame, swapDelta: swapAfter - swapBefore, releasedToVisibleMs: Date.now() - started }));
  await capture("route");
  await page.getByRole("button", { name: "Vybrať Comfort", exact: true }).click();
  await capture("vehicles");
  await page.getByRole("button", { name: "Pokračovať", exact: true }).click();
  await expect(page.locator(".checkout-summary")).toBeVisible();
  await capture("checkout");
  if (phase === "after") {
    failing = true;
    await page.goBack();
    await openRouteMap(page, "dest");
    await page.evaluate(() => Reflect.get(window, "__routeGoogle").instances.at(-1).emit("click", { latLng: { lat: () => 48.17, lng: () => 17.12 } }));
    await page.getByRole("button", { name: "Potvrdiť cieľ", exact: true }).click();
    await expect(page.getByText("Trasu sa momentálne nepodarilo vypočítať.")).toBeVisible();
    await capture("route-error");
  }
});
