import { test, expect, type Page } from "@playwright/test";
import { openRouteMap } from "../fixtures/route-ui";
import { fixture } from "../fixtures/route";
import { rideOptionsFixture } from "../fixtures/ride-options";
import { quoteFixture } from "../fixtures/quote";

async function place(page: Page, index: number, id: string) {
  const input = page.locator("gmp-basic-place-autocomplete").nth(index).getByRole("textbox");
  await input.fill(id);
  await input.press("Enter");
}

for (const logged of [false, true]) test("Ride entry Places to owned checkout, signed in = " + logged, async ({ page }) => {
  const state = await fixture(page, true);
  state.logged = logged;
  state.temporaryPlaces = true;
  let attempts = 0, prices = 0, quotes = 0;
  await page.route("**/web/auth/login", route => {
    if (++attempts === 1) return route.fulfill({ status: 401, json: { code: "INVALID_CREDENTIALS" } });
    state.logged = true;
    return route.fulfill({ status: 204 });
  });
  const points = { pickup: { latitude: 48.1234568, longitude: 17.1 }, dropoff: { latitude: 48.2, longitude: 17.1 }, stops: [] };
  const labels = ["slow", "destination"].map(placeId => ({ name: null, formattedAddress: null, placeId, source: "PLACES" }));
  await page.route("**/public/ride-options", route => {
    expect(state.logged).toBe(true);
    expect(route.request().postDataJSON()).toEqual({ ...points, labels });
    prices++;
    return route.fulfill({ json: rideOptionsFixture() });
  });
  await page.route("**/api/v1/quotes", route => {
    const body = route.request().postDataJSON();
    expect(body).toEqual({ ...points, serviceType: "TAXI", vehicleCategory: "ECONOMY",
      labels });
    quotes++;
    const quote = quoteFixture(body);
    Object.assign(quote.route, { provider: "google_test", encodedPolyline: "????" });
    return route.fulfill({ status: 201, json: { ...quote, placesPositions: [0, 1] } });
  });
  await page.goto("/jazda");
  const cta = page.getByRole("button", { name: "Zobraziť ceny" });
  if (logged) await expect(cta).toHaveCount(0); else await expect(cta).toBeDisabled();
  const ready = async (complete: boolean) => {
    if (logged) return expect(page.locator(".ride-offers")).toHaveCount(complete ? 1 : 0);
    return complete ? expect(cta).toBeEnabled() : expect(cta).toBeDisabled();
  };
  await page.getByRole("textbox", { name: "Miesto vyzdvihnutia" }).click();
  await place(page, 0, "missing");
  await expect(page.getByText(/Miesto sa nepodarilo potvrdiť/)).toBeVisible();
  await place(page, 0, "slow");
  await place(page, 1, "destination");
  await ready(false);
  await page.evaluate(() => window.dispatchEvent(new Event("resolve-route-place")));
  await ready(true);
  await expect(page.locator("gmp-basic-place-autocomplete:visible")).toHaveCount(0);
  await expect(page.locator("gmp-place-details-compact").first()).toHaveCSS("color-scheme", "light");
  await page.evaluate(() => document.documentElement.classList.add("dark"));
  await expect(page.locator("gmp-place-details-compact").first()).toHaveCSS("color-scheme", "dark");
  await page.getByLabel("Upraviť – Cieľ cesty", { exact: true }).click();
  await ready(false);
  await expect(page.locator("gmp-basic-place-autocomplete").last()).toHaveCSS("color-scheme", "dark");
  await page.getByRole("textbox", { name: "Cieľ cesty" }).press("Escape");
  if (!logged) await cta.click();
  if (!logged) {
    await expect(page).toHaveURL("/prihlasenie");
    await expect(page.getByText("Po prihlásení pokračujete k výberu vozidla.")).toBeVisible();
    await page.goBack();
    await expect(cta).toBeEnabled();
    await page.goForward();
    await expect(page).toHaveURL("/prihlasenie");
    await page.getByRole("textbox", { name: "Emailová adresa" }).fill("route@example.test");
    for (let i = 0; i < 2; i++) {
      expect(prices).toBe(0);
      await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("FixturePassword123!");
      await page.locator(".auth-submit").click();
      if (!i) {
        await expect(page.locator(".auth-notice")).toContainText("Prihlásenie sa nepodarilo");
        await expect(page.getByRole("textbox", { name: "Heslo", exact: true })).toHaveValue("");
        expect(attempts).toBe(1);
      }
    }
  }
  await expect(page).toHaveURL(logged ? "/jazda" : "/jazda/vyber");
  await expect(page.locator(".route-form-panel").getByRole("button", { name: "Upraviť – Cieľ cesty" })).toHaveText("Bod podľa adresy");
  await page.getByRole("button", { name: "Vybrať Economy", exact: true }).click();
  await page.getByRole("button", { name: "Pokračovať", exact: true }).click();
  await expect(page).toHaveURL("/jazda/potvrdenie");
  await expect(page.locator(".checkout-summary").getByRole("link", { name: /v Mapách Google/ })).toHaveCount(2);
  await page.getByRole("button", { name: "Overiť aktuálnu cenu" }).click();
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeEnabled();
  expect([prices, quotes, attempts, state.bootstrap]).toEqual([1, 1, logged ? 0 : 2, 1]);
  expect(await page.evaluate(() => Reflect.get(window, "__routeGoogle").details)).toEqual(["missing","slow","destination"]);
  expect(state.external).toEqual([]);
});
test("Ride entry map refines a selected address without extra pricing or stale labels", async ({ page }) => {
  const state = await fixture(page, true);
  state.logged = false;
  state.temporaryPlaces = true;
  await page.goto("/jazda");
  await page.getByRole("textbox", { name: "Miesto vyzdvihnutia" }).click();
  await place(page, 0, "pickup");
  await place(page, 1, "destination");
  const button = (name: string) => page.getByRole("button", { name, exact: true });
  await expect(page.getByLabel("Upraviť – Cieľ cesty", {exact:true})).toBeVisible();
  await openRouteMap(page, "dest");
  await expect(button("Potvrdiť cieľ")).toBeEnabled();
  await page.evaluate(() => {
    const maps = Reflect.get(window, "__routeGoogle");
    for (const lat of [48.3, 48.4]) maps.instances[0].emit("click", { latLng: { lat: () => lat, lng: () => 17.1 } });
  });
  await button("Potvrdiť cieľ").click();
  await expect(page.getByText("Bod spresnený na mape", { exact: true })).toBeVisible();
  await expect(page.locator("gmp-place-address")).toHaveCount(1);
  await expect(button("Zobraziť ceny")).toBeEnabled();
  expect(state.mutations.filter(path => /ride-options|quotes/.test(path))).toEqual([]);
  expect(await page.evaluate(() => Reflect.get(window, "__routeGoogle").details)).toEqual(["pickup", "destination"]);
  await button("Odstrániť cieľ").click();
  await expect(button("Zobraziť ceny")).toBeDisabled();
});
test("Ride entry recovers from session outage without calling pricing", async ({ page }) => {
  const state = await fixture(page, true);
  await page.route("**/web/auth/me", route => route.fulfill({ status: 503, json: { code: "UNAVAILABLE" } }), { times: 1 });
  await page.goto("/jazda");
  await page.getByRole("button", { name: "Obnoviť pripojenie" }).click();
  await expect(page.getByRole("textbox", { name: "Miesto vyzdvihnutia" })).toBeEnabled();
  expect(state.mutations.filter(path => /ride-options|quotes/.test(path))).toEqual([]);
});
