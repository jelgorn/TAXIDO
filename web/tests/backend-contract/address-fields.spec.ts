import { test, expect } from "@playwright/test";
import { fixture } from "../fixtures/route";
import { focusAddress, hydrated, openRouteMap } from "../fixtures/route-ui";

test("address controls share a slot and map is in the top layer", async ({ page }) => {
  const state = await fixture(page, true);
  state.temporaryPlaces = true;
  await page.setViewportSize({ width: 1440, height: 980 });
  await page.goto("/jazda");
  const field = page.locator(".address-field").first();
  await field.locator("gmp-basic-place-autocomplete").waitFor();
  const input = field.getByRole("textbox", { name: "Miesto vyzdvihnutia" });
  expect(await field.evaluate(node => getComputedStyle(node, "::before").borderTopWidth)).toBe("1px");
  const gps = field.getByRole("button", { name: "Moja poloha – nástup" });
  const clear = field.getByRole("button", { name: "Odstrániť nástup" });
  const slot = await gps.boundingBox();
  await input.fill("long");
  await expect(clear).toBeVisible();
  expect(await clear.boundingBox()).toEqual(slot);
  await input.press("Enter");
  await expect(field.locator("gmp-place-address")).toContainText("Slovenského národného povstania");
  await expect(field.getByRole("textbox")).toHaveCount(0);
  await clear.click();
  await expect(input).toHaveValue("");
  await expect(input).toBeFocused();
  await input.press("Escape");
  await expect(field.getByRole("button", { name: "Nástup na mape" })).toHaveCount(0);
  await input.press("Alt+ArrowDown");
  await expect(field.getByRole("group", { name: "Možnosti – nástup" })).toBeVisible();
  await openRouteMap(page, "pickup");
  const dialog = page.locator("dialog:modal");
  expect(await dialog.evaluate(node => node.matches(":modal"))).toBe(true);
  await page.keyboard.press("Escape");
  await expect(dialog).toHaveCount(0);
  await expect(field).toHaveAttribute("data-expanded", "true");
  expect(state.external).toEqual([]);
});

for (const state of ["prompt", "denied", "granted"] as const) {
  test("GPS permission " + state, async ({ page }) => {
    await fixture(page);
    await page.addInitScript(permission => {
      Object.defineProperty(navigator, "permissions", {
        value: { query: async () => Object.assign(new EventTarget(), { state: permission }) },
      });
      Reflect.set(window, "gpsRequests", 0);
      Object.defineProperty(navigator, "geolocation", {
        value: { getCurrentPosition: (resolve: PositionCallback) => {
          Reflect.set(window, "gpsRequests", Reflect.get(window, "gpsRequests") + 1);
          resolve({ coords: {latitude:48.1,longitude:17.1,accuracy:10} } as GeolocationPosition);
        } },
      });
    }, state);
    await page.goto("/jazda");
    await focusAddress(page, "pickup");
    expect(await page.evaluate(() => Reflect.get(window, "gpsRequests"))).toBe(0);
    const prompt = page.getByRole("button", { name: "Povoliť prístup k polohe", exact: true });
    if (state === "denied") {
      await expect(prompt).toHaveCount(0);
      await page.getByRole("button", { name: "Moja poloha – nástup", exact: true }).click();
      await expect(page.getByText(/zadajte adresu ručne alebo zmeňte povolenie/i)).toBeVisible();
    } else await (state === "prompt" ? prompt : page.getByRole("button", { name: "Vaša poloha", exact: true })).click();
    if (state !== "denied") await expect(page.getByRole("textbox", { name: "Miesto vyzdvihnutia" })).toHaveValue("Poloha zariadenia");
    expect(await page.evaluate(() => Reflect.get(window, "gpsRequests"))).toBe(state === "denied" ? 0 : 1);
  });
}

for (const policyBlocked of [false, true]) {
  test("GPS unavailable, Permissions-Policy blocked = " + policyBlocked, async ({ page }) => {
    await fixture(page, true);
    await page.addInitScript(blocked => {
      Object.defineProperty(navigator, "geolocation", {
        value: blocked ? { getCurrentPosition: () => { throw Error("Blocked GPS called"); } } : undefined,
      });
      if (blocked) Object.defineProperty(document, "featurePolicy", { value: { allowsFeature: () => false } });
    }, policyBlocked);
    await page.goto("/jazda");
    const locate = page.getByRole("button", { name: "Moja poloha – nástup" });
    await hydrated(locate);
    await locate.click();
    await expect(page.locator(".point-feedback")).toContainText(policyBlocked
      ? "Prístup k polohe ste nepovolili" : "Poloha zariadenia nie je dostupná");
    await expect(page.getByRole("button", { name: "Nástup na mape" })).toBeVisible();
  });
}
