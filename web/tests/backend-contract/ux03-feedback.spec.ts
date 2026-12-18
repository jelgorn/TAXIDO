import { test, expect } from "@playwright/test";
import { fixture } from "../fixtures/route";
import { rideOptionsFixture } from "../fixtures/ride-options";

test("quiet empty editor and single address options surface while typing", async ({ page }) => {
  await fixture(page, true);
  await page.setViewportSize({ width: 390, height: 500 });
  await page.goto("/jazda");
  await expect(page.getByText("Potvrďte nástup aj cieľ.", { exact: true })).toHaveCount(0);
  const field = page.locator(".address-field").first();
  await field.locator("gmp-basic-place-autocomplete").waitFor();
  const input = field.getByRole("textbox");
  await input.focus();
  await expect(field.getByRole("group", { name: "Možnosti – nástup" })).toBeVisible();
  const menu = await field.locator(".address-menu").boundingBox();
  const box = await field.boundingBox();
  expect(menu!.y).toBeGreaterThanOrEqual(box!.y + 52);
  await input.fill("Námestie");
  await expect(field.getByRole("group", { name: "Možnosti – nástup" })).toHaveCount(0);
  await expect(field.getByRole("button", { name: "Námestie SNP" })).toBeVisible();
  const control = await field.evaluate(node => ({ height: getComputedStyle(node, "::before").height, border: getComputedStyle(node, "::before").borderTopWidth }));
  expect(control).toEqual({ height: "52px", border: "2px" });
  await input.fill("Bez výsledkov 123");
  await expect(field.getByRole("button", { name: "Námestie SNP" })).toHaveCount(0);
  await expect(field.getByRole("button", { name: "Odstrániť nástup" })).toBeVisible();
  await expect(page.locator(".ride-offers")).toHaveCount(0);
  await input.press("ControlOrMeta+a");
  await input.press("Backspace");
  await expect(field.getByRole("button", { name: "Moja poloha – nástup" })).toBeVisible();
  await expect(field.getByRole("button", { name: "Odstrániť nástup" })).toHaveCount(0);
  await input.press("Escape");
  await expect(field.getByRole("group", { name: "Možnosti – nástup" })).toHaveCount(0);
});

test("bad Places details announce a single linked field error and retain the other point", async ({ page }) => {
  const state = await fixture(page, true);
  state.temporaryPlaces = true;
  await page.goto("/jazda");
  const field = (i: number) => page.locator(".address-field").nth(i);
  const input = (i: number) => field(i).locator("gmp-basic-place-autocomplete").getByRole("textbox");
  await input(1).fill("destination"); await input(1).press("Enter");
  await input(0).fill("missing"); await input(0).press("Enter");
  await expect(field(0).getByRole("alert")).toHaveCount(1);
  await expect(field(0).locator("gmp-basic-place-autocomplete")).toHaveAttribute("aria-invalid", "true");
  const id = await field(0).locator(".place-feedback").getAttribute("id");
  await expect(field(0).locator("gmp-basic-place-autocomplete")).toHaveAttribute("aria-describedby", id!);
  await expect(field(1).locator("gmp-place-address")).toHaveText("Eurovea, Bratislava");
  await input(0).fill("pickup"); await input(0).press("Enter");
  await expect(field(0).getByRole("alert")).toHaveCount(0);
  await expect(page.locator(".ride-offers")).toBeVisible();
});

test("map library outage leaves Places usable and recovery keeps selected points", async ({ page }) => {
  const state = await fixture(page, true);
  state.temporaryPlaces = true;
  await page.addInitScript(() => Reflect.set(window, "__routeGoogleFailure", "maps-library"));
  await page.route("**/public/ride-options", route => route.fulfill({ json: rideOptionsFixture() }));
  await page.goto("/jazda");
  const retry = page.getByRole("button", { name: "Načítať mapu znova" });
  await expect(retry).toBeVisible();
  await expect(page.getByRole("button", { name: "Zobraziť celú trasu" })).toHaveCount(0);
  for (const [i, id] of ["pickup", "destination"].entries()) {
    const input = page.locator("gmp-basic-place-autocomplete").nth(i).getByRole("textbox");
    await input.fill(id);
    await input.press("Enter");
  }
  await expect(page.getByRole("button", { name: "Vybrať Comfort" })).toBeEnabled();
  await page.evaluate(() => Reflect.deleteProperty(window, "__routeGoogleFailure"));
  await retry.click();
  await expect(page.getByRole("button", { name: "Zväčšiť mapu" })).toBeVisible();
  await expect(page.getByRole("button", { name: "Vybrať Comfort" })).toBeEnabled();
  await expect(page.getByRole("button", { name: "Zobraziť celú trasu" })).toHaveCount(0);
  expect(state.external).toEqual([]);
});

test("production runtime keeps the development map configuration private", async ({ request }) => {
  expect((await request.get("/local-map-config")).status()).toBe(404);
  expect((await request.get("/tests/fixtures/google-provider.js")).status()).toBe(404);
});
