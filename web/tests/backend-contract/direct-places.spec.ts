import { expect } from "@playwright/test";
import { fixture } from "../fixtures/route";
import { rideOptionsFixture } from "../fixtures/ride-options";
import { openRouteMap } from "../fixtures/route-ui";
import { quoteFixture } from "../fixtures/quote";
import type { QuoteRequest } from "../../src/lib/api/contracts";
import { capture, forceDark, test, visualTime } from "../fixtures/visual";

for (const mobile of [false, true]) {
  const layout = mobile ? "mobil-dark" : "desktop-light";
  test(`direct Places booking in ${layout}`, async ({ page }, info) => {
    await page.setViewportSize(mobile ? { width: 390, height: 844 } : { width: 1440, height: 950 });
    if (mobile) await forceDark(page);
    const config = await fixture(page, true);
    config.temporaryPlaces = true;
    let estimates = 0;
    await page.route("**/public/ride-options", route => {
      estimates++;
      const { labels } = route.request().postDataJSON();
      expect(labels.map(({ source, placeId }: {source: string; placeId: string}) => [source, placeId])).toEqual([
        ["PLACES", "long"], ["PLACES", "destination"],
      ]);
      const result = rideOptionsFixture(visualTime);
      Object.assign(result.route, { provider: "fixture_google_nationwide", encodedPolyline: "_pqdH_zjgB_pR_pR" });
      return route.fulfill({ json: result });
    });
    await page.goto("/jazda");
    const pickup = page.locator("gmp-basic-place-autocomplete").first().getByRole("textbox");
    await pickup.fill("Námestie");
    const suggestion = page.getByRole("button", { name: "Námestie SNP", exact: true });
    await expect(suggestion).toBeVisible();
    if (!mobile) await capture(page, info, { id: "desktop-pickup", screen: "Nástup", state: "Výsledok vyhľadávania", fixture: "Places UI Kit" });
    await suggestion.click();
    await expect(page.locator("gmp-place-address").first()).toBeVisible();
    expect(estimates).toBe(0);
    const destination = page.locator("gmp-basic-place-autocomplete").nth(1).getByRole("textbox");
    await destination.fill("destination");
    await destination.press("Enter");
    await expect(page.locator("gmp-place-address").nth(1)).toHaveText("Eurovea, Bratislava");
    await expect(page.locator(".vehicle-amount")).toHaveCount(4);
    await expect(page.getByRole("button", { name: "Zobraziť celú trasu" })).toBeVisible();
    await expect(page.getByText("Nenašiel sa vhodný vodič v okolí")).toBeVisible();
    await capture(page, info, { id: `${layout}-route`, screen: "Trasa a vozidlá", state: "Cieľ z Places a štyri ceny", fixture: "Routes a odhad dostupnosti" });
    await page.getByRole("button", { name: "Vybrať First Class" }).click();
    await page.getByRole("button", { name: "Pokračovať", exact: true }).click();
    await expect(page.locator(".checkout-summary")).toBeVisible();
    await capture(page, info, { id: `${layout}-checkout`, screen: "Checkout", state: "Výber kategórie bez ďalšieho detailu", fixture: "Odhad ceny" });
    await page.goBack();
    await expect(page.locator(".vehicle-amount")).toHaveCount(4);
    const provider = await page.evaluate(() => {
      const { details, fields, maps } = Reflect.get(window, "__routeGoogle");
      return { details, fields, maps };
    });
    expect(provider.details).toEqual(["long", "destination"]);
    expect(provider.fields).toEqual([]);
    expect(estimates).toBe(1);
    expect(config.bootstrap).toBe(1);
    expect(config.external).toEqual([]);
    console.log("PLACES_FIXTURE", JSON.stringify({ layout, detailLoads: provider.details.length, maps: provider.maps, estimates }));
  });
}

for (const width of [320, 390, 768, 1440]) {
  for (const dark of [false, true]) {
    test(`confirmed Places pin and checkout at ${width}px ${dark ? "dark" : "light"}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 900 });
      if (dark) await forceDark(page);
      const state = await fixture(page, true);
      state.temporaryPlaces = true;
      const estimates: QuoteRequest[] = [], quotes: QuoteRequest[] = [];
      await page.route("**/public/ride-options", route => {
        const request = route.request().postDataJSON() as QuoteRequest;
        estimates.push(request);
        const result = rideOptionsFixture(visualTime);
        Object.assign(result.route, { provider: "fixture_google_nationwide", encodedPolyline: "_pqdH_zjgB_pR_pR" });
        return route.fulfill({ json: result });
      });
      await page.route("**/api/v1/quotes", route => {
        const request = route.request().postDataJSON() as QuoteRequest;
        quotes.push(request);
        return route.fulfill({ status: 201, json: { ...quoteFixture(request, state.account, visualTime), placesPositions: [0, 1] } });
      });
      await page.route("**/api/v1/payments/methods", route => route.fulfill({ json: { card: true, provider: "GOPAY" } }));
      await page.goto("/jazda");
      const evidence = async (id: string, screen: string) => {
        if (!(width === 390 && dark || width === 1440 && !dark)) return;
        await capture(page, info, { id: `location-${width}-${id}`, screen, state: id, fixture: "Loopback browser fixture" });
      };
      const input = page.locator("gmp-basic-place-autocomplete").first().getByRole("textbox");
      await input.fill("Námestie");
      await expect(page.getByRole("button", { name: "Námestie SNP" })).toBeVisible();
      if (width === 1440) await evidence("search", "Vyhľadávanie");
      await page.getByRole("button", { name: "Námestie SNP" }).click();
      const destination = page.locator("gmp-basic-place-autocomplete").nth(1).getByRole("textbox");
      await destination.fill("destination"); await destination.press("Enter");
      await expect(page.locator(".vehicle-amount")).toHaveCount(4);
      expect(estimates).toHaveLength(1);
      expect(estimates[0].labels?.map(label => label.placeId)).toEqual(["long", "destination"]);

      const move = () => page.evaluate(() => {
        const map = Reflect.get(window, "__routeGoogle").instances.at(-1);
        for (const lat of [48.14, 48.15, 48.16]) {
          map.setCenter({ lat, lng: 17.12 });
          map.emit("center_changed");
        }
      });
      await openRouteMap(page, "pickup");
      if (width === 390) await evidence("original-pin", "Pôvodný špendlík");
      await move();
      if (width === 390) await evidence("pin-adjustment", "Úprava nástupu");
      expect(estimates).toHaveLength(1);
      await page.getByRole("button", { name: "Zrušiť výber" }).click();
      await expect(page.locator("gmp-place-address").first()).toBeVisible();
      expect(estimates).toHaveLength(1);
      await openRouteMap(page, "pickup");
      await move();
      await page.getByRole("button", { name: "Potvrdiť miesto nástupu" }).click();
      await expect.poll(() => estimates.length).toBe(2);
      expect(estimates[1].pickup).toEqual({ latitude: 48.16, longitude: 17.12 });
      expect(estimates[1].labels?.map(label => label.placeId)).toEqual([null, "destination"]);
      if (width === 390) await evidence("confirmed-pin", "Potvrdený nástup");

      await openRouteMap(page, "dest");
      await page.evaluate(() => {
        const map = Reflect.get(window, "__routeGoogle").instances.at(-1);
        map.setCenter({ lat: 48.21, lng: 17.12 });
        map.emit("center_changed");
      });
      expect(estimates).toHaveLength(2);
      await page.getByRole("button", { name: "Potvrdiť cieľ" }).click();
      await expect.poll(() => estimates.length).toBe(3);
      expect(estimates[2].dropoff).toEqual({ latitude: 48.21, longitude: 17.12 });
      expect(estimates[2].labels?.map(({ source, placeId }) => [source, placeId])).toEqual([["PLACES", null], ["PLACES", null]]);
      await expect(page.getByRole("button", { name: "Zobraziť celú trasu" })).toBeVisible();
      if (width === 1440) await evidence("route", "Vypočítaná trasa");
      await page.getByRole("button", { name: "Vybrať First Class" }).click();
      if (width === 1440) await evidence("category", "Výber kategórie");
      await page.getByRole("button", { name: "Pokračovať", exact: true }).click();
      await expect(page.getByRole("link", { name: "Zobraziť nástup v Mapách Google" })).toHaveAttribute("href",
        "https://www.google.com/maps/search/?api=1&query=48.16%2C17.12");
      await page.getByRole("button", { name: "Overiť aktuálnu cenu" }).click();
      await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeEnabled();
      expect(quotes).toHaveLength(1);
      expect(quotes[0].pickup).toEqual(estimates[2].pickup);
      expect(quotes[0].dropoff).toEqual(estimates[2].dropoff);
      if (width === 1440) await evidence("checkout", "Kontrola pred platbou");
      await page.getByRole("button", { name: "Upraviť trasu", exact: true }).click();
      await expect(page.locator(".checkout-summary")).toHaveCount(0);
      await expect(page.locator(".route-form-panel")).toBeVisible();
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
      expect(await page.evaluate(() => Reflect.get(window, "__routeGoogle").details)).toEqual(["long", "destination"]);
      if (width === 390 && !dark) {
        await page.getByRole("button", { name: "Upraviť – Cieľ cesty" }).click();
        const search = page.locator("gmp-basic-place-autocomplete").nth(1).getByRole("textbox");
        await search.fill("destination"); await search.press("Enter");
        await expect.poll(() => estimates.length).toBe(4);
        expect(estimates[3].labels?.[1].placeId).toBe("destination");
        expect(estimates[3].dropoff).toEqual({ latitude: 48.2, longitude: 17.1 });
      }
      expect(state.external).toEqual([]);
    });
  }
}
