import { test, expect } from "@playwright/test";
import { fixture as routeFixture } from "../fixtures/route";
import { fixture as authFixture } from "../fixtures/auth";
import { fixture as bookingDetail } from "../fixtures/booking-detail";
import { fixture as checkoutFixture } from "../fixtures/booking-create";
import { selectFixtureLocation } from "../fixtures/route-ui";
import { bookingFixture } from "../fixtures/booking";

const folder = process.env.TAXIDO_ROUTE_EVIDENCE;
test.skip(!folder, "Explicit feedback capture");

for (const theme of ["light", "dark"]) {
  test("feedback surfaces " + theme, async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await page.addInitScript(dark => {
      if (dark) document.addEventListener("DOMContentLoaded", () => document.documentElement.classList.add("dark"));
    }, theme === "dark");
    const save = async (name: string) => {
      await page.evaluate(() => document.fonts.ready);
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
      await page.screenshot({ path: `${folder}/errors/${theme}-${name}.png`, animations: "disabled" });
    };
    const route = await routeFixture(page, true);
    route.temporaryPlaces = true;
    await page.addInitScript(() => Object.defineProperty(navigator, "geolocation", {
      configurable: true,
      value: { getCurrentPosition: (_ok: unknown, fail: (error: {code:number}) => void) => fail({code:1}) },
    }));
    await page.route("**/public/ride-options", route => route.fulfill({ status: 503, json: { code: "ROUTING_UNAVAILABLE" } }), { times: 1 });
    await page.goto("/jazda");
    await page.getByRole("button", { name: "Moja poloha – nástup" }).click();
    await expect(page.locator(".point-feedback")).toContainText("Prístup k polohe ste nepovolili");
    await save("gps");
    const input = (i: number) => page.locator("gmp-basic-place-autocomplete").nth(i).getByRole("textbox");
    await input(0).fill("missing"); await input(0).press("Enter");
    await expect(page.locator(".place-feedback")).toContainText("Miesto sa nepodarilo potvrdiť");
    await save("details");
    for (const [i, id] of ["pickup", "destination"].entries()) {
      await input(i).fill(id); await input(i).press("Enter");
    }
    const switchButton = page.getByRole("button", { name: "Vymeniť miesto vyzdvihnutia a cieľ" });
    await switchButton.click();
    await expect(page.getByRole("status").filter({hasText: "Miesto vyzdvihnutia a cieľ boli vymenené."})).toHaveCount(1);
    await expect(page.locator("[data-placement=toast]")).toHaveCount(0);
    await expect(page.getByRole("alert").filter({ hasText: "Trasu sa momentálne" })).toContainText("Trasu sa momentálne nepodarilo vypočítať");
    await save("routes");
    route.bootstrapFailure = true;
    await page.goto("/jazda");
    await expect(page.getByRole("button", { name: "Skúsiť znova", exact: true })).toBeVisible();
    await save("map-outage");

    const booking = await bookingDetail(page);
    await page.goto("/moje-jazdy/" + bookingFixture().bookingId);
    await page.getByRole("button", { name: "Zrušiť objednávku", exact: true }).click();
    await expect(page.getByRole("dialog", { name: "Potvrdenie storna" })).toBeVisible();
    await save("dialog");
    await page.keyboard.press("Escape");
    booking.status = "WAITING_PAYMENT";
    await page.reload();
    await expect(page.getByText("Čakáme na potvrdenie platby.", { exact: false }).first()).toBeVisible();
    await save("payment-pending");

    await authFixture(page);
    await page.goto("/prihlasenie");
    await page.getByRole("textbox", { name: "Emailová adresa" }).fill("fixture@example.test");
    await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("wrong");
    await page.locator(".auth-submit").click();
    await expect(page.locator(".auth-notice")).toContainText("Prihlásenie sa nepodarilo");
    await save("login");
    await page.goto("/registracia");
    const registration = page.getByRole("tabpanel", { name: "Registrácia" });
    await registration.getByRole("textbox", { name: "Emailová adresa" }).fill("fixture@example.test");
    await registration.getByRole("button", { name: "Poslať overovací kód", exact: true }).click();
    await page.getByRole("textbox", { name: "Overovací kód" }).fill("123456");
    await page.getByRole("button", { name: "Overiť email", exact: true }).click();
    await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("slabe");
    await page.getByRole("button", { name: "Vytvoriť účet", exact: true }).click();
    await expect(page.locator("#password-error")).toBeVisible();
    await save("field");

    const checkout = await checkoutFixture(page);
    checkout.cardEnabled = false;
    await page.goto("/jazda");
    await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
    await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1");
    await page.getByRole("button", { name: "Vybrať Economy", exact: true }).click();
    await page.getByRole("button", { name: "Pokračovať", exact: true }).click();
    await expect(page.getByText("Cenu môžete overiť aj počas výpadku platby.")).toBeVisible();
    await save("payment-unavailable");
  });
}
