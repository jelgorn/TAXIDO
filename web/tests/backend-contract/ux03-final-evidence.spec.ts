import { test, expect } from "@playwright/test";
import { fixture } from "../fixtures/route";
import { rideOptionsFixture } from "../fixtures/ride-options";
import { fixture as authFixture } from "../fixtures/auth";

const folder = process.env.TAXIDO_ROUTE_FINAL_EVIDENCE;
const phase = process.env.TAXIDO_ROUTE_FINAL_PHASE ?? "after";
test.skip(!folder, "Explicit WEB-ROUTE-UX-03-FINAL capture");

for (const width of [320, 390, 768, 1440]) for (const dark of [false, true]) {
  test(`revised screens at ${width} ${dark ? "dark" : "light"}`, async ({ page }) => {
    const state = await fixture(page, true);
    state.temporaryPlaces = true;
    await page.route("**/public/ride-options", route => route.fulfill({ json: rideOptionsFixture() }));
    await page.setViewportSize({ width, height: width < 768 ? 844 : 980 });
    if (dark) await page.addInitScript(() => document.addEventListener("DOMContentLoaded", () => document.documentElement.classList.add("dark")));
    await page.addInitScript(() => Object.defineProperty(navigator, "geolocation", {
      value: { getCurrentPosition: (_ok: unknown, fail: (error: {code: number}) => void) => fail({code: 1}) },
    }));
    const shot = async (screen: string) => {
      await page.evaluate(() => document.fonts.ready);
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
      await page.screenshot({path: `${folder}/${phase}-${width}-${dark ? "dark" : "light"}-${screen}.png`, animations: "disabled"});
    };
    await page.goto("/jazda");
    const input = (i: number) => page.locator("gmp-basic-place-autocomplete").nth(i).getByRole("textbox");
    await input(0).fill("Námestie");
    await expect(page.getByRole("button", { name: "Námestie SNP", exact: true })).toBeVisible();
    await shot("typing");
    await page.getByRole("button", { name: "Námestie SNP", exact: true }).click();
    await expect(page.locator("gmp-place-address").first()).toBeVisible();
    await shot("selected");
    if (width === 390) {
      await page.getByRole("button", { name: "Odstrániť nástup" }).click();
      await page.getByRole("button", { name: "Moja poloha – nástup" }).click();
      await expect(page.getByText(/Prístup k polohe ste nepovolili/)).toBeVisible();
      await shot("gps");
      await input(0).fill("long");
      await input(0).press("Enter");
    }
    await input(1).fill("destination");
    await input(1).press("Enter");
    if (phase === "before") await page.getByRole("button", { name: "Zobraziť jazdy", exact: true }).click();
    await page.getByRole("button", { name: "Vybrať Comfort", exact: true }).click();
    await shot("vehicles");
    if (width === 390) {
      await authFixture(page);
      await page.goto("/prihlasenie");
      await page.getByRole("textbox", { name: "Emailová adresa" }).fill("fixture@example.test");
      await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("wrong");
      await page.locator(".auth-submit").click();
      await expect(page.getByText(/Prihlásenie sa nepodarilo/)).toBeVisible();
      await shot("login");
    }
  });
}
