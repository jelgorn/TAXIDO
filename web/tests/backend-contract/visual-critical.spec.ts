import { expect } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { fixture as authFixture } from "../fixtures/auth.ts";
import { fixture as checkoutFixture } from "../fixtures/booking-create.ts";
import { selectFixtureLocation } from "../fixtures/route-ui";
import { capture, forceDark, test, visualTime } from "../fixtures/visual.ts";
import { expectAlignedProgress } from "../fixtures/progress-geometry";

test("@visual-critical sign-in and keyboard focus", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await authFixture(page);
  await page.goto("/prihlasenie");
  const email = page.getByRole("textbox", { name: "Emailová adresa" });
  await expect(email).toBeVisible();
  await email.focus();
  await page.keyboard.press("Tab");
  await page.keyboard.press("Shift+Tab");
  await expect(email).toBeFocused();
  await expect(email).toHaveCSS("font-family", /Lato/);
  await expect(email.locator("xpath=ancestor::label")).toHaveCSS("border-top-color", "rgb(117, 97, 0)");
  expect((await new AxeBuilder({ page }).analyze()).violations).toEqual([]);
  await capture(page, info, { id: "sign-in-focus", screen: "Sign-in", state: "Keyboard focus", fixture: "auth", critical: true });
});

for (const dark of [false, true]) {
  test(`@visual-critical vehicle selection and ${dark ? "forced dark" : "light"} checkout`, async ({ page }, info) => {
    await page.setViewportSize(dark ? { width: 390, height: 844 } : { width: 1440, height: 950 });
    if (dark) await forceDark(page);
    await checkoutFixture(page, () => visualTime);
    await page.goto("/jazda");
    const steps = page.locator(".journey-steps");
    await expectAlignedProgress(steps, ".journey-node");
    await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1");
    await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
    await page.getByRole("button", { name: "Zobraziť jazdy" }).click();
    const business = page.getByRole("button", { name: "Vybrať Business", exact: true });
    await business.click();
    const comfort = page.getByRole("button", { name: "Vybrať Comfort", exact: true });
    await page.keyboard.press("Shift+Tab");
    await expect(comfort).toBeFocused();
    await page.keyboard.press("Space");
    await expect(comfort).toHaveAttribute("aria-pressed", "true");
    await expect(business).toHaveAttribute("aria-pressed", "false");
    await expect(comfort).toHaveCSS("background-color", dark ? "rgb(28, 28, 28)" : "rgb(255, 255, 255)");
    await expect(comfort.locator(".vehicle-name")).toHaveCSS("color", dark ? "rgb(250, 250, 250)" : "rgb(17, 17, 17)");
    await expect(comfort.locator(".selection-dot")).toHaveCSS("background-color", "rgb(255, 210, 0)");
    for (const [category, file] of [["Comfort", "comfort"], ["Business", "business"], ["First Class", "first-class"], ["XXL", "xxl"]]) {
      const card = page.getByRole("button", { name: `Vybrať ${category}`, exact: true });
      const image = card.locator("img");
      await expect(image).toHaveAttribute("src", new RegExp(`vehicle-${file}-v2\\.webp`));
      await expect(image).toHaveCSS("object-fit", "contain");
      const geometry = await image.evaluate(async (img: HTMLImageElement) => {
        await img.decode();
        const art = img.getBoundingClientRect();
        const card = img.closest("button")!.getBoundingClientRect();
        return { ratio: img.naturalWidth / img.naturalHeight, width: art.width, height: art.height,
          left: art.left - card.left, centerOffset: (art.top + art.bottom - card.top - card.bottom) / 2,
          within: art.top >= card.top && art.bottom <= card.bottom && art.right <= card.right };
      });
      expect(geometry).toMatchObject({ width: 88, height: 60, left: 11, within: true });
      expect(geometry.ratio).toBeCloseTo(1.5, 1);
      expect(Math.abs(geometry.centerOffset)).toBeLessThanOrEqual(1);
    }
    await expect(page.locator("main [aria-current=step]")).toHaveCount(1);
    await expectAlignedProgress(steps, ".journey-node");
    expect((await new AxeBuilder({ page }).include("main").analyze()).violations).toEqual([]);
    await capture(page, info, { id: dark ? "vehicles-dark" : "vehicles-light", screen: "Vehicle selection", state: "Selected and focused",
      fixture: "booking-create · ride-options", critical: true });
    await page.getByRole("button", { name: "Pokračovať", exact: false }).click();
    await expect(page).toHaveURL(/jazda\/potvrdenie$/);
    await page.getByRole("button", { name: "Overiť aktuálnu cenu", exact: true }).click();
    await page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ }).click();
    await expect(page.getByRole("button", { name: "Pokračovať k platbe", exact: true })).toBeVisible();
    await page.evaluate(() => scrollTo(0, 0));
    const checkoutGeometry = await page.locator(".checkout-layout").evaluate(layout => {
      const box = layout.getBoundingClientRect();
      const action = layout.querySelector(".payment-panel button[aria-describedby='verified-ride-price']")!.getBoundingClientRect();
      return { height: Math.round(box.height), actionTop: Math.round(action.top + scrollY),
        actionBottom: Math.round(action.bottom + scrollY), viewportHeight: innerHeight };
    });
    console.log("CHECKOUT GEOMETRY", dark ? "dark" : "light", JSON.stringify(checkoutGeometry));
    await expectAlignedProgress(steps, ".journey-node");
    expect((await new AxeBuilder({ page }).include(".payment-panel").analyze()).violations).toEqual([]);
    await capture(page, info, { id: dark ? "checkout-dark" : "checkout-light", screen: "Checkout", state: "Verified estimate · CARD ready",
      fixture: "booking-create · quote", critical: true, component: page.locator(".payment-panel") });
    if (process.env.TAXIDO_VISUAL_CAPTURE === "1") {
      await capture(page, info, { id: dark ? "checkout-dark-full" : "checkout-light-full", screen: "Checkout", state: "Verified estimate · full page",
        fixture: "booking-create · quote" });
    }
  });
}
