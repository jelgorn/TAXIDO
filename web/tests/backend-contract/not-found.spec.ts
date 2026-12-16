import AxeBuilder from "@axe-core/playwright";
import { expect, type Page } from "@playwright/test";
import { fixture as authFixture } from "../fixtures/auth.ts";
import { capture, forceDark, test } from "../fixtures/visual.ts";

const missingRoute = "/stranka-neexistuje";
const heading = "Tadiaľto cesta nevedie.";
const description = "Stránka, ktorú hľadáte, neexistuje alebo bola presunutá.";
const viewports = [
  { width: 320, height: 640 },
  { width: 390, height: 844, capture: true },
  { width: 430, height: 932 },
  { width: 768, height: 900, capture: true },
  { width: 1024, height: 768 },
  { width: 1440, height: 950, capture: true },
  { width: 1920, height: 1080 },
];

function homeAction(page: Page) {
  return page.getByRole("main").getByRole("link", { name: "Späť na úvod", exact: true });
}

for (const { width, height, capture: captureViewport } of viewports) {
  for (const dark of [false, true]) {
    const theme = dark ? "dark" : "light";
    test(`@visual-404 Lost Route at ${width}px in ${theme}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height });
      if (dark) await forceDark(page);
      const external: string[] = [];
      page.on("request", request => {
        const url = new URL(request.url());
        if (url.origin !== "http://127.0.0.1:3001" || /\/(?:google|maps|places)(?:\/|$)/i.test(url.pathname)) {
          external.push(url.origin + url.pathname);
        }
      });
      await authFixture(page);
      expect((await page.goto(missingRoute))?.status()).toBe(404);

      const logo = page.getByRole("banner").getByRole("img", { name: "TAXIDO" });
      const main = page.getByRole("main");
      const code = main.getByText("404", { exact: true });
      const title = main.getByRole("heading", { name: heading, level: 1, exact: true });
      const copy = main.getByText(description, { exact: true });
      const illustration = main.locator("svg[viewBox]");
      const action = homeAction(page);

      await expect(logo).toBeVisible();
      await expect(code).toBeVisible();
      await expect(title).toBeVisible();
      await expect(copy).toBeVisible();
      await expect(illustration).toBeVisible();
      await expect(illustration).toHaveAttribute("aria-hidden", "true");
      await expect(action).toBeVisible();
      await expect(action).toHaveAttribute("href", "/");
      await expect(main.getByRole("link")).toHaveCount(1);
      await expect(page.getByRole("navigation")).toHaveCount(0);
      await expect(page.getByRole("contentinfo")).toHaveCount(0);
      await page.evaluate(() => document.fonts.ready);

      const bounds = await Promise.all([logo, code, title, copy, illustration, action].map(async element => {
        const box = (await element.boundingBox())!;
        expect(box.x).toBeGreaterThanOrEqual(0);
        expect(box.x + box.width).toBeLessThanOrEqual(width);
        expect(box.width).toBeGreaterThan(0);
        expect(box.height).toBeGreaterThan(0);
        return { ...box, bottom: box.y + box.height, right: box.x + box.width };
      }));
      const [brand, number, headline, paragraph, route, button] = bounds;
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width);
      expect(brand.bottom).toBeLessThan(number.y);
      expect(number.bottom).toBeLessThan(headline.y);
      expect(headline.bottom).toBeLessThan(paragraph.y);
      expect(paragraph.bottom).toBeLessThan(button.y);
      expect(button.height).toBeGreaterThanOrEqual(48);
      expect(route.width / route.height).toBeCloseTo(640 / 440, 2);
      expect(await illustration.evaluate((svg: SVGSVGElement) => {
        const art = svg.getBBox();
        const view = svg.viewBox.baseVal;
        // Include the widest stroke when checking the SVG drawing bounds.
        return art.x - 3 >= view.x && art.y - 3 >= view.y
          && art.x + art.width + 3 <= view.x + view.width
          && art.y + art.height + 3 <= view.y + view.height;
      })).toBe(true);
      if (width < 768) {
        expect(paragraph.bottom).toBeLessThan(route.y);
        expect(route.bottom).toBeLessThan(button.y);
        for (const box of bounds) expect(box.x + box.width / 2).toBeCloseTo(width / 2, 0);
      } else {
        expect(Math.max(number.right, headline.right, paragraph.right, button.right)).toBeLessThan(route.x);
        expect(route.y).toBeLessThan(paragraph.y);
        expect(route.bottom).toBeGreaterThan(headline.bottom);
      }

      const foreground = dark ? "rgb(250, 250, 250)" : "rgb(17, 17, 17)";
      await expect(page.locator("body")).toHaveCSS("background-color", dark ? "rgb(17, 17, 17)" : "rgb(250, 250, 250)");
      await expect(title).toHaveCSS("color", foreground);
      await expect(title).toHaveCSS("font-family", /Lato/);
      await expect(copy).toHaveCSS("color", dark ? "rgb(163, 163, 163)" : "rgb(82, 82, 82)");
      await expect(illustration.locator("g").first()).toHaveCSS("stroke", dark ? "rgb(38, 38, 38)" : "rgb(229, 229, 229)");
      await expect(illustration.locator("circle")).toHaveCSS("stroke", foreground);
      await expect(illustration.locator("path[stroke-dasharray]")).toHaveCSS("stroke", dark ? "rgb(128, 128, 128)" : "rgb(115, 115, 115)");
      await expect(illustration.locator("rect")).toHaveCSS("fill", "rgb(255, 210, 0)");
      await expect(action).toHaveCSS("background-color", dark ? "rgb(255, 210, 0)" : foreground);
      await expect(action).toHaveCSS("color", dark ? "rgb(17, 17, 17)" : "rgb(255, 255, 255)");
      expect((await new AxeBuilder({ page }).analyze()).violations).toEqual([]);

      if (captureViewport) {
        await capture(page, info, {
          id: `404-${width}-${theme}`, screen: "Not found", state: "Lost Route", fixture: "auth · anonymous",
        });
      }

      await page.keyboard.press("Tab");
      await expect(page.getByRole("link", { name: "TAXIDO – úvod" })).toBeFocused();
      await page.keyboard.press("Tab");
      await expect(action).toBeFocused();
      await expect(action).toHaveCSS("outline-style", "solid");
      await expect(action).toHaveCSS("outline-width", "3px");
      await expect(action).toHaveCSS("outline-color", dark ? "rgb(255, 210, 0)" : "rgb(117, 97, 0)");
      await action.hover();
      await expect(action).toHaveCSS("background-color", dark ? "rgb(255, 230, 77)" : "rgb(38, 38, 38)");
      await page.mouse.down();
      await expect(action).toHaveCSS("background-color", dark ? "rgb(217, 178, 0)" : "rgb(64, 64, 64)");
      await page.mouse.move(0, 0);
      await page.mouse.up();
      expect(external).toEqual([]);
    });
  }
}

test("@visual-404 short screen scroll and keyboard return", async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 360 });
  await authFixture(page);
  expect((await page.goto(missingRoute))?.status()).toBe(404);
  const action = homeAction(page);
  await expect(action).not.toBeInViewport();
  await page.keyboard.press("Tab");
  await page.keyboard.press("Tab");
  await expect(action).toBeFocused();
  await expect(action).toBeInViewport({ ratio: 1 });
  expect(await page.evaluate(() => window.scrollY)).toBeGreaterThan(0);
  await page.keyboard.press("Enter");
  await expect(page).toHaveURL("/");
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
});

test("@visual-404 reuses the app header inside a framed route", async ({ page }) => {
  await authFixture(page);
  expect((await page.goto("/moje-jazdy/neplatna-jazda"))?.status()).toBe(404);
  await expect(page.getByRole("main").getByRole("heading", { name: heading })).toBeVisible();
  await expect(page.locator("header")).toHaveCount(1);
  await expect(page.getByRole("banner").getByRole("img", { name: "TAXIDO" })).toBeVisible();
  await expect(page.getByRole("navigation")).toHaveCount(0);
  await expect(page.getByRole("contentinfo")).toHaveCount(0);
  await homeAction(page).click();
  await expect(page).toHaveURL("/");
});
