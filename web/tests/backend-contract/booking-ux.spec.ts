import { expect, type Page } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { fixture as checkoutFixture } from "../fixtures/booking-create";
import { fixture as routeFixture } from "../fixtures/route";
import { rideOptionsFixture } from "../fixtures/ride-options";
import { selectFixtureLocation } from "../fixtures/route-ui";
import { capture, forceDark, test, visualTime } from "../fixtures/visual";

const routeAction = (page: Page) => page.getByRole("button", { name: "Zobraziť jazdy", exact: false });
const advance = (page: Page) => page.getByRole("button", { name: "Pokračovať", exact: true });
const choose = (page: Page, name: string) => page.getByRole("button", { name: `Vybrať ${name}`, exact: true });

async function setRoute(page: Page) {
  await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1");
  await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
}

for (const [width, height, dark, baseline] of [
  [320, 740, false, true], [390, 844, true, true], [390, 844, false, false],
  [768, 900, true, true], [768, 900, false, false],
  [1440, 950, false, true], [1440, 950, true, false],
] as const) {
  test(`@visual-booking route, category and price at ${width} ${dark ? "dark" : "light"}`, async ({ page }, info) => {
    await page.setViewportSize({ width, height });
    if (dark) await forceDark(page);
    await page.clock.install({ time: visualTime });
    await checkoutFixture(page, () => visualTime);
    const calls = { estimate: 0, quote: 0 };
    page.on("request", request => {
      if (request.url().endsWith("/ride-options")) calls.estimate++;
      if (request.url().endsWith("/quotes")) calls.quote++;
    });
    const suffix = baseline ? String(width) : `${width}-${dark ? "dark" : "light"}`;
    const evidence = { screen: "Booking UX", state: "Route entry", fixture: "booking-create" };
    await page.goto("/jazda");
    await expect(page.getByText("Mapa je vypnutá", { exact: false })).toHaveCount(1);
    await expect(routeAction(page)).toBeDisabled();
    await capture(page, info, { ...evidence, id: `booking-route-${suffix}` });
    await setRoute(page);
    await routeAction(page).click();
    await choose(page, "Comfort").click();
    await expect(page.getByRole("timer")).toContainText("Odhad platí ešte");
    await expect(page.getByRole("timer")).toHaveAttribute("aria-live", "off");
    await page.evaluate(() => scrollTo(0, 0));
    if (width < 768) await expect(advance(page)).toBeInViewport({ ratio: 1 });
    if (width <= 768) {
      const actions = page.locator(".booking-selection-actions");
      const panel = await actions.boundingBox();
      const ride = await page.locator(".ride-panel").boundingBox();
      expect(panel!.x).toBeCloseTo(ride!.x, 0);
      expect(panel!.width).toBeCloseTo(ride!.width, 0);
      expect((await advance(page).boundingBox())!.width).toBeCloseTo(panel!.width - 34, 0);
    }
    const selectionHeight = await page.evaluate(() => document.documentElement.scrollHeight);
    const action = await advance(page).boundingBox();
    await capture(page, info, { ...evidence, id: `booking-vehicle-${suffix}`, state: "Valid estimate · selected category" });

    await page.evaluate(dark => document.documentElement.classList.toggle("dark", !dark), dark);
    await choose(page, "XXL").press("Enter");
    await expect(page.locator(".booking-selection-summary")).toContainText("XXL");
    await page.evaluate(dark => document.documentElement.classList.toggle("dark", dark), dark);
    if (width < 768) {
      await choose(page, "XXL").evaluate(card => card.scrollIntoView({ block: "end" }));
      const last = (await choose(page, "XXL").boundingBox())!;
      const panel = (await page.locator(".booking-selection-actions").boundingBox())!;
      expect(last.y + last.height).toBeLessThanOrEqual(panel.y + 1);
      await capture(page, info, { ...evidence, id: `booking-mobile-actions-${suffix}`, state: "Bottom panel · last category visible" });
      await page.setViewportSize({ width, height: 420 });
      await expect(advance(page)).toBeInViewport({ ratio: 1 });
      await page.setViewportSize({ width, height });
      await page.evaluate(() => scrollTo(0, document.documentElement.scrollHeight));
      const layout = (await page.locator(".ride-layout").boundingBox())!;
      const settled = (await page.locator(".booking-selection-actions").boundingBox())!;
      expect(layout.y + layout.height - settled.y - settled.height).toBeLessThanOrEqual(1);
      await page.getByRole("button", { name: "Cookie banner", exact: true }).click();
      await expect(page.locator(".booking-selection-actions")).toHaveCSS("position", "static");
      await page.getByRole("button", { name: "Rozumiem, pokračovať", exact: true }).click();
    }
    await choose(page, "Comfort").click();
    await page.clock.runFor(2000);
    expect(calls).toEqual({ estimate: 1, quote: 0 });
    await advance(page).click();
    await page.getByRole("button", { name: "Overiť aktuálnu cenu", exact: true }).dblclick();
    await expect(page.getByRole("heading", { name: "Cena jazdy sa zmenila." })).toBeVisible();
    await expect(page.locator(".price-change")).toContainText(/\+7,08\s*€/);
    await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu 18,45/ })).toBeEnabled();
    expect(calls).toEqual({ estimate: 1, quote: 1 });
    expect((await new AxeBuilder({ page }).include(".checkout-layout").analyze()).violations).toEqual([]);
    await capture(page, info, { ...evidence, id: `booking-price-${suffix}`, state: "Changed verified price" });
    await page.getByRole("button", { name: "Zmeniť kategóriu", exact: true }).click();
    await expect(choose(page, "Comfort")).toHaveAttribute("aria-pressed", "true");
    expect(calls).toEqual({ estimate: 1, quote: 1 });
    console.log("BOOKING UX", width, dark, JSON.stringify({ selectionHeight, action, calls }));
    await page.clock.setSystemTime(visualTime + 87_500);
    await page.clock.fastForward(1000);
    await expect(page.getByRole("timer")).toContainText(/ešte [12] s\./);
    await page.clock.fastForward(2000);
    await page.evaluate(() => window.dispatchEvent(new Event("focus")));
    await expect(page.getByText("Platnosť odhadu vypršala.", { exact: true })).toBeVisible();
    await expect(advance(page)).toHaveCount(0);
    await capture(page, info, { ...evidence, id: `booking-expired-${suffix}`, state: "Expired estimate" });
    expect(calls).toEqual({ estimate: 1, quote: 1 });
  });
}

for (const field of ["pickup", "dest"] as const) {
  test(`@visual-booking context map ${field}`, async ({ page }, info) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await routeFixture(page, true);
    await page.goto("/jazda");
    const pickup = field === "pickup";
    const open = page.getByRole("button", { name: pickup ? "Nástup na mape" : "Cieľ na mape", exact: true });
    await open.click();
    const dialog = page.getByRole("dialog", { name: pickup ? "Vyberte miesto nástupu" : "Vyberte cieľ cesty" });
    await expect(dialog.getByRole("button", { name: "Zrušiť výber" })).toBeFocused();
    await expect(dialog.getByRole("button")).toHaveCount(3);
    await dialog.getByRole("button", { name: "Použiť stred mapy" }).press("Enter");
    await capture(page, info, { id: `booking-map-${field}`, screen: "Booking UX", state: "Confirm map point", fixture: "route · google-provider.js" });
    await dialog.getByRole("button", { name: pickup ? "Potvrdiť miesto nástupu" : "Potvrdiť cieľ", exact: true }).click();
    await expect(open).toBeFocused();
    const confirmed = page.locator(".route-input").filter({ has: open }).getByText("Bod vybraný na mape", { exact: true });
    await expect(confirmed).toBeVisible();
    await expect(page.getByText("Bod vybraný na mape", { exact: true })).toHaveCount(1);
    await expect(routeAction(page)).toBeDisabled();
  });
}

test("booking estimate recovers on demand and a rapid retry sends one request", async ({ page }) => {
  await page.clock.install();
  await routeFixture(page);
  let calls = 0;
  await page.route("**/api/v1/public/ride-options", async route => ++calls === 2
    ? route.fulfill({ status: 503, json: { code: "ROUTING_UNAVAILABLE" } })
    : route.fulfill({ json: rideOptionsFixture(await page.evaluate(() => Date.now())) }));
  await page.goto("/jazda");
  await setRoute(page);
  await routeAction(page).click();
  await expect(choose(page, "Comfort")).toBeEnabled();
  await page.clock.fastForward(91_000);
  const refresh = page.getByRole("button", { name: "Obnoviť cenu", exact: true });
  await refresh.dblclick();
  await expect(page.locator("p[role=alert]")).toContainText("Trasu sa momentálne nepodarilo vypočítať");
  expect(calls).toBe(2);
  await page.getByRole("button", { name: "Vypočítať cenu", exact: true }).click();
  await expect(choose(page, "Comfort")).toBeEnabled();
  await expect(advance(page)).toBeDisabled();
  expect(calls).toBe(3);
});

test("returning to route with the same points reuses the estimate; a real edit invalidates it", async ({ page }) => {
  await routeFixture(page);
  const requests: unknown[] = [];
  await page.route("**/api/v1/public/ride-options", async route => {
    requests.push(route.request().postDataJSON());
    return route.fulfill({ json: rideOptionsFixture(await page.evaluate(() => Date.now())) });
  });
  await page.goto("/jazda");
  await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1");
  await expect(routeAction(page)).toBeDisabled();
  await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
  await routeAction(page).click();
  await choose(page, "Comfort").click();
  const edit = page.getByRole("button", { name: /Upraviť trasu/ });
  await edit.click();
  await routeAction(page).click();
  await expect(choose(page, "Comfort")).toHaveAttribute("aria-pressed", "true");
  expect(requests).toHaveLength(1);
  await edit.click();
  await page.getByRole("button", { name: "Odstrániť nástup", exact: true }).click();
  await expect(routeAction(page)).toBeDisabled();
  await selectFixtureLocation(page, "vyzdvihnutia", "48.3", "17.3");
  await page.getByRole("button", { name: "Vymeniť miesto vyzdvihnutia a cieľ", exact: true }).click();
  await routeAction(page).click();
  await expect(choose(page, "Comfort")).toBeEnabled();
  await expect(advance(page)).toBeDisabled();
  expect(requests).toHaveLength(2);
  expect(requests[1]).toEqual({
    pickup: { latitude: 48.2, longitude: 17.2 },
    dropoff: { latitude: 48.3, longitude: 17.3 },
    stops: [],
  });
});
