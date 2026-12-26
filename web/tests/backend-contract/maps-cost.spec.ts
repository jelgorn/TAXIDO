import { readFileSync } from "node:fs";
import { expect, test, type Page } from "@playwright/test";
import { fixture } from "../fixtures/booking-create.ts";
import { selectFixtureLocation } from "../fixtures/route-ui.ts";

const googleScript = readFileSync(new URL("../fixtures/google-provider.js", import.meta.url), "utf8");
const token = "synthetic-offer-token-".padEnd(43, "0");
const button = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" });
const google = (page: Page) => page.evaluate(() => {
  const calls = Reflect.get(window, "__routeGoogle") as { maps: number; details: string[]; markers: unknown[] };
  return { maps: calls.maps, details: calls.details.length, markers: calls.markers.length };
});
async function googleMaps(page: Page) {
  await page.route("**/map-config.json", route => route.fulfill({ json: { enabled: true, provider: "google",
    browserApiKey: "synthetic-browser-key-for-tests", mapId: "1234567890abcdef", language: "sk", region: "SK" } }));
  await page.route("https://maps.googleapis.com/maps/api/js?*", route => route.fulfill({ contentType: "text/javascript", body: googleScript }));
}
async function route(page: Page) {
  await page.goto("/jazda"); await page.waitForLoadState("networkidle");
  await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
  await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1");
}

/** Counts what Google would bill in the browser and what the server is asked for; no request leaves the fixture. */
test("one order with four categories, repeated visits and long waits uses one estimate and one map", async ({ page }) => {
  await page.clock.install();
  let waited = 0; // The fixture server shares the page's clock.
  const wait = async (minutes: number) => { waited += minutes * 60_000; await page.clock.fastForward(minutes * 60_000); };
  const state = await fixture(page, () => Date.now() + waited); await googleMaps(page);
  state.control.offerToken = token;
  await route(page);
  for (const name of ["Economy", "Business", "XXL", "First Class"]) {
    await button(page, `Vybrať ${name}`).click();
    await button(page, "Pokračovať").click();
    await expect(button(page, /Odsúhlasiť aktuálnu cenu/)).toBeVisible();
    await expect(page.locator(".checkout-distance")).toContainText("4,87 km");
    await button(page, "Zmeniť kategóriu").click();
    await expect(button(page, `Vybrať ${name}`)).toHaveAttribute("aria-pressed", "true");
  }
  await wait(30);
  await page.evaluate(() => { window.dispatchEvent(new Event("focus")); document.dispatchEvent(new Event("visibilitychange")); });
  await button(page, "Vybrať Economy").click();
  await button(page, "Pokračovať").click();
  await button(page, /Odsúhlasiť aktuálnu cenu/).click();
  const quotes = state.control.quoteTokens.length;
  await wait(6);
  state.control.quoteId = "77777777-7777-4777-8777-777777777777";
  await button(page, "Pokračovať k platbe").click();
  await expect(page).toHaveURL(/moje-jazdy\/[0-9a-f-]{36}$/);
  await expect(page.locator(".pickup-map")).toBeVisible();
  const billed = await google(page);
  console.log("MAPS COST", JSON.stringify({ estimates: state.control.estimates, quotes: state.control.quoteTokens.length, maps: billed.maps }));
  expect(state.control.estimates).toBe(1);
  expect(quotes).toBe(5); expect(state.control.quoteTokens).toEqual(Array(6).fill(token));
  expect(billed.maps).toBe(1); expect(state.posts).toBe(1);
});

test("a changed route asks for one new estimate and moves the existing markers", async ({ page }) => {
  const state = await fixture(page); await googleMaps(page); state.control.offerToken = token;
  await route(page); await expect(button(page, "Vybrať Economy")).toBeEnabled();
  const before = await google(page);
  await selectFixtureLocation(page, "vyzdvihnutia", "48.3", "17.3");
  await expect.poll(() => state.control.estimates).toBe(2);
  await expect(button(page, "Vybrať Economy")).toBeEnabled();
  expect(await google(page)).toEqual(before);
});

test("an outage after the estimate keeps the prices and one tap recovers", async ({ page }) => {
  const state = await fixture(page); state.control.offerToken = token; state.control.quoteGross = 11.37;
  let offline = true;
  await page.route("**/api/v1/quotes", request => offline ? request.abort("failed") : request.fallback());
  await route(page); await button(page, "Vybrať Economy").click(); await button(page, "Pokračovať").click();
  await expect(page.locator(".payment-panel > [role=alert]")).toBeVisible();
  offline = false; await button(page, "Overiť aktuálnu cenu").click();
  await button(page, /Odsúhlasiť aktuálnu cenu/).click();
  await expect(button(page, "Pokračovať k platbe")).toBeEnabled();
  expect(state.control.estimates).toBe(1);
});
