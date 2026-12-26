import { test, expect } from "@playwright/test";
import { fixture } from "../fixtures/route";
import { rideOptionsFixture } from "../fixtures/ride-options";
import { selectFixtureLocation } from "../fixtures/route-ui";
import { build } from "esbuild";

for (const width of [320, 390]) {
  test(`one frame, full-width predictions and dismissal at ${width}`, async ({ page }) => {
    await fixture(page, true);
    await page.setViewportSize({ width, height: 844 });
    await page.goto("/jazda");
    const [pickup, destination] = [page.locator(".address-field").first(), page.locator(".address-field").last()];
    const address = pickup.locator("gmp-basic-place-autocomplete").getByRole("textbox");
    const predictions = pickup.getByRole("group", { name: "Syntetické výsledky adries" });
    await address.fill("Námestie");
    await expect(predictions).toBeVisible();
    await expect(address).toHaveCSS("outline-width", "0px");
    await expect(address).toHaveCSS("border-right-width", "0px");
    const pickupBox = (await pickup.boundingBox())!;
    const predictionsBox = (await predictions.boundingBox())!;
    expect(predictionsBox.width).toBeCloseTo(pickupBox.width, 0);
    expect(predictionsBox.y + predictionsBox.height).toBeLessThan((await destination.boundingBox())!.y);
    await page.setViewportSize({ width, height: 400 });
    await expect(predictions).toBeInViewport();
    await address.press("Escape");
    await expect(predictions).toHaveCount(0);
    await address.fill("Námestie");
    await destination.getByRole("textbox").click();
    await expect(predictions).toHaveCount(0);
    await expect(destination.getByRole("textbox")).toBeFocused();
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width);
  });

  test(`short mobile viewport can scroll to and select XXL at ${width}`, async ({ page }) => {
    await fixture(page);
    await page.route("**/public/ride-options", route => route.fulfill({ json: rideOptionsFixture() }));
    await page.setViewportSize({ width, height: 480 });
    await page.goto("/jazda");
    await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
    await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1");
    const firstClass = page.getByRole("button", { name: "Vybrať First Class", exact: true });
    const xxl = page.getByRole("button", { name: "Vybrať XXL", exact: true });
    await expect(firstClass).toBeEnabled();
    await expect(xxl).toBeEnabled();
    await firstClass.focus();
    await expect(firstClass).toBeFocused();
    await page.keyboard.press("Tab");
    await expect(xxl).toBeFocused();
    await expect(xxl).toBeInViewport({ ratio: 1 });
    const panel = page.getByRole("region", { name: "Pokračovanie objednávky" });
    const card = (await xxl.boundingBox())!;
    expect(card.y + card.height).toBeLessThanOrEqual((await panel.boundingBox())!.y);
    await page.keyboard.press("Space");
    await expect(xxl).toHaveAttribute("aria-pressed", "true");
    await expect(panel.getByRole("status")).toContainText("XXL");
    await expect(panel.getByRole("timer")).toHaveCount(0);
    await expect(panel.getByRole("button", { name: "Pokračovať", exact: true })).toBeEnabled();
  });
}

test("clear an unresolved Place Detail, ignore the late result and retain the other point", async ({ page }) => {
  const state = await fixture(page, true);
  state.temporaryPlaces = true;
  await page.goto("/jazda");
  const [pickup, destination] = [page.locator(".address-field").first(), page.locator(".address-field").last()];
  const destinationInput = destination.locator("gmp-basic-place-autocomplete").getByRole("textbox");
  await destinationInput.fill("destination");
  await destinationInput.press("Enter");
  await expect(destination.locator("gmp-place-address")).toHaveText("Eurovea, Bratislava");
  await pickup.getByRole("textbox").fill("slow");
  await pickup.getByRole("textbox").press("Enter");
  await expect(pickup.getByText("Načítavame miesto…")).toBeVisible();
  await pickup.getByRole("button", { name: "Odstrániť nástup" }).click();
  await page.evaluate(() => window.dispatchEvent(new Event("resolve-route-place")));
  await expect(pickup.getByRole("textbox")).toHaveValue("");
  await expect(pickup.getByRole("textbox")).toBeFocused();
  await expect(pickup.getByRole("button", { name: "Moja poloha – nástup" })).toBeVisible();
  await expect(destination.locator("gmp-place-address")).toHaveText("Eurovea, Bratislava");
  await expect(page.locator(".ride-offers")).toHaveCount(0);
});

test("denied callback disables repeated prompts while Places still accepts a point", async ({ page }) => {
  const state = await fixture(page, true);
  state.temporaryPlaces = true;
  await page.addInitScript(() => {
    let attempts = 0;
    Object.defineProperty(navigator, "geolocation", { value: {
      getCurrentPosition: (_ok: unknown, fail: (error: {code: number}) => void) => {
        Reflect.set(window, "gpsAttempts", ++attempts);
        fail({code: 1});
      },
    } });
  });
  await page.goto("/jazda");
  const pickup = page.locator(".address-field").first();
  const gps = pickup.getByRole("button", { name: "Moja poloha – nástup" });
  await gps.click();
  await expect(pickup.getByText(/Zadajte adresu ručne/)).toBeVisible();
  await expect(pickup.getByRole("button", { name: /^(Vaša poloha|Povoliť prístup k polohe)$/ })).toHaveCount(0);
  await gps.click();
  expect(await page.evaluate(() => Reflect.get(window, "gpsAttempts"))).toBe(1);
  await expect(pickup.getByRole("textbox")).not.toHaveAttribute("aria-invalid", "true");
  await pickup.getByRole("textbox").fill("pickup");
  await pickup.getByRole("textbox").press("Enter");
  await expect(pickup.locator("gmp-place-address")).toBeVisible();
});

test("combined map and Places outage offers a single retry, without an unavailable map action", async ({ page }) => {
  const state = await fixture(page, true);
  state.bootstrapFailure = true;
  await page.goto("/jazda");
  const retry = page.getByRole("button", { name: "Skúsiť znova", exact: true });
  await expect(retry).toHaveCount(1);
  await expect(page.getByText(/Mapa aj vyhľadávanie adries sú momentálne nedostupné/)).toBeVisible();
  await expect(page.getByRole("button", { name: "Nástup na mape" })).toHaveCount(0);
});

test("a Places preview stays informational when the map cannot open", async ({ page }) => {
  await fixture(page, true);
  await page.addInitScript(() => Reflect.set(window, "__routeGoogleFailure", "maps-library"));
  await page.goto("/jazda");
  const field = page.locator(".address-field").first();
  const input = field.locator("gmp-basic-place-autocomplete").getByRole("textbox");
  await input.fill("pickup");
  await input.press("Enter");
  await expect(field.getByText("Iba náhľad. Tento bod zatiaľ nemožno použiť na výpočet trasy.")).toBeVisible();
  await expect(field.getByRole("button", { name: "Nástup na mape" })).toHaveCount(0);
});

test("the shared toast is temporary, outside the layout and transparent to input", async ({ page }) => {
  const bundle = await build({ stdin: { loader: "tsx", resolveDir: process.cwd(), contents: `
    import { createRoot } from "react-dom/client";
    import { Feedback } from "./src/components/design/Feedback";
    createRoot(document.querySelector("#root")).render(
      <Feedback tone="success" placement="toast">Zmeny boli uložené.</Feedback>
    );
  ` }, jsx: "automatic", bundle: true, write: false, define: { "process.env.NODE_ENV": '"production"' } });
  await page.clock.install();
  await page.setContent('<main class="tax"><button style="position:fixed;right:20px;bottom:22px">Akcia</button><div id="root"></div></main>');
  await page.addStyleTag({path: "src/styles/Feedback.css"});
  await page.addScriptTag({content: bundle.outputFiles[0].text});
  const toast = page.getByRole("status");
  await expect(toast).toBeVisible();
  await expect(toast).toHaveCSS("position", "fixed");
  await expect(toast).toHaveCSS("pointer-events", "none");
  await page.getByRole("button", { name: "Akcia" }).click();
  await page.clock.fastForward(3100);
  await expect(toast).toHaveCount(0);
});
